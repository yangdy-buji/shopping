package com.yuanyuan.user.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class ApiKeysTest {

    @Test
    void idleCountsFromLastUseOrCreation() {
        java.time.Instant now = java.time.Instant.parse("2026-11-04T00:00:00Z");
        java.time.Instant d90 = now.minus(java.time.Duration.ofDays(90));
        java.time.Instant d89 = now.minus(java.time.Duration.ofDays(89));
        assertThat(ApiKeys.idle(d90, d89, now, 90)).isTrue();
        assertThat(ApiKeys.idle(d89, d90, now, 90)).isFalse();
        assertThat(ApiKeys.idle(null, d90, now, 90)).isTrue();
        assertThat(ApiKeys.idle(null, d89, now, 90)).isFalse();
    }

    @Test
    void generatedKeyHasDisplayablePrefixAndParses() {
        ApiKeys.Generated g = ApiKeys.generate();
        assertThat(g.prefix()).startsWith("yy_live_").hasSize(16);
        assertThat(g.plaintext()).startsWith(g.prefix() + "_").hasSize(16 + 1 + 43);
        assertThat(ApiKeys.prefixOf(g.plaintext())).contains(g.prefix());
        assertThat(ApiKeys.generate().plaintext()).isNotEqualTo(g.plaintext());
    }

    @Test
    void malformedKeysAreRejectedWithoutLookup() {
        assertThat(ApiKeys.prefixOf(null)).isEmpty();
        assertThat(ApiKeys.prefixOf("yy_live_abc")).isEmpty();
        assertThat(ApiKeys.prefixOf("sk_live_abcd1234_" + "a".repeat(43))).isEmpty();
        assertThat(ApiKeys.prefixOf("yy_live_ABCD1234_" + "a".repeat(43))).isEmpty();
    }

    @Test
    void hashIsKeyedAndStable() {
        byte[] k1 = "k1-k1-k1-k1-k1-k1-k1-k1-k1-k1-k1-k1".getBytes(StandardCharsets.UTF_8);
        byte[] k2 = "k2-k2-k2-k2-k2-k2-k2-k2-k2-k2-k2-k2".getBytes(StandardCharsets.UTF_8);
        assertThat(ApiKeys.hash(k1, "x"))
                .hasSize(64)
                .isEqualTo(ApiKeys.hash(k1, "x"))
                .isNotEqualTo(ApiKeys.hash(k2, "x"));
    }
}
