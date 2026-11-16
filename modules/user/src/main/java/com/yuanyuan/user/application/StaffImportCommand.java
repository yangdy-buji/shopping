package com.yuanyuan.user.application;

import com.yuanyuan.common.crypto.SecretCipher;
import com.yuanyuan.common.pii.PiiMasker;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.PassportApi;
import com.yuanyuan.user.api.PassportApi.Activation;
import com.yuanyuan.user.api.PassportApi.Collision;
import com.yuanyuan.user.api.PassportApi.Decision;
import com.yuanyuan.user.api.PassportApi.ImportAccount;
import com.yuanyuan.user.api.PassportApi.ImportReport;
import com.yuanyuan.user.api.PassportApi.ImportRequest;
import com.yuanyuan.user.api.PassportApi.ImportRole;
import com.yuanyuan.user.api.PassportApi.Invalid;
import com.yuanyuan.user.api.PassportApi.PassportCallException;
import com.yuanyuan.user.api.PassportApi.PassportMember;
import com.yuanyuan.user.api.PassportApi.PresetDiff;
import com.yuanyuan.user.api.PassportApi.ResultRow;
import com.yuanyuan.user.api.StaffAuthProperties;
import com.yuanyuan.user.api.StaffAuthProperties.StaffMode;
import com.yuanyuan.user.api.StaffImportApi;
import com.yuanyuan.user.domain.AdminStatus;
import com.yuanyuan.user.domain.PresetRoles;
import com.yuanyuan.user.domain.PresetRoles.PresetRole;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * 员工迁移到 Passport 的一次性命令（变更 5-#785，计划 Task 10，规格 §8–§9；用法见 runbook {@code passport-staff-login.md}）。
 *
 * <ul>
 *   <li>导入请求：roles 为全部 admin_role（生产权限原值），presetIds 为 {@link PresetRoles} 的 id → 键；accounts 为全部
 *       {@code break_glass=0} 的账号，Passport 登录时建的影子账号（占位哈希 {@code !passport}）不是本地员工，不导入。
 *       passwordHash 原样传 Argon2 串（Passport 加 {@code {argon2}}），TOTP 密钥用 {@link SecretCipher} 在内存中解密后直接发送；
 *       两者不写日志、终端和报告文件；
 *   <li>--execute 成功后按返回的 externalId → sub 写 idp_subject：未写的写入，相同的跳过，不同的（或 sub 已属别的账号）报错、
 *       不覆盖。全部写成功时把本次时间记为切换时间（{@code staff_reconcile_state}，job {@value #CUTOVER_JOB}），回滚窗口从它算起；
 *       PASSPORT 模式（切换后）下须另加 {@code --allow-post-cutover}，否则拒绝（退出码 2）：重导以本地冻结快照为准，会覆盖切换后在
 *       Passport 做的角色与状态变更，并重置 30 天回滚窗口；
 *   <li>--verify：对每个已关联账号查 Passport 单成员，比较状态、邮箱、角色键与权限并集（见 {@link #verify}）；
 *   <li>--send-activations：试运行取 needsActivation，逐个发激活邮件；
 *   <li>--clear-local-mfa：PASSPORT 模式、切换满 30 天、确认字样 {@code CLEAR} 后清空 {@code break_glass=0} 账号的 mfa_secret_enc。
 * </ul>
 *
 * <p>终端与日志只出现掩码邮箱（容器 stdout 会进日志系统）；完整名单只在报告文件里，报告文件只含 Passport 返回的报告与本地计数。
 */
@Component
@Profile("staff-import")
class StaffImportCommand implements StaffImportApi {

    /** 切换时间在 staff_reconcile_state 里的键。 */
    static final String CUTOVER_JOB = "user.staff-import.cutover";

    /** 回滚窗口：切换后 30 天内不得清空本地 TOTP（Global Constraints）。 */
    static final Duration ROLLBACK_WINDOW = Duration.ofDays(30);

    static final String CONFIRM_WORD = "CLEAR";

    /** Passport 给非预设角色的键前缀（Passport {@code AppMemberImportService.CUSTOM_ROLE_PREFIX}）。 */
    static final String CUSTOM_ROLE_PREFIX = "local-";

    /** 持有这两个码的账号，Passport 另外授予的管理预设（规格 §8 第 5 步），不是本应用的权限。 */
    static final Map<String, String> EXTRA_ROLES =
            Map.of("system:account", "members_admin", "system:role", "roles_admin");

    /** 审计动作：正式导入（每次成功返回一条汇总）与清空本地 TOTP；操作者为 SYSTEM / 0，目标 ADMIN_ACCOUNT / all。 */
    static final String IMPORT_ACTION = "system:account:import";

    static final String MFA_CLEAR_ACTION = "system:account:mfa-clear";

    /** Passport 影子账号的占位哈希（Global Constraints）。 */
    static final String SHADOW_HASH = "!passport";

    private static final Logger log = LoggerFactory.getLogger(StaffImportCommand.class);
    private static final DateTimeFormatter FILE_TIME =
            DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC);
    private static final Set<String> COMMANDS =
            Set.of("--dry-run", "--execute", "--verify", "--send-activations", "--clear-local-mfa");

    private final JdbcClient jdbc;
    private final AdminPermissions permissions;
    private final SecretCipher cipher;
    private final PassportApi passport;
    private final StaffAuthProperties auth;
    private final JsonMapper json;
    private final Clock clock;
    private final AuditApi audit;
    private final TransactionTemplate tx;
    private final Path reportDir;

    StaffImportCommand(
            JdbcClient jdbc,
            AdminPermissions permissions,
            SecretCipher cipher,
            PassportApi passport,
            StaffAuthProperties auth,
            JsonMapper json,
            Clock clock,
            AuditApi audit,
            PlatformTransactionManager transactions,
            @Value("${shop.staff-import.report-dir:target/staff-import}") String reportDir) {
        this.jdbc = jdbc;
        this.permissions = permissions;
        this.cipher = cipher;
        this.passport = passport;
        this.auth = auth;
        this.json = json;
        this.clock = clock;
        this.audit = audit;
        this.tx = new TransactionTemplate(transactions);
        this.reportDir = Path.of(reportDir);
    }

    // ---------------------------------------------------------------- 参数

    private record Options(
            String command, Path decisions, String confirm, boolean forceWindow, boolean allowPostCutover) {}

    @Override
    public int run(List<String> args, BufferedReader in, PrintStream out) {
        Options opts;
        try {
            opts = parse(args);
        } catch (IllegalArgumentException e) {
            out.println("usage error: " + e.getMessage());
            out.println("usage: --dry-run | --execute | --verify | --send-activations | --clear-local-mfa"
                    + " [--decisions=<file>] [--confirm=CLEAR] [--force-window] [--allow-post-cutover]");
            return USAGE;
        }
        if ("--execute".equals(opts.command()) && auth.staffMode() == StaffMode.PASSPORT && !opts.allowPostCutover()) {
            // 切换后再导入以本地冻结的快照为准：覆盖切换后在 Passport 做的角色与成员状态变更，并把切换时间刷新为现在（回滚窗口重新计 30 天）
            out.println("refused: shop.auth.staff-mode is PASSPORT (after cutover). --execute would overwrite role and"
                    + " status changes made in Passport since the cutover with the frozen local snapshot, and would"
                    + " reset the cutover time (the 30-day rollback window restarts). Export the Passport-side changes"
                    + " first; re-run with --allow-post-cutover only if that is intended.");
            return USAGE;
        }
        try {
            return switch (opts.command()) {
                case "--dry-run" -> dryRun(opts, out);
                case "--execute" -> execute(opts, out);
                case "--verify" -> verify(out);
                case "--send-activations" -> sendActivations(opts, out);
                default -> clearLocalMfa(opts, in, out);
            };
        } catch (BadDecisions e) {
            out.println("decisions file error: " + e.getMessage());
            return USAGE;
        } catch (PassportCallException e) {
            out.println("passport call failed: status=" + e.status() + " error=" + e.error());
            log.error("staff import: passport call failed status={} error={}", e.status(), e.error());
            return FAILED;
        }
    }

    private static Options parse(List<String> args) {
        String command = null;
        Path decisions = null;
        String confirm = null;
        boolean force = false;
        boolean allowPostCutover = false;
        for (String arg : args) {
            if (arg.startsWith("--spring.") || arg.startsWith("--shop.") || arg.startsWith("--logging.")) {
                continue;
            }
            if (COMMANDS.contains(arg)) {
                if (command != null) {
                    throw new IllegalArgumentException("only one command allowed");
                }
                command = arg;
            } else if (arg.startsWith("--decisions=")) {
                decisions = Path.of(arg.substring("--decisions=".length()));
            } else if (arg.startsWith("--confirm=")) {
                confirm = arg.substring("--confirm=".length());
            } else if (arg.equals("--force-window")) {
                force = true;
            } else if (arg.equals("--allow-post-cutover")) {
                allowPostCutover = true;
            } else {
                throw new IllegalArgumentException("unknown argument " + arg);
            }
        }
        if (command == null) {
            throw new IllegalArgumentException("no command");
        }
        return new Options(command, decisions, confirm, force, allowPostCutover);
    }

    // ---------------------------------------------------------------- 本地数据

    private record LocalRole(long id, String name, List<String> permissions) {}

    private record LocalAccount(
            long id,
            String email,
            String name,
            String status,
            boolean mustChangePassword,
            String passwordHash,
            byte[] mfaSecretEnc,
            String idpSubject) {}

    private record Snapshot(
            List<LocalRole> roles, List<LocalAccount> accounts, int breakGlassExcluded, int shadowExcluded) {}

    private Snapshot snapshot() {
        List<LocalRole> roles = jdbc.sql("SELECT id, name, permissions FROM admin_role ORDER BY id")
                .query((rs, n) -> new LocalRole(
                        rs.getLong("id"), rs.getString("name"), permissions.parse(rs.getString("permissions"))))
                .list();
        int breakGlass = jdbc.sql("SELECT COUNT(*) FROM admin_account WHERE break_glass = 1")
                .query(Integer.class)
                .single();
        List<LocalAccount> all = jdbc.sql("""
                        SELECT id, login_email, name, status, must_change_password, password_hash, mfa_secret_enc,
                               idp_subject
                        FROM admin_account WHERE break_glass = 0 ORDER BY id""")
                .query((rs, n) -> new LocalAccount(
                        rs.getLong("id"),
                        rs.getString("login_email"),
                        rs.getString("name"),
                        rs.getString("status"),
                        rs.getBoolean("must_change_password"),
                        rs.getString("password_hash"),
                        rs.getBytes("mfa_secret_enc"),
                        rs.getString("idp_subject")))
                .list();
        int shadow = 0;
        List<LocalAccount> accounts = new ArrayList<>();
        for (LocalAccount a : all) {
            if (SHADOW_HASH.equals(a.passwordHash())) {
                shadow++;
            } else {
                accounts.add(a);
            }
        }
        return new Snapshot(roles, accounts, breakGlass, shadow);
    }

    private static Map<String, String> presetIds() {
        Map<String, String> ids = new LinkedHashMap<>();
        for (PresetRole p : PresetRoles.ALL) {
            ids.put(String.valueOf(p.localId()), p.key());
        }
        return ids;
    }

    /**
     * 组装导入请求。withSecrets 为 false 时不带密码哈希与 TOTP 密钥（只为取名单的试运行，如 send-activations）；
     * withAccounts 为 false 时 accounts 为空（只要角色映射与预设差异）。
     */
    private ImportRequest request(Snapshot s, List<Decision> decisions, boolean withAccounts, boolean withSecrets) {
        List<ImportRole> roles = s.roles().stream()
                .map(r -> new ImportRole(r.id(), r.name(), r.permissions()))
                .toList();
        List<ImportAccount> accounts = new ArrayList<>();
        if (withAccounts) {
            for (LocalAccount a : s.accounts()) {
                String totp = withSecrets && a.mfaSecretEnc() != null
                        ? new String(cipher.decrypt(a.mfaSecretEnc()), StandardCharsets.UTF_8)
                        : null;
                accounts.add(new ImportAccount(
                        String.valueOf(a.id()),
                        a.email(),
                        a.name(),
                        AdminStatus.ACTIVE.is(a.status()),
                        a.mustChangePassword(),
                        withSecrets ? a.passwordHash() : null,
                        totp,
                        roleIdsOf(a.id()),
                        List.copyOf(permissions.resolve(a.id()))));
            }
        }
        return new ImportRequest(roles, presetIds(), accounts, decisions);
    }

    private List<Long> roleIdsOf(long accountId) {
        return jdbc.sql("SELECT role_id FROM admin_account_role WHERE account_id = :id ORDER BY role_id")
                .param("id", accountId)
                .query(Long.class)
                .list();
    }

    // ---------------------------------------------------------------- 映射文件

    static final class BadDecisions extends RuntimeException {
        BadDecisions(String message) {
            super(message);
        }
    }

    /** 每行 {@code 邮箱 link <用户名>}、{@code 邮箱 skip} 或 {@code 邮箱 rename <用户名>}；空行与 {@code #} 开头的行忽略。 */
    static List<Decision> readDecisions(Path file) {
        if (file == null) {
            return List.of();
        }
        List<String> lines;
        try {
            lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new BadDecisions("cannot read " + file);
        }
        List<Decision> out = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i).strip();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            String[] parts = line.split("\\s+");
            String action = parts.length > 1 ? parts[1].toLowerCase(Locale.ROOT) : "";
            boolean ok = switch (action) {
                case "skip" -> parts.length == 2;
                case "link", "rename" -> parts.length == 3;
                default -> false;
            };
            if (!ok) {
                throw new BadDecisions("line " + (i + 1) + ": expected '<email> link <username>', '<email> skip'"
                        + " or '<email> rename <username>'");
            }
            if (!seen.add(parts[0].toLowerCase(Locale.ROOT))) {
                throw new BadDecisions("line " + (i + 1) + ": duplicate email");
            }
            out.add(new Decision(parts[0], action, parts.length == 3 ? parts[2] : null));
        }
        return out;
    }

    // ---------------------------------------------------------------- dry-run / execute

    private int dryRun(Options opts, PrintStream out) {
        Snapshot s = snapshot();
        ImportReport report = passport.importStaff(request(s, readDecisions(opts.decisions()), true, true), true);
        Path file = writeReport("dry-run", s, report, null);
        summary(out, s, report);
        out.println("report: " + file);
        return OK;
    }

    private record SubjectWrites(int written, int unchanged, List<Map<String, Object>> conflicts) {}

    private int execute(Options opts, PrintStream out) {
        Snapshot s = snapshot();
        ImportReport report;
        try {
            report = passport.importStaff(request(s, readDecisions(opts.decisions()), true, true), false);
        } catch (PassportCallException e) {
            if (e.report() == null) {
                throw e;
            }
            Path file = writeReport("execute", s, e.report(), Map.of("error", e.error()));
            out.println("import refused by passport: error=" + e.error() + "; nothing was written");
            summary(out, s, e.report());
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
                recordCutover(now);
            }
            audit(IMPORT_ACTION, auditDetail);
        });
        Map<String, Object> subjects = new LinkedHashMap<>();
        subjects.put("written", writes.written());
        subjects.put("unchanged", writes.unchanged());
        subjects.put("conflicts", writes.conflicts());
        Path file = writeReport("execute", s, report, Map.of("idpSubjects", subjects));
        summary(out, s, report);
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

    private void audit(String action, Map<String, Object> detail) {
        audit.record(new AuditApi.AuditRecordCommand(
                null, "SYSTEM", 0, 1L, action, "ADMIN_ACCOUNT", "all", detail, null, null));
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

    private void recordCutover(Instant at) {
        jdbc.sql("""
                        INSERT INTO staff_reconcile_state (job, last_success_at, updated_at)
                        VALUES (:job, :at, UTC_TIMESTAMP(3))
                        ON DUPLICATE KEY UPDATE last_success_at = VALUES(last_success_at), updated_at = VALUES(updated_at)""")
                .param("job", CUTOVER_JOB)
                .param("at", LocalDateTime.ofInstant(at, ZoneOffset.UTC))
                .update();
    }

    private Instant cutoverTime() {
        return jdbc.sql("SELECT last_success_at FROM staff_reconcile_state WHERE job = :job")
                .param("job", CUTOVER_JOB)
                .query(LocalDateTime.class)
                .optional()
                .map(t -> t.toInstant(ZoneOffset.UTC))
                .orElse(null);
    }

    // ---------------------------------------------------------------- verify

    /**
     * 核对已关联（idp_subject 非空）的账号。Passport 的服务接口只返回成员的角色键，不返回其权限，所以：
     *
     * <ul>
     *   <li>roles：本地角色按 {@link PresetRoles}（预设键）或 {@code local-<id>} 映射，再按 Passport 的规则加上
     *       members_admin / roles_admin（本地并集字面含 system:account / system:role 时），与 Passport 成员的角色键比较；
     *   <li>permissions：Passport 侧并集 = 成员各角色键对应的本地角色的权限并集（导入时 Passport 用生产权限原值写入预设与自定义角色），
     *       与本地 {@link AdminPermissions} 并集比较；导入开启时另做一次只含角色的试运行，任一预设角色内容与生产不同记为差异
     *       （导入关闭时 Passport 返回 404，跳过并提示）；
     *   <li>status：Passport 成员按对账同一规则映射（accountEnabled 且 ACTIVE 为 ACTIVE，其余为 DISABLED），与本地比较；
     *   <li>email：忽略大小写比较。
     * </ul>
     *
     * 不是 Passport 成员的已关联账号记为差异；反过来，Passport 上没有本地账号对应的成员也记为差异（{@link #passportOnly}）。
     * 未关联的本地账号（skip 的人）只计数提示，不算差异。
     */
    private int verify(PrintStream out) {
        Snapshot s = snapshot();
        Map<String, LocalRole> roleByKey = new HashMap<>();
        s.roles().forEach(r -> roleByKey.put(roleKey(r.id()), r));
        List<Map<String, Object>> diffs = new ArrayList<>();
        int checked = 0;
        int unlinked = 0;
        for (LocalAccount a : s.accounts()) {
            if (a.idpSubject() == null) {
                unlinked++;
                continue;
            }
            checked++;
            PassportMember m = passport.member(a.idpSubject()).orElse(null);
            if (m == null) {
                diffs.add(diff(a.id(), "membership", "linked", "not_a_member"));
                continue;
            }
            String passportStatus = m.accountEnabled() && "ACTIVE".equals(m.status())
                    ? AdminStatus.ACTIVE.name()
                    : AdminStatus.DISABLED.name();
            if (!passportStatus.equals(a.status())) {
                diffs.add(diff(a.id(), "status", a.status(), passportStatus + " (" + m.status() + ")"));
            }
            if (m.email() == null
                    || !m.email().trim().equalsIgnoreCase(a.email().trim())) {
                diffs.add(diff(a.id(), "email", mask(a.email()), mask(m.email())));
            }
            Set<String> local = new TreeSet<>(permissions.resolve(a.id()));
            Set<String> expectedRoles = new TreeSet<>();
            roleIdsOf(a.id()).forEach(id -> expectedRoles.add(roleKey(id)));
            EXTRA_ROLES.forEach((code, key) -> {
                if (local.contains(code)) {
                    expectedRoles.add(key);
                }
            });
            Set<String> actualRoles = new TreeSet<>(list(m.roles()));
            if (!expectedRoles.equals(actualRoles)) {
                diffs.add(diff(a.id(), "roles", expectedRoles, actualRoles));
            }
            Set<String> remote = new TreeSet<>();
            for (String key : actualRoles) {
                LocalRole role = roleByKey.get(key);
                if (role != null) {
                    remote.addAll(role.permissions());
                }
            }
            if (!local.equals(remote)) {
                diffs.add(diff(a.id(), "permissions", minus(local, remote), minus(remote, local)));
            }
        }
        int passportMembers = passportOnly(diffs);
        String presetCheck = presetContentCheck(s, diffs);
        Map<String, Object> verify = new LinkedHashMap<>();
        verify.put("checked", checked);
        verify.put("passportMembers", passportMembers);
        verify.put("unlinked", unlinked);
        verify.put("presetCheck", presetCheck);
        verify.put("differences", diffs);
        Path file = writeReport("verify", s, null, Map.of("verify", verify));
        out.println("verify: checked=" + checked + " passportMembers=" + passportMembers + " unlinked=" + unlinked
                + " differences=" + diffs.size()
                + " presetContent=" + presetCheck);
        for (Map<String, Object> d : diffs) {
            out.println("  account=" + d.get("accountId") + " " + d.get("field") + ": local=" + d.get("local")
                    + " passport=" + d.get("passport"));
        }
        out.println("report: " + file);
        log.info("staff import verify: checked={} differences={}", checked, diffs.size());
        return diffs.isEmpty() ? OK : FAILED;
    }

    /**
     * 两边人数（规格 §8 第 6 步）：翻页取全部 Passport 成员，sub 不是任何本地账号 idp_subject 的记为差异（切换后这些人能进后台，
     * 本地却没有对应的人）。差异里只写 sub 前 8 位。返回 Passport 成员数。
     */
    private int passportOnly(List<Map<String, Object>> diffs) {
        Set<String> linked =
                new HashSet<>(jdbc.sql("SELECT idp_subject FROM admin_account WHERE idp_subject IS NOT NULL")
                        .query(String.class)
                        .list());
        int total = 0;
        for (int page = 0; page < StaffReconcileJob.MAX_PAGES; page++) {
            PassportApi.Page<PassportMember> p = passport.members(null, null, null, page, StaffReconcileJob.PAGE_SIZE);
            for (PassportMember m : p.items()) {
                total++;
                if (!linked.contains(m.sub())) {
                    Map<String, Object> d = new LinkedHashMap<>();
                    d.put("accountId", "-");
                    d.put("field", "passport_only");
                    d.put("local", "none");
                    d.put("passport", "sub=" + prefix(m.sub()) + " status=" + m.status());
                    diffs.add(d);
                }
            }
            if (p.items().isEmpty() || (long) (page + 1) * StaffReconcileJob.PAGE_SIZE >= p.total()) {
                return total;
            }
        }
        throw new PassportCallException(0, "too_many_member_pages", null, null);
    }

    /** 预设角色内容：只含角色的试运行，presetDiffs 任一非空即差异。导入已关闭（404）时跳过。 */
    private String presetContentCheck(Snapshot s, List<Map<String, Object>> diffs) {
        ImportReport roles;
        try {
            roles = passport.importStaff(request(s, List.of(), false, false), true);
        } catch (PassportCallException e) {
            if (e.status() == 404) {
                return "skipped (import disabled)";
            }
            throw e;
        }
        int before = diffs.size();
        for (PresetDiff d : list(roles.presetDiffs())) {
            if (!list(d.onlyInProduction()).isEmpty() || !list(d.onlyInCode()).isEmpty()) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("accountId", "-");
                m.put("field", "preset:" + d.key());
                m.put("local", list(d.onlyInProduction()));
                m.put("passport", list(d.onlyInCode()));
                diffs.add(m);
            }
        }
        return diffs.size() == before ? "ok" : "differs";
    }

    private static String roleKey(long localId) {
        for (PresetRole p : PresetRoles.ALL) {
            if (p.localId() == localId) {
                return p.key();
            }
        }
        return CUSTOM_ROLE_PREFIX + localId;
    }

    private static Map<String, Object> diff(long accountId, String field, Object local, Object remote) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("accountId", String.valueOf(accountId));
        m.put("field", field);
        m.put("local", local);
        m.put("passport", remote);
        return m;
    }

    private static Set<String> minus(Set<String> a, Set<String> b) {
        Set<String> r = new TreeSet<>(a);
        r.removeAll(b);
        return r;
    }

    // ---------------------------------------------------------------- send-activations

    private int sendActivations(Options opts, PrintStream out) {
        Snapshot s = snapshot();
        ImportReport report = passport.importStaff(request(s, readDecisions(opts.decisions()), true, false), true);
        Set<String> subs = new LinkedHashSet<>();
        int pending = 0;
        for (Activation a : list(report.needsActivation())) {
            if (a.sub() == null) {
                pending++;
            } else {
                subs.add(a.sub());
            }
        }
        int sent = 0;
        int notNeeded = 0;
        int failed = 0;
        for (String sub : subs) {
            try {
                passport.sendActivation(sub);
                sent++;
            } catch (PassportCallException e) {
                if (e.status() == 409 && "activation_not_needed".equals(e.error())) {
                    notNeeded++;
                } else {
                    failed++;
                    log.error(
                            "staff import activation failed: sub={} status={} error={}",
                            prefix(sub),
                            e.status(),
                            e.error());
                }
            }
        }
        out.println("activations: sent=" + sent + " notNeeded=" + notNeeded + " failed=" + failed + " notYetImported="
                + pending);
        log.info("staff import activations: sent={} notNeeded={} failed={}", sent, notNeeded, failed);
        return failed == 0 ? OK : FAILED;
    }

    // ---------------------------------------------------------------- clear-local-mfa

    private int clearLocalMfa(Options opts, BufferedReader in, PrintStream out) {
        if (auth.staffMode() != StaffMode.PASSPORT) {
            // LOCAL 模式下清空 TOTP 等于让持有密码的人重新绑定验证器
            out.println("refused: shop.auth.staff-mode is not PASSPORT");
            return FAILED;
        }
        Instant cutover = cutoverTime();
        Instant now = clock.instant();
        if (!opts.forceWindow()) {
            if (cutover == null) {
                out.println("refused: no cutover time recorded (run --execute first, or pass --force-window)");
                return FAILED;
            }
            Instant opens = cutover.plus(ROLLBACK_WINDOW);
            if (now.isBefore(opens)) {
                out.println("refused: rollback window open until " + opens + " (cutover " + cutover + ")");
                return FAILED;
            }
        }
        String confirm = opts.confirm();
        if (confirm == null) {
            out.println("Recorded cutover time: " + (cutover == null ? "none" : cutover.toString())
                    + (opts.forceWindow() ? " (window check forced off)" : ""));
            out.println("This clears the local TOTP secret of every non-break-glass account; rollback to LOCAL"
                    + " login is no longer possible. Type " + CONFIRM_WORD + " to continue:");
            out.flush();
            try {
                confirm = in.readLine();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        if (!CONFIRM_WORD.equals(confirm == null ? null : confirm.strip())) {
            out.println("refused: confirmation does not match");
            return FAILED;
        }
        Integer cleared = tx.execute(t -> {
            int n = jdbc.sql("""
                            UPDATE admin_account
                            SET mfa_secret_enc = NULL, updated_at = UTC_TIMESTAMP(3), version = version + 1
                            WHERE break_glass = 0 AND mfa_secret_enc IS NOT NULL""").update();
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("count", n);
            detail.put("forceWindow", opts.forceWindow());
            detail.put("cutoverAt", cutover == null ? null : cutover.toString());
            audit(MFA_CLEAR_ACTION, detail);
            return n;
        });
        out.println("cleared local MFA secrets: " + cleared + (opts.forceWindow() ? " (window forced)" : ""));
        log.warn("staff import cleared local mfa secrets: count={} forceWindow={}", cleared, opts.forceWindow());
        return OK;
    }

    // ---------------------------------------------------------------- 输出

    private void summary(PrintStream out, Snapshot s, ImportReport r) {
        out.println(
                "local: accounts=" + s.accounts().size() + " roles=" + s.roles().size() + " breakGlassExcluded="
                        + s.breakGlassExcluded() + " shadowExcluded=" + s.shadowExcluded());
        long presetChanged = list(r.presetDiffs()).stream()
                .filter(d -> !list(d.onlyInProduction()).isEmpty()
                        || !list(d.onlyInCode()).isEmpty())
                .count();
        out.println("passport: wouldCreate=" + list(r.wouldCreate()).size() + " wouldLink="
                + list(r.wouldLink()).size() + " wouldUpdate="
                + list(r.wouldUpdate()).size() + " skipped="
                + list(r.skipped()).size() + " collisions="
                + list(r.collisions()).size() + " invalid="
                + list(r.invalid()).size() + " undecided=" + list(r.undecided()).size() + " presetsDiffering="
                + presetChanged + " presetProblems=" + list(r.presetProblems()).size() + " needsActivation="
                + list(r.needsActivation()).size() + " result="
                + list(r.result()).size());
        Map<String, List<String>> reasons = new TreeMap<>();
        for (Invalid i : list(r.invalid())) {
            reasons.computeIfAbsent(lower(i.email()), k -> new ArrayList<>()).add(i.reason());
        }
        Map<String, Collision> collisions = new HashMap<>();
        for (Collision c : list(r.collisions())) {
            collisions.put(lower(c.email()), c);
        }
        for (String email : list(r.undecided())) {
            StringBuilder line = new StringBuilder("  undecided ").append(mask(email));
            List<String> why = reasons.get(lower(email));
            if (why != null) {
                line.append(" reasons=").append(why);
            }
            Collision c = collisions.get(lower(email));
            if (c != null) {
                line.append(" collision existingAdmin=").append(c.existingAdmin());
            }
            out.println(line);
        }
        list(r.presetProblems())
                .forEach(p -> out.println(
                        "  presetProblem localId=" + p.localId() + " key=" + p.key() + " reason=" + p.reason()));
    }

    /** 报告文件：Passport 返回的报告（不含密钥与哈希）与本地计数。 */
    private Path writeReport(String command, Snapshot s, ImportReport report, Map<String, Object> extra) {
        Instant now = clock.instant();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("command", command);
        body.put("generatedAt", now.toString());
        Map<String, Object> local = new LinkedHashMap<>();
        local.put("accounts", s.accounts().size());
        local.put("roles", s.roles().size());
        local.put("breakGlassExcluded", s.breakGlassExcluded());
        local.put("shadowExcluded", s.shadowExcluded());
        body.put("local", local);
        if (extra != null) {
            body.putAll(extra);
        }
        if (report != null) {
            body.put("passport", report);
        }
        try {
            Files.createDirectories(reportDir);
            restrict(reportDir, "rwx------");
            String base = "report-" + FILE_TIME.format(now) + "-" + command;
            Path file = reportDir.resolve(base + ".json");
            for (int i = 1; Files.exists(file); i++) {
                file = reportDir.resolve(base + "-" + i + ".json");
            }
            Files.write(file, json.writerWithDefaultPrettyPrinter().writeValueAsBytes(body));
            restrict(file, "rw-------");
            return file.toAbsolutePath();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** 报告含完整邮箱：目录 700、文件 600（非 POSIX 文件系统上跳过）。 */
    private static void restrict(Path path, String perms) {
        try {
            Files.setPosixFilePermissions(path, PosixFilePermissions.fromString(perms));
        } catch (UnsupportedOperationException | IOException e) {
            log.warn(
                    "staff import cannot restrict permissions of report path: cause={}",
                    e.getClass().getSimpleName());
        }
    }

    private static String mask(String email) {
        return email == null ? "null" : PiiMasker.maskEmail(email);
    }

    private static String lower(String s) {
        return s == null ? "" : s.trim().toLowerCase(Locale.ROOT);
    }

    private static String prefix(String sub) {
        return sub.substring(0, Math.min(8, sub.length()));
    }

    private static <T> List<T> list(List<T> l) {
        return l == null ? List.of() : l.stream().filter(Objects::nonNull).toList();
    }
}
