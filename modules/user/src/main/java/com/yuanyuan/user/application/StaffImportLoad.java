package com.yuanyuan.user.application;

import static com.yuanyuan.user.api.StaffImportApi.FAILED;
import static com.yuanyuan.user.api.StaffImportApi.OK;
import static com.yuanyuan.user.application.StaffImportReports.list;
import static com.yuanyuan.user.application.StaffImportSource.readDecisions;
import static com.yuanyuan.user.application.StaffImportState.IMPORT_ACTION;
import static com.yuanyuan.user.application.StaffImportState.ROLLBACK_WINDOW;

import com.yuanyuan.user.api.PassportApi;
import com.yuanyuan.user.api.PassportApi.ImportReport;
import com.yuanyuan.user.api.PassportApi.PassportCallException;
import com.yuanyuan.user.api.PassportApi.ResultRow;
import com.yuanyuan.user.application.StaffImportCommand.Options;
import com.yuanyuan.user.application.StaffImportSource.Snapshot;
import java.io.PrintStream;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** --dry-run 与 --execute：导入到 Passport，并按返回的 sub 写 idp_subject。 */
@Component
@Profile("staff-import")
class StaffImportLoad {

    private static final Logger log = LoggerFactory.getLogger(StaffImportLoad.class);

    private final StaffImportSource source;
    private final StaffImportReports reports;
    private final StaffImportState state;
    private final JdbcClient jdbc;
    private final PassportApi passport;
    private final Clock clock;
    private final TransactionTemplate tx;

    StaffImportLoad(
            StaffImportSource source,
            StaffImportReports reports,
            StaffImportState state,
            JdbcClient jdbc,
            PassportApi passport,
            Clock clock,
            PlatformTransactionManager transactions) {
        this.source = source;
        this.reports = reports;
        this.state = state;
        this.jdbc = jdbc;
        this.passport = passport;
        this.clock = clock;
        this.tx = new TransactionTemplate(transactions);
    }

    int dryRun(Options opts, PrintStream out) {
        Snapshot s = source.snapshot();
        ImportReport report =
                passport.importStaff(source.request(s, readDecisions(opts.decisions()), true, true), true);
        Path file = reports.writeReport("dry-run", s, report, null);
        reports.summary(out, s, report);
        out.println("report: " + file);
        return OK;
    }

    private record SubjectWrites(int written, int unchanged, List<Map<String, Object>> conflicts) {}

    int execute(Options opts, PrintStream out) {
        Snapshot s = source.snapshot();
        ImportReport report;
        try {
            report = passport.importStaff(source.request(s, readDecisions(opts.decisions()), true, true), false);
        } catch (PassportCallException e) {
            if (e.report() == null) {
                throw e;
            }
            Path file = reports.writeReport("execute", s, e.report(), Map.of("error", e.error()));
            out.println("import refused by passport: error=" + e.error() + "; nothing was written");
            reports.summary(out, s, e.report());
            out.println("report: " + file);
            log.error(
                    "staff import refused: error={} undecided={}",
                    e.error(),
                    list(e.report().undecided()).size());
            return FAILED;
        }
        SubjectWrites writes = writeSubjects(s, report);
        boolean ok = writes.conflicts().isEmpty();
        Instant now = clock.instant();
        Map<String, Object> auditDetail = new LinkedHashMap<>();
        auditDetail.put("created", count(report, "created"));
        auditDetail.put("linked", count(report, "linked"));
        auditDetail.put("updated", count(report, "updated"));
        auditDetail.put("skipped", count(report, "skipped"));
        auditDetail.put("subjectsWritten", writes.written());
        auditDetail.put("subjectConflicts", writes.conflicts().size());
        auditDetail.put("cutoverRecorded", ok);
        tx.executeWithoutResult(t -> {
            if (ok) {
                state.recordCutover(now);
            }
            state.audit(IMPORT_ACTION, auditDetail);
        });
        Map<String, Object> subjects = new LinkedHashMap<>();
        subjects.put("written", writes.written());
        subjects.put("unchanged", writes.unchanged());
        subjects.put("conflicts", writes.conflicts());
        Path file = reports.writeReport("execute", s, report, Map.of("idpSubjects", subjects));
        reports.summary(out, s, report);
        out.println("idp_subject: written=" + writes.written() + " unchanged=" + writes.unchanged() + " conflicts="
                + writes.conflicts().size());
        for (Map<String, Object> c : writes.conflicts()) {
            out.println("  conflict account=" + c.get("accountId") + " reason=" + c.get("reason"));
        }
        if (ok) {
            out.println("cutover time recorded: " + now + " (local MFA may be cleared after "
                    + now.plus(ROLLBACK_WINDOW) + ")");
        }
        out.println("report: " + file);
        log.info(
                "staff import executed: written={} unchanged={} conflicts={}",
                writes.written(),
                writes.unchanged(),
                writes.conflicts().size());
        return ok ? OK : FAILED;
    }

    /** 按 externalId → sub 写 idp_subject：只写空的；已有相同的跳过；不同的或 sub 已属别的账号记冲突，不覆盖。 */
    private SubjectWrites writeSubjects(Snapshot s, ImportReport report) {
        Set<Long> ids = new HashSet<>();
        s.accounts().forEach(a -> ids.add(a.id()));
        int written = 0;
        int unchanged = 0;
        List<Map<String, Object>> conflicts = new ArrayList<>();
        List<ResultRow> rows = list(report.result());
        for (int i = 0; i < rows.size(); i++) {
            ResultRow row = rows.get(i);
            if (row.sub() == null || row.externalId() == null) {
                continue;
            }
            try {
                String outcome = writeSubject(ids, row);
                if (outcome == null) {
                    written++;
                } else if (outcome.isEmpty()) {
                    unchanged++;
                } else {
                    conflicts.add(conflict(row.externalId(), outcome));
                }
            } catch (DataAccessException e) {
                // 库不可用等：本行与其后各行都记为未写入，报告照写，退出码 1；重跑时已写的会跳过
                log.error(
                        "staff import idp_subject write failed: cause={}",
                        e.getClass().getSimpleName());
                for (int j = i; j < rows.size(); j++) {
                    if (rows.get(j).sub() != null && rows.get(j).externalId() != null) {
                        conflicts.add(conflict(rows.get(j).externalId(), "database_error"));
                    }
                }
                break;
            }
        }
        for (Map<String, Object> c : conflicts) {
            log.error("staff import idp_subject conflict: account={} reason={}", c.get("accountId"), c.get("reason"));
        }
        return new SubjectWrites(written, unchanged, conflicts);
    }

    /** 写一行：写入返回 null，已是同一 sub 返回空串，否则返回冲突原因。 */
    private String writeSubject(Set<Long> ids, ResultRow row) {
        Long id = parseId(row.externalId());
        if (id == null || !ids.contains(id)) {
            return "unknown_external_id";
        }
        try {
            int n = jdbc.sql("""
                            UPDATE admin_account
                            SET idp_subject = :sub, updated_at = UTC_TIMESTAMP(3), version = version + 1
                            WHERE id = :id AND break_glass = 0 AND idp_subject IS NULL""").param("sub", row.sub()).param("id", id).update();
            if (n == 1) {
                return null;
            }
        } catch (DuplicateKeyException e) {
            return "sub_taken_by_another_account";
        }
        String current = jdbc.sql("SELECT idp_subject FROM admin_account WHERE id = :id")
                .param("id", id)
                .query(String.class)
                .optional()
                .orElse(null);
        if (row.sub().equals(current)) {
            return "";
        }
        return current == null ? "account_changed" : "different_subject";
    }

    private static long count(ImportReport r, String action) {
        return list(r.result()).stream().filter(x -> action.equals(x.action())).count();
    }

    private static Map<String, Object> conflict(Object accountId, String reason) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("accountId", String.valueOf(accountId));
        m.put("reason", reason);
        return m;
    }

    private static Long parseId(String externalId) {
        try {
            return Long.valueOf(externalId);
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
