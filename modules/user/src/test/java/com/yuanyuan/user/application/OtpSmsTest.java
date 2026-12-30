package com.yuanyuan.user.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.common.crypto.SecurityKeys;
import com.yuanyuan.notification.api.NotificationSendApi;
import com.yuanyuan.user.api.RiskApi;
import com.yuanyuan.user.api.UserError;
import com.yuanyuan.user.infrastructure.OtpChallengeMapper;
import com.yuanyuan.user.infrastructure.OtpChallengeRow;
import com.yuanyuan.user.infrastructure.RedisRateLimiter;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.simple.JdbcClient;

/** 短信验证码（中国站 cn-#27）：挑战 channel = SMS、手机号哈希与邮箱分开、通知走 SMS 渠道、风控不带邮箱与明文手机号。 */
class OtpSmsTest {

    static final Instant NOW = Instant.parse("2026-12-03T00:00:00Z");
    static final String PHONE = "+8613800138000";

    final OtpChallengeMapper challenges = mock(OtpChallengeMapper.class);
    final JdbcClient jdbc = mock(JdbcClient.class, RETURNS_DEEP_STUBS);
    final SecurityKeys keys = SecurityKeys.fromBase64(
            Base64.getEncoder().encodeToString(new byte[32]),
            Base64.getEncoder().encodeToString(new byte[32]));
    final RedisRateLimiter limiter = mock(RedisRateLimiter.class);
    final NotificationSendApi notifications = mock(NotificationSendApi.class);
    final RiskGate risk = mock(RiskGate.class);
    final SmsQuota quota = mock(SmsQuota.class);
    OtpService otp;

    @BeforeEach
    void setUp() {
        when(limiter.tryAcquireCooldown(anyString(), any())).thenReturn(true);
        when(challenges.insert(any(OtpChallengeRow.class))).thenAnswer(i -> {
            i.<OtpChallengeRow>getArgument(0).id = 51L;
            return 1;
        });
        otp = new OtpService(
                challenges, jdbc, limiter, notifications, keys, risk, quota, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    /** 测试账号号段没有机主（cn-#157）：不发短信，也不占风控与短信限量。 */
    @Test
    void neverTextsTheTestAccountRange() {
        assertThatThrownBy(() -> otp.sendSms("+8614200000000", "RESET_PASSWORD", "1.1.1.1", "dev", 7L, null))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.code()).isEqualTo(UserError.AUTH_OTP_SEND_FAILED.code()));
        verifyNoInteractions(notifications, quota, risk, challenges);
    }

    @Test
    void sendsAnSmsChallengeKeyedByThePhoneHash() {
        when(notifications.sendNow(any())).thenReturn(new NotificationSendApi.SendResult("M1", "SENT"));
        long id = otp.sendSms(PHONE, "LOGIN", "1.1.1.1", "dev", 0L, null);
        assertThat(id).isEqualTo(51L);

        ArgumentCaptor<OtpChallengeRow> row = ArgumentCaptor.forClass(OtpChallengeRow.class);
        verify(challenges).insert(row.capture());
        assertThat(row.getValue().channel).isEqualTo("SMS");
        assertThat(row.getValue().targetHash)
                .isEqualTo(OtpService.phoneHash(PHONE))
                .isNotEqualTo(Hashes.emailHash(PHONE));
        verify(limiter)
                .tryAcquireCooldown(org.mockito.ArgumentMatchers.eq("otp:cd:" + OtpService.phoneHash(PHONE)), any());

        ArgumentCaptor<NotificationSendApi.SendNowCommand> cmd =
                ArgumentCaptor.forClass(NotificationSendApi.SendNowCommand.class);
        verify(notifications).sendNow(cmd.capture());
        assertThat(cmd.getValue().channel()).isEqualTo("SMS");
        assertThat(cmd.getValue().templateCode()).isEqualTo("AUTH_OTP");
        assertThat(cmd.getValue().address()).isEqualTo(PHONE);
        assertThat(cmd.getValue().variables()).containsKey("code");

        ArgumentCaptor<RiskApi.RiskAssessRequest> req = ArgumentCaptor.forClass(RiskApi.RiskAssessRequest.class);
        verify(risk)
                .require(req.capture(), org.mockito.ArgumentMatchers.isNull(), org.mockito.ArgumentMatchers.eq(false));
        assertThat(req.getValue().email()).isNull();
        assertThat(req.getValue().attributes()).containsEntry("phoneHash", OtpService.phoneHash(PHONE));
        assertThat(req.getValue().attributes().values()).doesNotContain(PHONE);
    }

    @Test
    void smsThatCouldNotBeSentGetsThePlainMessageWithoutTheSocialHint() {
        when(notifications.sendNow(any())).thenReturn(new NotificationSendApi.SendResult("M1", "FAILED"));
        assertThatThrownBy(() -> otp.sendSms(PHONE, "LOGIN", "1.1.1.1", "dev", 0L, null))
                .isInstanceOfSatisfying(BizException.class, e -> {
                    assertThat(e.code()).isEqualTo("AUTH_OTP_SEND_FAILED");
                    assertThat(e.messageKey()).isEqualTo("AUTH_OTP_SEND_FAILED");
                });
        verify(limiter).reset("otp:cd:" + OtpService.phoneHash(PHONE));
    }

    @Test
    void anSmsChallengeCannotBeVerifiedAsEmailAndViceVersa() {
        OtpChallengeRow sms = new OtpChallengeRow();
        sms.id = 60L;
        sms.channel = "SMS";
        sms.purpose = "LOGIN";
        sms.targetHash = OtpService.phoneHash(PHONE);
        sms.codeHash = Hashes.hmacSha256Hex(keys.hmacKey(), "otp:60:123456");
        sms.attempts = 0;
        sms.maxAttempts = 5;
        sms.expiresAt = LocalDateTime.ofInstant(NOW, ZoneOffset.UTC).plusMinutes(5);
        when(challenges.selectById(60L)).thenReturn(sms);
        // 同一字符串当邮箱用：渠道与哈希都对不上
        assertThatThrownBy(() -> otp.verify(60L, PHONE, "LOGIN", "123456"))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.code()).isEqualTo("AUTH_OTP_INVALID"));
        assertThatThrownBy(() -> otp.verifySms(60L, "+8613900139000", "LOGIN", "123456"))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.code()).isEqualTo("AUTH_OTP_INVALID"));
    }

    private OtpChallengeRow row(long id, String code) {
        OtpChallengeRow r = new OtpChallengeRow();
        r.id = id;
        r.channel = "SMS";
        r.purpose = "REGISTER";
        r.targetHash = OtpService.phoneHash(PHONE);
        r.codeHash = Hashes.hmacSha256Hex(keys.hmacKey(), "otp:" + id + ":" + code);
        r.attempts = 0;
        r.maxAttempts = 5;
        r.deviceId = "dev";
        r.createdAt = LocalDateTime.ofInstant(NOW, ZoneOffset.UTC);
        r.expiresAt = r.createdAt.plusMinutes(5);
        when(challenges.selectById(id)).thenReturn(r);
        return r;
    }

    private void updates(int reserved, int consumed) {
        when(jdbc.sql(contains("attempts < max_attempts"))
                        .param(anyString(), any())
                        .update())
                .thenReturn(reserved);
        when(jdbc.sql(contains("attempts = attempts - 1"))
                        .param(anyString(), any())
                        .param(anyString(), any())
                        .update())
                .thenReturn(consumed);
    }

    /** 重发后先前的验证码才送到：仍可用，并作废其余（cn-#118）。 */
    @Test
    void anEarlierCodeIsAcceptedAfterResendingAndTheRestAreVoided() {
        OtpChallengeRow earlier = row(60L, "123456");
        row(61L, "654321");
        when(challenges.selectList(any())).thenReturn(List.of(earlier));
        updates(1, 1);
        assertThatCode(() -> otp.verifySms(61L, PHONE, "REGISTER", "123456")).doesNotThrowAnyException();
        verify(jdbc).sql(contains("target_hash = :target"));
    }

    /** 每条验证码各自限 5 次：更早那条次数用尽后，即使输对也不认。 */
    @Test
    void anEarlierCodeWithNoAttemptsLeftIsRejected() {
        OtpChallengeRow earlier = row(60L, "123456");
        row(61L, "654321");
        when(challenges.selectList(any())).thenReturn(List.of(earlier));
        updates(1, 1);
        // 第一次占用（提交的挑战）成功，第二次（更早那条）已用尽
        when(jdbc.sql(contains("attempts < max_attempts"))
                        .param(anyString(), any())
                        .update())
                .thenReturn(1, 0);
        assertThatThrownBy(() -> otp.verifySms(61L, PHONE, "REGISTER", "123456"))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.code()).isEqualTo("AUTH_OTP_INVALID"));
    }

    /** 到了条数上限不发短信、不留挑战（cn-#97）。 */
    @Test
    void overTheSmsQuotaNothingIsSent() {
        doThrow(new BizException(UserError.AUTH_SMS_LIMIT)).when(quota).acquire(OtpService.phoneHash(PHONE));
        assertThatThrownBy(() -> otp.sendSms(PHONE, "LOGIN", "1.1.1.1", "dev", 0L, null))
                .isInstanceOf(BizException.class);
        verifyNoInteractions(notifications);
        verify(challenges, never()).insert(any(OtpChallengeRow.class));
    }
}
