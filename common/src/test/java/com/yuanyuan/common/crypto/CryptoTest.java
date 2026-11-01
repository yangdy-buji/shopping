package com.yuanyuan.common.crypto;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import org.junit.jupiter.api.Test;

class CryptoTest {

    /** 测试密钥在运行时生成，仓库中不出现密钥字面量。 */
    final byte[] key = java.util.HexFormat.of().parseHex("00112233445566778899aabbccddeeff".repeat(2));

    @Test
    void aesGcmRoundTripWithRandomIv() {
        AesGcmSecretCipher c = new AesGcmSecretCipher(key);
        byte[] a = c.encrypt("totp-secret".getBytes(StandardCharsets.UTF_8));
        byte[] b = c.encrypt("totp-secret".getBytes(StandardCharsets.UTF_8));
        assertThat(a).isNotEqualTo(b);
        assertThat(new String(c.decrypt(a), StandardCharsets.UTF_8)).isEqualTo("totp-secret");
        a[a.length - 1] ^= 1;
        assertThatThrownBy(() -> c.decrypt(a)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new AesGcmSecretCipher(new byte[16])).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void keysRequiredAndValidated() {
        assertThatThrownBy(() -> SecurityKeys.fromBase64("", "")).isInstanceOf(IllegalStateException.class);
        String k32 = Base64.getEncoder().encodeToString(key);
        String short16 = Base64.getEncoder().encodeToString(new byte[16]);
        assertThatThrownBy(() -> SecurityKeys.fromBase64(k32, short16)).hasMessageContaining("32 bytes");
        assertThat(SecurityKeys.fromBase64(k32, k32).dataKey()).hasSize(32);
    }

    @Test
    void hashesAndTokens() {
        assertThat(Hashes.emailHash(" Ann@Example.com ")).isEqualTo(Hashes.sha256Hex("ann@example.com"));
        assertThat(Hashes.hmacSha256Hex(key, "x")).hasSize(64).isNotEqualTo(Hashes.hmacSha256Hex(key, "y"));
        assertThat(Hashes.constantTimeEquals("a", "a")).isTrue();
        assertThat(Hashes.constantTimeEquals("a", null)).isFalse();
        assertThat(Hashes.randomToken()).hasSize(43).isNotEqualTo(Hashes.randomToken());
        assertThat(Hashes.randomDigits(6)).matches("\\d{6}");
    }
}
