package com.yuanyuan.b2b.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.b2b.domain.SiteStorage;
import com.yuanyuan.common.crypto.Hashes;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * 真实 R2 冒烟（MinIO 通过不代表 R2 通过，尤其是 SDK 的校验和）。类名不以 Test 结尾，门禁不跑；手动：
 * {@code set -a; . ~/.config/yuanyuan/b2b-site.staging.secrets; set +a;
 * ./mvnw -pl modules/b2b -am package -Dtest=R2SiteStorageSmoke -Dsurefire.failIfNoSpecifiedTests=false}。
 * 只写随机子前缀 {@code {prefix}_smoke-…/}，结束删除。
 */
@EnabledIfEnvironmentVariable(named = "B2B_SITE_S3_ENDPOINT", matches = ".+")
class R2SiteStorageSmoke {

    @Test
    void putGetOverwriteAndPutIfAbsent() {
        String base = System.getenv("B2B_SITE_S3_PREFIX");
        SiteStorageProperties props = new SiteStorageProperties(
                System.getenv("B2B_SITE_S3_ENDPOINT"),
                System.getenv("B2B_SITE_S3_REGION"),
                System.getenv("B2B_SITE_S3_BUCKET"),
                base + "_smoke-" + UUID.randomUUID() + "/",
                System.getenv("B2B_SITE_S3_ACCESS_KEY"),
                System.getenv("B2B_SITE_S3_SECRET_KEY"));
        SiteStorage s = B2bStorageConfiguration.create(props, Clock.systemUTC());
        byte[] img = new byte[200_000];
        for (int i = 0; i < img.length; i++) {
            img[i] = (byte) (i * 31);
        }
        String media = "media/" + Hashes.sha256Hex(img) + ".webp";
        try {
            assertThat(s.get("latest.json")).isEmpty();
            AtomicInteger loads = new AtomicInteger();
            for (int i = 0; i < 2; i++) {
                s.putIfAbsent(media, "image/webp", () -> {
                    loads.incrementAndGet();
                    return img;
                });
            }
            assertThat(loads).hasValue(1);
            assertThat(s.get(media)).hasValue(img);
            byte[] one = "{\"catalogVersion\":\"1 中文\"}".getBytes(StandardCharsets.UTF_8);
            byte[] two = "{\"catalogVersion\":\"2\"}".getBytes(StandardCharsets.UTF_8);
            s.put("latest.json", "application/json", one);
            assertThat(s.get("latest.json")).hasValue(one);
            s.put("latest.json", "application/json", two);
            assertThat(s.get("latest.json")).hasValue(two);
        } finally {
            ((R2SiteStorage) s).delete("latest.json");
            ((R2SiteStorage) s).delete(media);
        }
        assertThat(s.get("latest.json")).isEmpty();
        assertThat(s.get(media)).isEmpty();
    }
}
