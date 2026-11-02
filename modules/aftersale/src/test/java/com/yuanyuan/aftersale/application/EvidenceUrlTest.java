package com.yuanyuan.aftersale.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.common.storage.ObjectStorage;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 售后凭证展示地址（迭代 4 #121）：只为 aftersale/ 前缀签发短时签名 GET，其他键不展示。 */
class EvidenceUrlTest {

    final List<Duration> ttls = new ArrayList<>();

    final ObjectStorage storage = new ObjectStorage() {
        @Override
        public PresignedPut presignPut(String key, String contentType, long contentLength, Duration ttl) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void put(String key, String contentType, byte[] content) {
            throw new UnsupportedOperationException();
        }

        @Override
        public String publicUrl(String key) {
            return "https://public.example.test/" + key;
        }

        @Override
        public PresignedGet presignGet(String key, Duration ttl) {
            ttls.add(ttl);
            return new PresignedGet("https://s3.example.test/" + key + "?X-Amz-Signature=sig", Instant.EPOCH);
        }
    };

    @Test
    void signsOnlyEvidenceKeysWithTenMinuteTtl() {
        assertThat(AftersaleViews.evidenceUrl(storage, "aftersale/2026/11/7-a.jpg"))
                .isEqualTo("https://s3.example.test/aftersale/2026/11/7-a.jpg?X-Amz-Signature=sig");
        assertThat(ttls).containsExactly(Duration.ofMinutes(10));
    }

    @Test
    void neverSignsOtherKeysOrPublicUrls() {
        // S-03 之前可能存进库的任意键：不签名、不展示（签任意键等于越权读任意对象）
        assertThat(AftersaleViews.evidenceUrl(storage, "product/2026/11/1.jpg")).isNull();
        assertThat(AftersaleViews.evidenceUrl(storage, "aftersale/../product/x.jpg"))
                .isNull();
        assertThat(AftersaleViews.evidenceUrl(storage, "https://evil.example/x.jpg"))
                .isNull();
        assertThat(AftersaleViews.evidenceUrl(storage, null)).isNull();
        assertThat(ttls).isEmpty();
    }

    @Test
    void withoutStorageReturnsTheKey() {
        assertThat(AftersaleViews.evidenceUrl(null, "aftersale/z.jpg")).isEqualTo("aftersale/z.jpg");
    }
}
