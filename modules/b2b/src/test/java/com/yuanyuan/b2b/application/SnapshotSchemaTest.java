package com.yuanyuan.b2b.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.b2b.api.PublishFailCode;
import com.yuanyuan.b2b.domain.PublishFailure;
import java.time.Instant;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.Test;

/** 生成的快照符合站点契约 snapshot.schema.json；不符合的一律在上传前拒绝。 */
class SnapshotSchemaTest {

    private static final Instant NOW = Instant.parse("2026-11-24T15:30:00Z");

    @Test
    void matchesSchema() {
        assertThat(SnapshotValidator.problems(json())).isEmpty();
    }

    @Test
    void schemaIsTheSiteContractVerbatim() throws Exception {
        try (var in = getClass().getResourceAsStream("/b2b/snapshot.schema.json")) {
            String schema = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            assertThat(schema)
                    .contains("\"packaging\": { \"$ref\": \"#/$defs/textList\" }")
                    .contains("https://voyageseekllc.com/contract/snapshot.schema.json");
        }
    }

    @Test
    void violationsAreReported() {
        rejects(s -> s.replace("\"schemaVersion\":1", "\"schemaVersion\":2"));
        rejects(s -> s.replace("2026-11-24T15:30:00Z", "yesterday"));
        rejects(s -> s.replaceFirst("\"slug\":\"pin\"", "\"slug\":\"Bad Slug\""));
        rejects(s -> s.replaceFirst("media/[0-9a-f]{64}", "media/short"));
        rejects(s -> s.replaceFirst("\"moqQty\":null", "\"moqQty\":0"));
        rejects(s -> s.replaceFirst("\"refNo\":", "\"familyId\":1,\"refNo\":"));
        rejects(s -> s.replaceFirst("\"packaging\":\\{[^}]*}", "\"packaging\":{\"en\":\"\",\"zh\":\"\"}"));
        // 语义规则（schema 管不到的）也在同一处查
        rejects(s -> s.replace("\"from\":\"/old-mug\"", "\"from\":\"/product-mug\""));
        rejects(s -> s.replace("\"refNo\":\"R-2\"", "\"refNo\":\"R-1\""));
    }

    @Test
    void oversizedSnapshotIsRejectedBeforeUpload() {
        String big = json().replaceFirst("\"en\":\"Description\"", "\"en\":\"" + "x".repeat(21 << 20) + "\"");
        assertThat(SnapshotValidator.problems(big)).isEmpty();
        assertThatThrownBy(() -> SnapshotValidator.requireValid(big))
                .satisfies(e -> assertThat(((PublishFailure) e).detail()).contains("20 MB"));
    }

    @Test
    void requireValidThrowsWithShortReason() {
        String bad = json().replaceFirst("\"slug\":\"pin\"", "\"slug\":\"Bad Slug\"");
        assertThatThrownBy(() -> SnapshotValidator.requireValid(bad)).satisfies(e -> {
            PublishFailure f = (PublishFailure) e;
            assertThat(f.code()).isEqualTo(PublishFailCode.INVALID_SNAPSHOT);
            assertThat(f.detail()).contains("slug");
            assertThat(f.reason().length()).isLessThanOrEqualTo(255);
        });
    }

    private static String json() {
        return SnapshotJson.write(
                SnapshotBuilder.build(SnapshotFixtures.standard().source(), SnapshotFixtures::mediaKey, NOW)
                        .model());
    }

    private static void rejects(UnaryOperator<String> change) {
        String ok = json();
        String bad = change.apply(ok);
        assertThat(bad).isNotEqualTo(ok);
        assertThat(SnapshotValidator.problems(bad)).isNotEmpty();
    }
}
