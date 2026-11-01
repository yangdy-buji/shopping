package com.yuanyuan.common.storage;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

class S3ObjectStorageTest {

    final Clock clock = Clock.fixed(Instant.parse("2026-11-10T00:00:00Z"), ZoneOffset.UTC);

    StorageProperties props(String publicBase) {
        return new StorageProperties(
                "http://minio:9000", "http://localhost:9100", publicBase, null, "shop-media", "ak", "sk", true, false);
    }

    @Test
    void presignsAgainstPublicEndpointWithPathStyle() {
        S3ObjectStorage s = new S3ObjectStorage(props(null), clock);
        ObjectStorage.PresignedPut put =
                s.presignPut("product/2026/11/1.jpg", "image/jpeg", 1234, Duration.ofMinutes(10));
        // 签名包含 host：必须是浏览器可达的公网端点，而不是 compose 内部地址
        assertThat(put.url())
                .startsWith("http://localhost:9100/shop-media/product/2026/11/1.jpg?")
                .contains("X-Amz-Signature=")
                .contains("X-Amz-Expires=600")
                .contains("content-type");
        assertThat(put.expiresAt()).isEqualTo(Instant.parse("2026-11-10T00:10:00Z"));
    }

    @Test
    void publicUrlUsesCdnBaseWhenConfigured() {
        assertThat(new S3ObjectStorage(props(null), clock).publicUrl("a/b.png"))
                .isEqualTo("http://localhost:9100/shop-media/a/b.png");
        assertThat(new S3ObjectStorage(props("https://cdn.example.test/"), clock).publicUrl("a/b.png"))
                .isEqualTo("https://cdn.example.test/a/b.png");
    }

    @Test
    void defaultsRegionAndBuildsPublicReadPolicy() {
        assertThat(props(null).region()).isEqualTo("us-east-1");
        assertThat(S3ObjectStorage.publicReadPolicy("shop-media"))
                .contains("arn:aws:s3:::shop-media/*")
                .contains("s3:GetObject");
    }

    @Test
    void ensureBucketReportsFailureWhenStorageUnreachable() {
        StorageProperties p = new StorageProperties(
                "http://127.0.0.1:1", "http://localhost:9100", null, "us-east-1", "shop-media", "ak", "sk", true, true);
        assertThat(new S3ObjectStorage(p, clock).ensureBucket()).isFalse();
    }
}
