package com.yuanyuan.user.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.user.domain.AuditRetentionPolicy.RetentionClass;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class AuditRetentionPolicyTest {

    @ParameterizedTest
    @ValueSource(
            strings = {
                "payment:refund:retry",
                "payment:reconcile:resolve",
                "aftersale:force-refund",
                "cs:compensation:payout",
                "inventory:opening-balance",
                "inventory:adjustment:confirm",
                "product:price:change",
                "product:price:msrp:verify",
                "tax:config:update",
                "tax:code-mapping:update",
                "report:finance:export",
                "report:consistency:recheck",
                "settlement:opening-inventory:post",
                "promotion:coupon:issue",
                "fulfillment:label:batch",
                "fulfillment:voucher:redeem",
                "system:config:update"
            })
    void financialActionsAreKeptSevenYears(String action) {
        assertThat(AuditRetentionPolicy.classify(action)).isEqualTo(RetentionClass.SEVEN_YEARS);
        assertThat(AuditRetentionPolicy.oneYear(action)).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"cms:page:publish", "notification:log:search", "system:job:run", "product:offer:save"})
    void generalActionsAreKeptOneYear(String action) {
        assertThat(AuditRetentionPolicy.classify(action)).isEqualTo(RetentionClass.ONE_YEAR);
    }

    @Test
    void b2bActionsAreKeptOneYear() {
        assertThat(AuditRetentionPolicy.classify("b2b:category:save")).isEqualTo(RetentionClass.ONE_YEAR);
        assertThat(AuditRetentionPolicy.oneYear("b2b:kb:publish")).isTrue();
    }

    @Test
    void b2bContactActionsAreKeptSevenYears() {
        for (String action : new String[] {"b2b:contact:view", "b2b:contact:export", "b2b:contact:anonymize"}) {
            assertThat(AuditRetentionPolicy.classify(action)).isEqualTo(RetentionClass.SEVEN_YEARS);
            assertThat(AuditRetentionPolicy.oneYear(action)).isFalse();
        }
    }

    @Test
    void chatActionsAreKeptOneYear() {
        assertThat(AuditRetentionPolicy.classify("chat:session:takeover")).isEqualTo(RetentionClass.ONE_YEAR);
    }

    @Test
    void unknownActionsAreNotDeletedEarly() {
        assertThat(AuditRetentionPolicy.classify("brand-new:thing")).isEqualTo(RetentionClass.UNCLASSIFIED);
        assertThat(AuditRetentionPolicy.oneYear("brand-new:thing")).isFalse();
        assertThat(AuditRetentionPolicy.oneYear(null)).isFalse();
    }

    /** 守护：写审计的代码里出现的 action 都要分类。新 action 没分类时按 7 年保留、不丢，但要在这里被发现。 */
    @Test
    void everyAuditActionInTheCodeIsClassified() throws IOException {
        Pattern literal = Pattern.compile("\"([a-z_-]+:[a-z_:-]+)\"");
        Set<String> unclassified = new TreeSet<>();
        for (String root : new String[] {"../../web", "../../modules", "../../channel"}) {
            try (Stream<Path> files = Files.walk(Path.of(root))) {
                for (Path f : files.filter(p ->
                                p.toString().endsWith(".java") && p.toString().contains("/src/main/"))
                        .toList()) {
                    String src = Files.readString(f);
                    if (!src.contains("AuditRecordCommand") && !src.contains("audit(") && !src.contains("audited(")) {
                        continue;
                    }
                    Matcher m = literal.matcher(src);
                    while (m.find()) {
                        // 同一文件里也可能有权限点（如 product:offer）；只查形如 a:b:c 或已知 action 形状的三段式与两段式都查
                        if (AuditRetentionPolicy.classify(m.group(1)) == RetentionClass.UNCLASSIFIED) {
                            unclassified.add(m.group(1));
                        }
                    }
                }
            }
        }
        assertThat(unclassified).isEmpty();
    }
}
