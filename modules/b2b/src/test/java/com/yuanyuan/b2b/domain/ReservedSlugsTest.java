package com.yuanyuan.b2b.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.common.crypto.Hashes;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 站点旧跳转占用的 slug（站点 contract/reserved-slugs.json 的原样拷贝）：新商品不能用，否则页面永远被 301 走。 */
class ReservedSlugsTest {

    /** 站点仓库 contract/reserved-slugs.json 的 SHA-256；站点重新生成后连同文件一起更新（cp 过来，不手改）。 */
    private static final String CONTRACT_SHA256 = "4420d87f23b99f4326dcd3526b8d2aeb2308fa7ade8e8ed097244c3161c7cf25";

    @Test
    void copyIsTheSiteContractVerbatim() throws Exception {
        try (var in = getClass().getResourceAsStream("/b2b/reserved-slugs.json")) {
            String file = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            assertThat(Hashes.sha256Hex(file)).isEqualTo(CONTRACT_SHA256);
        }
    }

    @Test
    void legacyRedirectSourcesAreReserved() {
        for (String slug : List.of("ceramic-mug", "custom-canvas-tote", "soy-wax-candle", "cotton-crew-tee")) {
            assertThat(ReservedSlugs.redirected(slug)).as(slug).isTrue();
        }
        for (String slug : new String[] {null, "", "catalog", "enamel-pin-set", "ceramic-mug-2", "gifts-crafts"}) {
            assertThat(ReservedSlugs.redirected(slug)).as(String.valueOf(slug)).isFalse();
        }
    }
}
