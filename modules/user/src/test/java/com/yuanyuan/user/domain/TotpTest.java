package com.yuanyuan.user.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

/** RFC 6238 附录 B 的 SHA1 测试向量（取后 6 位）。 */
class TotpTest {

    static final String SECRET = Totp.base32Encode("12345678901234567890".getBytes(StandardCharsets.US_ASCII));

    @Test
    void matchesRfc6238Vectors() {
        assertThat(SECRET).isEqualTo("GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ");
        assertThat(Totp.code(SECRET, Totp.stepAt(59))).isEqualTo("287082");
        assertThat(Totp.code(SECRET, Totp.stepAt(1111111109))).isEqualTo("081804");
        assertThat(Totp.code(SECRET, Totp.stepAt(1234567890))).isEqualTo("005924");
        assertThat(Totp.code(SECRET, Totp.stepAt(2000000000))).isEqualTo("279037");
    }

    @Test
    void acceptsOneStepClockSkewOnly() {
        long t = 1_800_000_000L;
        String now = Totp.code(SECRET, Totp.stepAt(t));
        assertThat(Totp.verify(SECRET, now, t)).isEqualTo(Totp.stepAt(t));
        assertThat(Totp.verify(SECRET, now, t + 30)).isEqualTo(Totp.stepAt(t));
        assertThat(Totp.verify(SECRET, now, t + 90)).isEqualTo(-1);
        assertThat(Totp.verify(SECRET, "12345", t)).isEqualTo(-1);
        assertThat(Totp.verify(SECRET, null, t)).isEqualTo(-1);
    }

    @Test
    void base32RoundTripAndOtpauthUri() {
        String s = Totp.newSecret();
        assertThat(Totp.base32Decode(s)).hasSize(20);
        assertThat(Totp.otpauthUri("VS Mall Admin", "a@example.test", s))
                .startsWith("otpauth://totp/VS%20Mall%20Admin:a%40example.test?secret=" + s)
                .contains("issuer=VS%20Mall%20Admin");
    }
}
