package com.yuanyuan.user.application;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.common.crypto.SecurityKeys;
import com.yuanyuan.notification.api.NotificationSendApi;
import com.yuanyuan.user.infrastructure.OtpChallengeMapper;
import com.yuanyuan.user.infrastructure.OtpChallengeRow;
import com.yuanyuan.user.infrastructure.RedisRateLimiter;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Base64;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * 回归：验证码校验须先原子占用一次尝试（attempts &lt; max_attempts 的条件更新）再比对。原实现先读 attempts、比对、失败再计次，
 * 并发请求都读到同一个 attempts，可在计次生效前并行猜远超 5 次。
 */
class OtpServiceTest {

    static final Instant NOW = Instant.parse("2026-11-09T00:00:00Z");
    static final String EMAIL = "ann@example.test";

    final OtpChallengeMapper challenges = mock(OtpChallengeMapper.class);
    final JdbcClient jdbc = mock(JdbcClient.class, RETURNS_DEEP_STUBS);
    final SecurityKeys keys = SecurityKeys.fromBase64(
            Base64.getEncoder().encodeToString(new byte[32]),
            Base64.getEncoder().encodeToString(new byte[32]));
    OtpService otp;

    @BeforeEach
    void setUp() {
        otp = new OtpService(
                challenges,
                jdbc,
                mock(RedisRateLimiter.class),
                mock(NotificationSendApi.class),
                keys,
                mock(RiskGate.class),
                Clock.fixed(NOW, ZoneOffset.UTC));
        OtpChallengeRow row = new OtpChallengeRow();
        row.id = 42L;
        row.purpose = "LOGIN";
        row.targetHash = Hashes.emailHash(EMAIL);
        row.codeHash = Hashes.hmacSha256Hex(keys.hmacKey(), "otp:42:123456");
        row.attempts = 0; // 读到的快照：其他并发请求已占满计次，但快照还看不到
        row.maxAttempts = 5;
        row.expiresAt = LocalDateTime.ofInstant(NOW, ZoneOffset.UTC).plusMinutes(5);
        when(challenges.selectById(42L)).thenReturn(row);
    }

    @Test
    void correctCodeIsRejectedOnceConcurrentAttemptsExhaustedTheBudget() {
        when(jdbc.sql(contains("attempts < max_attempts"))
                        .param(anyString(), org.mockito.ArgumentMatchers.any())
                        .update())
                .thenReturn(0);

        assertThatThrownBy(() -> otp.verify(42L, EMAIL, "LOGIN", "123456"))
                .extracting("code")
                .isEqualTo("AUTH_OTP_TOO_MANY_ATTEMPTS");
    }

    @Test
    void correctCodeWithinBudgetIsConsumed() {
        when(jdbc.sql(contains("attempts < max_attempts"))
                        .param(anyString(), org.mockito.ArgumentMatchers.any())
                        .update())
                .thenReturn(1);
        when(jdbc.sql(contains("consumed_at = :now"))
                        .param(anyString(), org.mockito.ArgumentMatchers.any())
                        .param(anyString(), org.mockito.ArgumentMatchers.any())
                        .update())
                .thenReturn(1);

        assertThatCode(() -> otp.verify(42L, EMAIL, "LOGIN", "123456")).doesNotThrowAnyException();
        assertThatThrownBy(() -> otp.verify(42L, EMAIL, "LOGIN", "000000"))
                .extracting("code")
                .isEqualTo("AUTH_OTP_INVALID");
    }
}
