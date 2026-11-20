package com.yuanyuan.common.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.ServerSocket;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

class S3ObjectStorageTest {

    final Clock clock = Clock.fixed(Instant.parse("2026-11-10T00:00:00Z"), ZoneOffset.UTC);

    StorageProperties props(String publicBase) {
        return new StorageProperties(
                "http://minio:9000",
                "http://localhost:9100",
                publicBase,
                null,
                "shop-media",
                "ak",
                "sk",
                true,
                false,
                null,
                null,
                null,
                null);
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
    void presignedGetIsShortLivedAndCappedAtTenMinutes() {
        S3ObjectStorage s = new S3ObjectStorage(props("https://cdn.example.test"), clock);
        ObjectStorage.PresignedGet get = s.presignGet("aftersale/2026/11/7-a.jpg", Duration.ofMinutes(5));
        // 签名走 S3 端点（不走公开的 CDN 前缀），有效期 5 分钟
        assertThat(get.url())
                .startsWith("http://localhost:9100/shop-media/aftersale/2026/11/7-a.jpg?")
                .contains("X-Amz-Signature=")
                .contains("X-Amz-Expires=300");
        assertThat(get.expiresAt()).isEqualTo(Instant.parse("2026-11-10T00:05:00Z"));
        // 超过上限、为空或非正数一律按 10 分钟
        assertThat(s.presignGet("aftersale/x.jpg", Duration.ofDays(7)).url()).contains("X-Amz-Expires=600");
        assertThat(s.presignGet("aftersale/x.jpg", null).url()).contains("X-Amz-Expires=600");
        assertThat(s.presignGet("aftersale/x.jpg", Duration.ZERO).url()).contains("X-Amz-Expires=600");
    }

    @Test
    void defaultPresignGetIsUnsupported() {
        ObjectStorage bare = new ObjectStorage() {
            @Override
            public PresignedPut presignPut(String key, String contentType, long contentLength, Duration ttl) {
                return null;
            }

            @Override
            public void put(String key, String contentType, byte[] content) {}

            @Override
            public String publicUrl(String key) {
                return key;
            }
        };
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> bare.presignGet("k", Duration.ofMinutes(1)))
                .isInstanceOf(UnsupportedOperationException.class);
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
        // 匿名只读商品图片前缀；售后凭证等其余前缀私有（迭代 4 #121）
        assertThat(S3ObjectStorage.publicReadPolicy("shop-media"))
                .contains("arn:aws:s3:::shop-media/product/*")
                .doesNotContain("shop-media/*")
                .doesNotContain("aftersale")
                .contains("s3:GetObject")
                .doesNotContain("s3:ListBucket");
    }

    @Test
    void publicReadPolicyCoversAssetLibraryPrefix() {
        // 公共素材库转存的供应商图片（平台 SPI G1b，platform-spi #732）与商品图同规则：只读、不列目录
        assertThat(ObjectStorage.PUBLIC_PREFIXES).containsExactly("product/", "assets/");
        assertThat(S3ObjectStorage.publicReadPolicy("shop-media"))
                .contains("arn:aws:s3:::shop-media/assets/*")
                .contains("arn:aws:s3:::shop-media/product/*");
    }

    @Test
    void ensureBucketReportsFailureWhenStorageUnreachable() {
        StorageProperties p = new StorageProperties(
                "http://127.0.0.1:1",
                "http://localhost:9100",
                null,
                "us-east-1",
                "shop-media",
                "ak",
                "sk",
                true,
                true,
                null,
                null,
                null,
                null);
        assertThat(new S3ObjectStorage(p, clock).ensureBucket()).isFalse();
    }

    /** 对端接受连接但不回话：总超时兜住，不会把调用线程挂住（变更 iteration-5 #303）。 */
    @Test
    void serverSideCallsAreBoundedByTheConfiguredTimeouts() throws Exception {
        try (ServerSocket silent = new ServerSocket(0)) {
            StorageProperties p = new StorageProperties(
                    "http://127.0.0.1:" + silent.getLocalPort(),
                    "http://localhost:9100",
                    null,
                    "us-east-1",
                    "shop-media",
                    "ak",
                    "sk",
                    true,
                    false,
                    Duration.ofMillis(200),
                    Duration.ofMillis(200),
                    Duration.ofMillis(300),
                    Duration.ofMillis(600));
            assertThat(p.apiCallTimeout()).isEqualTo(Duration.ofMillis(600));
            long start = System.nanoTime();
            S3ObjectStorage s = new S3ObjectStorage(p, clock);
            assertThatThrownBy(() -> s.exists("k")).isInstanceOf(RuntimeException.class);
            assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(5));
        }
    }

    @Test
    void timeoutDefaultsApplyWhenNotConfigured() {
        StorageProperties p = props(null);
        assertThat(p.connectTimeout()).isEqualTo(Duration.ofSeconds(2));
        assertThat(p.socketTimeout()).isEqualTo(Duration.ofSeconds(30));
        assertThat(p.apiCallAttemptTimeout()).isEqualTo(Duration.ofSeconds(30));
        assertThat(p.apiCallTimeout()).isEqualTo(Duration.ofSeconds(60));
    }
}
