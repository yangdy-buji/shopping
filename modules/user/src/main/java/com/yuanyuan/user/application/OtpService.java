package com.yuanyuan.user.application;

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
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * 邮箱验证码：同一邮箱 60 秒冷却；频率与黑名单经风控 SEND_OTP（默认同一 IP 每小时 20 次，阈值在 risk_config 可调）；验证码 10 分钟有效、最多试 5 次；
 * 明文验证码只出现在邮件里，库中存 HMAC(挑战 id + 验证码)。
 */
@Component
class OtpService {

    static final Duration COOLDOWN = Duration.ofSeconds(60);
    static final Duration TTL = Duration.ofMinutes(10);
    static final int MAX_ATTEMPTS = 5;

    private final OtpChallengeMapper challenges;
    private final JdbcClient jdbc;
    private final RedisRateLimiter limiter;
    private final NotificationSendApi notifications;
    private final SecurityKeys keys;
    private final RiskGate risk;
    private final Clock clock;

    OtpService(
            OtpChallengeMapper challenges,
            JdbcClient jdbc,
            RedisRateLimiter limiter,
            NotificationSendApi notifications,
            SecurityKeys keys,
            RiskGate risk,
            Clock clock) {
        this.challenges = challenges;
        this.jdbc = jdbc;
        this.limiter = limiter;
        this.notifications = notifications;
        this.keys = keys;
        this.risk = risk;
        this.clock = clock;
    }

    /** 发送验证码并返回挑战 id；recipientId 为已知账号 id（未注册时 0）。 */
    long send(String email, String purpose, String ip, String deviceId, long recipientId) {
        String target = Hashes.emailHash(email);
        // 迭代 2：IP / 设备 / 邮箱频率与黑名单经风控判定（SEND_OTP），替代迭代 1 的 IP 限流（默认阈值相同）
        risk.require(new RiskApi.RiskAssessRequest(
                "otp-" + Hashes.randomToken(16),
                RiskApi.RiskScene.SEND_OTP,
                recipientId > 0 ? "BUYER" : "VISITOR",
                recipientId > 0 ? String.valueOf(recipientId) : target,
                email,
                null,
                ip,
                deviceId,
                null,
                Map.of("purpose", purpose)));
        if (!limiter.tryAcquireCooldown("otp:cd:" + target, COOLDOWN)) {
            throw new BizException(
                    UserError.AUTH_OTP_COOLDOWN,
                    UserError.AUTH_OTP_COOLDOWN.defaultMessage(),
                    Map.of("cooldownSeconds", COOLDOWN.toSeconds()));
        }
        String code = Hashes.randomDigits(6);
        LocalDateTime now = now();
        OtpChallengeRow row = new OtpChallengeRow();
        row.channel = "EMAIL";
        row.targetHash = target;
        row.purpose = purpose;
        row.attempts = 0;
        row.maxAttempts = MAX_ATTEMPTS;
        row.expiresAt = now.plus(TTL);
        row.ip = ip;
        row.deviceId = deviceId;
        row.createdAt = now;
        row.codeHash = "pending";
        challenges.insert(row);
        row.codeHash = codeHash(row.id, code);
        challenges.updateById(row);

        notifications.sendNow(new NotificationSendApi.SendNowCommand(
                "otp-" + row.id, "AUTH_OTP", "EMAIL", "BUYER", recipientId, email, Map.of("code", code)));
        return row.id;
    }

    /** 校验并消费挑战；失败计次，用尽或过期后须重新发送。 */
    void verify(long challengeId, String email, String purpose, String code) {
        OtpChallengeRow row = challenges.selectById(challengeId);
        if (row == null
                || !row.purpose.equals(purpose)
                || !Hashes.constantTimeEquals(row.targetHash, Hashes.emailHash(email))) {
            throw new BizException(UserError.AUTH_OTP_INVALID);
        }
        if (row.consumedAt != null || row.expiresAt.isBefore(now())) {
            throw new BizException(UserError.AUTH_OTP_EXPIRED);
        }
        if (row.attempts >= row.maxAttempts) {
            throw new BizException(UserError.AUTH_OTP_TOO_MANY_ATTEMPTS);
        }
        boolean ok = code != null && Hashes.constantTimeEquals(row.codeHash, codeHash(challengeId, code.trim()));
        if (!ok) {
            jdbc.sql("UPDATE otp_challenge SET attempts = attempts + 1 WHERE id = :id AND consumed_at IS NULL")
                    .param("id", challengeId)
                    .update();
            if (row.attempts + 1 >= row.maxAttempts) {
                throw new BizException(UserError.AUTH_OTP_TOO_MANY_ATTEMPTS);
            }
            throw new BizException(UserError.AUTH_OTP_INVALID);
        }
        int consumed = jdbc.sql("UPDATE otp_challenge SET consumed_at = :now WHERE id = :id AND consumed_at IS NULL")
                .param("now", now())
                .param("id", challengeId)
                .update();
        if (consumed == 0) {
            throw new BizException(UserError.AUTH_OTP_EXPIRED);
        }
        limiter.reset("otp:cd:" + row.targetHash);
    }

    private String codeHash(long challengeId, String code) {
        return Hashes.hmacSha256Hex(keys.hmacKey(), "otp:" + challengeId + ":" + code);
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }
}
