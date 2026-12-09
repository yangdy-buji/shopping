package com.yuanyuan.app.ops;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.aftersale.domain.ReturnPolicyEngine.PolicyConfig;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * 运行参数种子的守护（验收修复 B，变更 iteration-5 #326）：种子值必须等于代码默认值（否则上线即改变行为），代码读取的键要么有种子，要么在“不开放”清单。
 * 读迁移与源码文本，不需要数据库。
 */
class SysConfigSeedGuardTest {

    private static final String SEED_FILE = "V202612225102__config__runtime_param_seed.sql";

    /** 不开放给运营改的前缀与键：内部批量、限流。改错会出事，保留代码默认。 */
    private static final List<String> NOT_OPEN = List.of(
            "trade.recall.",
            "web.rate.",
            "listing.rate.",
            "open.rate.",
            "open.max-body-bytes",
            "aftersale.label-claim-lease",
            "aftersale.refund-retry-stuck");

    private static final Pattern SEED_ROW =
            Pattern.compile("\\('([a-z][a-z0-9.-]+)',\\s*'([^']*)',\\s*'(STRING|DECIMAL|INT|LONG|BOOL|DURATION|JSON)'");
    /** 代码读取：config.getInt("key", 5)、threshold("key", 5)、decimal("key", "0.5")、getDuration("key", Duration.ofDays(3))。 */
    private static final Pattern READ = Pattern.compile(
            "\\b(?:getInt|getLong|getString|getBoolean|getDuration|threshold|decimal|configMoney|configDuration)\\(\\s*\"([a-z][a-z0-9-]*\\.[a-z0-9.-]+)\"\\s*,\\s*([^;]*?)\\)\\s*[;,)\\.]");

    private static final Map<String, String> SEEDED = new LinkedHashMap<>();
    private static final Set<String> ALL_SEEDED = new HashSet<>();
    private static final Map<String, List<String>> READS = new LinkedHashMap<>();

    @BeforeAll
    static void load() throws IOException {
        try (Stream<Path> files = Files.list(Path.of("../db/migration"))) {
            for (Path f : files.toList()) {
                String sql = Files.readString(f);
                if (!sql.contains("sys_config")) {
                    continue;
                }
                Matcher m = SEED_ROW.matcher(sql);
                while (m.find()) {
                    ALL_SEEDED.add(m.group(1));
                    if (f.getFileName().toString().equals(SEED_FILE)) {
                        SEEDED.put(m.group(1), m.group(2));
                    }
                }
            }
        }
        for (String root : List.of("../modules", "../web", "../channel")) {
            try (Stream<Path> walk = Files.walk(Path.of(root))) {
                for (Path f : walk.filter(p ->
                                p.toString().endsWith(".java") && p.toString().contains("/src/main/"))
                        .toList()) {
                    Matcher m = READ.matcher(Files.readString(f));
                    while (m.find()) {
                        READS.computeIfAbsent(m.group(1), k -> new ArrayList<>())
                                .add(m.group(2).strip());
                    }
                }
            }
        }
    }

    /** 字面量默认值规范化成种子的写法；不是字面量（常量、方法调用）返回 null。 */
    static String literal(String def) {
        if (def.matches("\\d+")) {
            return def;
        }
        if (def.equals("true") || def.equals("false")) {
            return def;
        }
        Matcher s = Pattern.compile("^\"([^\"]*)\"$").matcher(def);
        if (s.matches()) {
            return s.group(1);
        }
        Matcher d = Pattern.compile("^Duration\\.of(Days|Hours|Minutes|Seconds)\\((\\d+)\\)$")
                .matcher(def);
        if (d.matches()) {
            long n = Long.parseLong(d.group(2));
            return switch (d.group(1)) {
                case "Days" -> "P" + n + "D";
                case "Hours" -> "PT" + n + "H";
                case "Minutes" -> "PT" + n + "M";
                default -> "PT" + n + "S";
            };
        }
        return null;
    }

    @Test
    void seedValuesEqualLiteralCodeDefaults() {
        assertThat(SEEDED).hasSizeGreaterThan(30);
        List<String> drift = new ArrayList<>();
        SEEDED.forEach((key, seed) -> {
            for (String def : READS.getOrDefault(key, List.of())) {
                String lit = literal(def);
                if (lit != null && !lit.equals(seed)) {
                    drift.add(key + ": seed=" + seed + " code=" + lit);
                }
            }
        });
        assertThat(drift).isEmpty();
    }

    /** 默认值不是字面量的键逐个对照。 */
    @Test
    void seedValuesEqualNonLiteralCodeDefaults() {
        PolicyConfig d = PolicyConfig.defaults();
        assertThat(SEEDED.get("aftersale.return-window-days")).isEqualTo(String.valueOf(d.defaultReturnDays()));
        assertThat(SEEDED.get("aftersale.quality-window-days")).isEqualTo(String.valueOf(d.qualityDays()));
        assertThat(SEEDED.get("aftersale.holiday-extension")).isEqualTo(String.valueOf(d.holidayExtension()));
        assertThat(new java.math.BigDecimal(SEEDED.get("aftersale.returnless-threshold")))
                .isEqualByComparingTo(d.returnlessThreshold().amount());
        assertThat(new java.math.BigDecimal(SEEDED.get("aftersale.fast-refund-max")))
                .isEqualByComparingTo(d.fastRefundMax().amount());
        assertThat(Duration.parse(SEEDED.get("aftersale.inr-wait"))).isEqualTo(d.inrWait());
        assertThat(new java.math.BigDecimal(SEEDED.get("aftersale.inr-auto-max")))
                .isEqualByComparingTo(d.inrAutoMax().amount());
        assertThat(SEEDED.get("aftersale.inr-max-count-90d")).isEqualTo(String.valueOf(d.inrMaxCount90d()));
        assertThat(new java.math.BigDecimal(SEEDED.get("aftersale.return-label-fee-estimate")))
                .isEqualByComparingTo(d.labelFeeEstimate().amount());
        // ServiceProofPurge.RETENTION
        assertThat(Duration.parse(SEEDED.get("fulfillment.service.proof-retention")))
                .isEqualTo(Duration.ofDays(730));
    }

    @Test
    void everyKeyReadByCodeIsSeededOrDeclaredNotOpen() {
        List<String> missing = new ArrayList<>();
        for (String key : READS.keySet()) {
            boolean notOpen = NOT_OPEN.stream().anyMatch(key::startsWith);
            if (!notOpen && !ALL_SEEDED.contains(key)) {
                missing.add(key);
            }
        }
        assertThat(missing).as("代码读取但没有种子，也没声明不开放").isEmpty();
    }
}
