package com.yuanyuan.b2b.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.common.crypto.Hashes;
import java.io.InputStream;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 规范化 JSON 与内容哈希：站点契约 contract/canonical-vectors.json（原样拷贝）两边都要算出同样的结果。 */
class SnapshotJsonTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Test
    void canonicalVectorsMatch() throws Exception {
        JsonNode vectors;
        try (InputStream in = getClass().getResourceAsStream("/b2b/canonical-vectors.json")) {
            vectors = JSON.readTree(in.readAllBytes());
        }
        assertThat(vectors.size()).isGreaterThanOrEqualTo(4);
        for (JsonNode v : vectors) {
            String name = v.get("name").asString();
            String canonical = SnapshotJson.canonical(v.get("input"));
            assertThat(canonical).as(name).isEqualTo(v.get("canonical").asString());
            assertThat(Hashes.sha256Hex(canonical))
                    .as(name)
                    .isEqualTo(v.get("sha256").asString());
        }
    }

    @Test
    void keysSortByCodePointNotByUtf16Unit() {
        // U+FF5E 的 UTF-16 码元大于 U+1F600 的高位代理，按码点反过来；前缀短的在前
        JsonNode n = JSON.readTree("{\"\\uD83D\\uDE00\":1,\"\\uFF5E\":2,\"ab\":3,\"a\":4}");
        assertThat(SnapshotJson.canonical(n)).isEqualTo("{\"a\":4,\"ab\":3,\"\uFF5E\":2,\"\uD83D\uDE00\":1}");
    }

    @Test
    void loneSurrogatesAreEscapedLowercase() {
        assertThat(SnapshotJson.canonical(JSON.valueToTree("\uD83D"))).isEqualTo("\"\\ud83d\"");
        assertThat(SnapshotJson.canonical(JSON.valueToTree("x\uDE00y"))).isEqualTo("\"x\\ude00y\"");
        assertThat(SnapshotJson.canonical(JSON.valueToTree("\uD83D\uDE00"))).isEqualTo("\"\uD83D\uDE00\"");
    }

    @Test
    void fractionsAreRejected() {
        assertThatThrownBy(() -> SnapshotJson.canonical(JSON.readTree("{\"a\":1.5}")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void contentHashIgnoresVersionAndTime() {
        JsonNode a = JSON.readTree("{\"schemaVersion\":1,\"catalogVersion\":\"x\",\"generatedAt\":\"y\",\"kb\":[]}");
        JsonNode b = JSON.readTree("{\"kb\":[],\"catalogVersion\":\"z\",\"generatedAt\":\"w\",\"schemaVersion\":1}");
        assertThat(SnapshotJson.contentSha256(a)).isEqualTo(SnapshotJson.contentSha256(b));
        assertThat(SnapshotJson.contentSha256(a)).isEqualTo(Hashes.sha256Hex("{\"kb\":[],\"schemaVersion\":1}"));
    }
}
