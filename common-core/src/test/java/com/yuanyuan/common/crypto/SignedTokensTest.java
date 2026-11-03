package com.yuanyuan.common.crypto;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/** 短时签名令牌：签名、用途隔离、过期、篡改（迭代 5 切片 5A）。 */
class SignedTokensTest {

    static final byte[] KEY = "0123456789abcdef0123456789abcdef".getBytes(StandardCharsets.UTF_8);
    static final Instant NOW = Instant.parse("2026-11-03T12:00:00Z");

    @Test
    void roundTripPurposeAndExpiry() {
        String t = SignedTokens.issue(KEY, "voucher-redeem", "VC123.45", NOW.plusSeconds(90));
        assertThat(SignedTokens.verify(KEY, "voucher-redeem", t, NOW)).contains("VC123.45");
        assertThat(SignedTokens.verify(KEY, "voucher-redeem", t, NOW.plusSeconds(90)))
                .contains("VC123.45");
        assertThat(SignedTokens.verify(KEY, "voucher-redeem", t, NOW.plusSeconds(91)))
                .isEmpty();
        assertThat(SignedTokens.verify(KEY, "step-up:VIEW_CREDENTIAL", t, NOW)).isEmpty();
        assertThat(SignedTokens.verify(
                        "another-key-another-key-another-k".getBytes(StandardCharsets.UTF_8), "voucher-redeem", t, NOW))
                .isEmpty();
    }

    @Test
    void tamperedOrMalformedTokensAreRejected() {
        String t = SignedTokens.issue(KEY, "p", "42", NOW.plusSeconds(60));
        assertThat(SignedTokens.verify(KEY, "p", t + "x", NOW)).isEmpty();
        assertThat(SignedTokens.verify(KEY, "p", "x" + t, NOW)).isEmpty();
        assertThat(SignedTokens.verify(KEY, "p", null, NOW)).isEmpty();
        assertThat(SignedTokens.verify(KEY, "p", ".", NOW)).isEmpty();
        assertThat(SignedTokens.verify(KEY, "p", "!!!.###", NOW)).isEmpty();
        assertThat(SignedTokens.verify(KEY, "p", "a".repeat(600), NOW)).isEmpty();
    }
}
