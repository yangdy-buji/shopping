package com.yuanyuan.user.application;

import com.yuanyuan.common.pii.PiiMasker;
import com.yuanyuan.user.api.PassportApi.Collision;
import com.yuanyuan.user.api.PassportApi.ImportReport;
import com.yuanyuan.user.api.PassportApi.Invalid;
import com.yuanyuan.user.application.StaffImportSource.Snapshot;
import java.io.IOException;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** 终端摘要与报告文件：终端只出现掩码邮箱，报告文件只含 Passport 返回的报告与本地计数。 */
@Component
@Profile("staff-import")
class StaffImportReports {

    private static final DateTimeFormatter FILE_TIME =
            DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC);

    private static final Logger log = LoggerFactory.getLogger(StaffImportReports.class);

    private final JsonMapper json;
    private final Clock clock;
    private final Path reportDir;

    StaffImportReports(
            JsonMapper json,
            Clock clock,
            @Value("${shop.staff-import.report-dir:target/staff-import}") String reportDir) {
        this.json = json;
        this.clock = clock;
        this.reportDir = Path.of(reportDir);
    }

    void summary(PrintStream out, Snapshot s, ImportReport r) {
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
    Path writeReport(String command, Snapshot s, ImportReport report, Map<String, Object> extra) {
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

    static String mask(String email) {
        return email == null ? "null" : PiiMasker.maskEmail(email);
    }

    static String lower(String s) {
        return s == null ? "" : s.trim().toLowerCase(Locale.ROOT);
    }

    static String prefix(String sub) {
        return sub.substring(0, Math.min(8, sub.length()));
    }

    static <T> List<T> list(List<T> l) {
        return l == null ? List.of() : l.stream().filter(Objects::nonNull).toList();
    }
}
