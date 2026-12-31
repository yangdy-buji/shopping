package com.yuanyuan.user.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.common.crypto.SecurityKeys;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.notification.api.NotificationSendApi;
import com.yuanyuan.user.api.RiskApi;
import com.yuanyuan.user.api.UserError;
import com.yuanyuan.user.domain.PhoneNumbers;
import com.yuanyuan.user.infrastructure.OtpChallengeMapper;
import com.yuanyuan.user.infrastructure.OtpChallengeRow;
import com.yuanyuan.user.infrastructure.RedisRateLimiter;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * 邮箱 / 短信验证码（短信为中国站 cn-#12、cn-#27：挑战 channel = SMS，目标哈希 {@link #phoneHash}，与邮箱哈希分开）：同一目标 60 秒冷却；频率与黑名单经风控 SEND_OTP（默认同一 IP 每小时 20 次，阈值在 risk_config 可调）；验证码 10 分钟有效、最多试 5 次；
 * 短信重发后，同一设备之前未过期的验证码仍可用，用掉一个其余一并作废（cn-#118）；明文验证码只出现在邮件里，库中存 HMAC(挑战 id + 验证码)。
 */
@Component
class OtpService {

    private static final Logger log = LoggerFactory.getLogger(OtpService.class);

    static final Duration COOLDOWN = Duration.ofSeconds(60);
    static final Duration TTL = Duration.ofMinutes(10);
    static final int MAX_ATTEMPTS = 5;

    private final OtpChallengeMapper challenges;
    private final JdbcClient jdbc;
    private final RedisRateLimiter limiter;
    private final NotificationSendApi notifications;
    private final SecurityKeys keys;
    private final RiskGate risk;
    private final SmsQuota smsQuota;
    private final Clock clock;

    OtpService(
            OtpChallengeMapper challenges,
            JdbcClient jdbc,
            RedisRateLimiter limiter,
            NotificationSendApi notifications,
            SecurityKeys keys,
            RiskGate risk,
            SmsQuota smsQuota,
            Clock clock) {
        this.challenges = challenges;
        this.jdbc = jdbc;
        this.limiter = limiter;
        this.notifications = notifications;
        this.keys = keys;
        this.risk = risk;
        this.smsQuota = smsQuota;
        this.clock = clock;
    }

    /** 发送验证码并返回挑战 id；recipientId 为已知账号 id（未注册时 0）。 */
    long send(String email, String purpose, String ip, String deviceId, long recipientId) {
        return send(email, purpose, ip, deviceId, recipientId, null);
    }

    /** @param challengeToken 风控 CHALLENGE 时的人机验证令牌（变更 iteration-4 #300） */
    long send(String email, String purpose, String ip, String deviceId, long recipientId, String challengeToken) {
        return send(Target.email(email), purpose, ip, deviceId, recipientId, challengeToken, false);
    }

    /**
     * 邮箱验证码，应答与账号是否存在无关（iteration-5 #1079）：限次与挑战照做，{@code deliver} 为 false 时不发邮件；
     * 要发的在后台发，应答时间也不泄露。发不出去只记日志并解除冷却。
     */
    long sendQuietly(String email, String purpose, String ip, String challengeToken, boolean deliver) {
        Target to = Target.email(email);
        Prepared p = prepare(to, purpose, ip, null, 0, challengeToken, false);
        if (deliver) {
            Thread.ofVirtual().name("otp-mail-" + p.id()).start(() -> {
                try {
                    if (!deliver(to, 0, p)) {
                        log.warn("login code not delivered: challenge={}", p.id());
                    }
                } catch (RuntimeException e) {
                    limiter.reset("otp:cd:" + to.hash());
                    log.warn("login code not delivered: challenge={}", p.id(), e);
                }
            });
        }
        return p.id();
    }

    /** 短信验证码（cn-#27）；phone 为已规范化的 E.164。 */
    long sendSms(String phone, String purpose, String ip, String deviceId, long recipientId, String challengeToken) {
        return sendSms(phone, purpose, ip, deviceId, recipientId, challengeToken, false);
    }

    /** @param humanVerified 本次请求已通过人机验证（{@link RiskGate#requireHuman}，cn-#98） */
    long sendSms(
            String phone,
            String purpose,
            String ip,
            String deviceId,
            long recipientId,
            String challengeToken,
            boolean humanVerified) {
        if (PhoneNumbers.isTestNumber(phone)) {
            // 测试账号号段没有机主（cn-#157）：不发短信、不花钱；以后号段放号了，新机主也不能靠验证码进测试账号
            throw new BizException(
                    UserError.AUTH_OTP_SEND_FAILED,
                    MessageText.variant(UserError.AUTH_OTP_SEND_FAILED, "test-account"));
        }
        return send(Target.sms(phone), purpose, ip, deviceId, recipientId, challengeToken, humanVerified);
    }

    /** 手机号目标哈希：与邮箱哈希分开命名空间（同一字符串不会撞到邮箱挑战与冷却）。 */
    static String phoneHash(String phone) {
        return Hashes.sha256Hex("phone:" + phone);
    }

    /** 验证码发往的目标：渠道、地址明文（只用于发送）与目标哈希。 */
    record Target(String channel, String address, String hash) {

        static Target email(String email) {
            return new Target("EMAIL", email, Hashes.emailHash(email));
        }

        static Target sms(String phone) {
            return new Target("SMS", phone, phoneHash(phone));
        }

        boolean isSms() {
            return "SMS".equals(channel);
        }

        @Override
        public String toString() {
            return "Target[" + channel + "]";
        }
    }

    private long send(
            Target to,
            String purpose,
            String ip,
            String deviceId,
            long recipientId,
            String challengeToken,
            boolean humanVerified) {
        Prepared p = prepare(to, purpose, ip, deviceId, recipientId, challengeToken, humanVerified);
        // 明确发不出去就如实告诉买家，不返回“已发送”（非功能与安全基线 §4：提示改用 Google / Apple 登录；变更 iteration-5 #302）。
        // 验证码 10 分钟过期，不重投，买家重新获取。结果与账号是否存在无关，不泄露注册状态
        if (!deliver(to, recipientId, p)) {
            throw AuthService.PURPOSE_LOGIN.equals(purpose) && !to.isSms()
                    ? new BizException(
                            UserError.AUTH_OTP_SEND_FAILED,
                            MessageText.variant(UserError.AUTH_OTP_SEND_FAILED, "login"))
                    : new BizException(UserError.AUTH_OTP_SEND_FAILED);
        }
        return p.id();
    }

    private record Prepared(long id, String code) {
        @Override
        public String toString() {
            return "Prepared[" + id + "]";
        }
    }

    /** 限次并建挑战，不发送。 */
    private Prepared prepare(
            Target to,
            String purpose,
            String ip,
            String deviceId,
            long recipientId,
            String challengeToken,
            boolean humanVerified) {
        String target = to.hash();
        // 迭代 2：IP / 设备 / 邮箱频率与黑名单经风控判定（SEND_OTP），替代迭代 1 的 IP 限流（默认阈值相同）；
        // 短信不传邮箱，按手机号哈希计游客维度（RiskService.velocityHash，cn-#27）
        Map<String, String> attrs =
                to.isSms() ? Map.of("purpose", purpose, "phoneHash", target) : Map.of("purpose", purpose);
        risk.require(
                new RiskApi.RiskAssessRequest(
                        "otp-" + Hashes.randomToken(16),
                        RiskApi.RiskScene.SEND_OTP,
                        recipientId > 0 ? "BUYER" : "VISITOR",
                        recipientId > 0 ? String.valueOf(recipientId) : target,
                        to.isSms() ? null : to.address(),
                        null,
                        ip,
                        deviceId,
                        null,
                        attrs),
                challengeToken,
                humanVerified);
        if (!limiter.tryAcquireCooldown("otp:cd:" + target, COOLDOWN)) {
            throw new BizException(
                    UserError.AUTH_OTP_COOLDOWN,
                    UserError.AUTH_OTP_COOLDOWN.defaultMessage(),
                    Map.of("cooldownSeconds", COOLDOWN.toSeconds()));
        }
        if (to.isSms()) {
            // 短信要钱：冷却之外再按手机号与全站限条数（cn-#97）
            smsQuota.acquire(target);
        }
        String code = Hashes.randomDigits(6);
        LocalDateTime now = now();
        OtpChallengeRow row = new OtpChallengeRow();
        row.channel = to.channel();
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

        return new Prepared(row.id, code);
    }

    /** @return false 表示明确发不出去；这次不占冷却：否则按提示重试只会拿到“请稍候” */
    private boolean deliver(Target to, long recipientId, Prepared p) {
        NotificationSendApi.SendResult sent = notifications.sendNow(new NotificationSendApi.SendNowCommand(
                "otp-" + p.id(),
                "AUTH_OTP",
                to.channel(),
                "BUYER",
                recipientId,
                to.address(),
                Map.of("code", p.code())));
        if (sent != null && "FAILED".equals(sent.status())) {
            limiter.reset("otp:cd:" + to.hash());
            return false;
        }
        return true;
    }

    /** 校验并消费挑战；失败计次，用尽或过期后须重新发送。 */
    void verify(long challengeId, String email, String purpose, String code) {
        verify(challengeId, Target.email(email), purpose, code);
    }

    /** 校验并消费短信挑战（cn-#27）；phone 为已规范化的 E.164。 */
    void verifySms(long challengeId, String phone, String purpose, String code) {
        verify(challengeId, Target.sms(phone), purpose, code);
    }

    private void verify(long challengeId, Target to, String purpose, String code) {
        OtpChallengeRow row = challenges.selectById(challengeId);
        if (row == null
                || !row.purpose.equals(purpose)
                || !to.channel().equals(row.channel == null ? "EMAIL" : row.channel)
                || !Hashes.constantTimeEquals(row.targetHash, to.hash())) {
            throw new BizException(UserError.AUTH_OTP_INVALID);
        }
        if (row.consumedAt != null || row.expiresAt.isBefore(now())) {
            throw new BizException(UserError.AUTH_OTP_EXPIRED);
        }
        // 先原子占用一次尝试再比对：先比对后计次时，并发请求都读到同一个 attempts，能在计次生效前并行猜很多次（绕过 5 次上限）
        if (!reserveAttempt(challengeId)) {
            throw new BizException(UserError.AUTH_OTP_TOO_MANY_ATTEMPTS);
        }
        String input = code == null ? "" : code.trim();
        boolean ok = matches(row, input);
        OtpChallengeRow earlier = ok || !to.isSms() ? null : matchEarlierSms(row, input);
        if (!ok && earlier == null) {
            if (row.attempts + 1 >= row.maxAttempts) {
                throw new BizException(UserError.AUTH_OTP_TOO_MANY_ATTEMPTS);
            }
            throw new BizException(UserError.AUTH_OTP_INVALID);
        }
        // 提交的挑战总要消费；命中的是更早一条时两条都要抢到，同一验证码并发提交只有一次成功
        if (!consume(challengeId) || (earlier != null && !consume(earlier.id))) {
            throw new BizException(UserError.AUTH_OTP_EXPIRED);
        }
        if (to.isSms()) {
            voidOthers(row);
        }
        limiter.reset("otp:cd:" + row.targetHash);
    }

    private boolean matches(OtpChallengeRow row, String input) {
        return Hashes.constantTimeEquals(row.codeHash, codeHash(row.id, input));
    }

    /**
     * 短信重发后，之前那条可能才送到（cn-#118）：同一设备、同一用途、未用未过期的更早验证码也接受。
     * 每条验证码各自先占用一次尝试再比对，因此任何一条最多仍只能被猜 5 次，不因同时有效而放宽；不同设备的挑战不互认。
     */
    private OtpChallengeRow matchEarlierSms(OtpChallengeRow row, String input) {
        if (row.deviceId == null) {
            return null;
        }
        List<OtpChallengeRow> live = challenges.selectList(new QueryWrapper<OtpChallengeRow>()
                .eq("target_hash", row.targetHash)
                .eq("channel", row.channel)
                .eq("purpose", row.purpose)
                .eq("device_id", row.deviceId)
                .lt("created_at", row.createdAt)
                .gt("expires_at", now())
                .isNull("consumed_at")
                .orderByDesc("created_at"));
        for (OtpChallengeRow r : live) {
            if (reserveAttempt(r.id) && matches(r, input)) {
                return r;
            }
        }
        return null;
    }

    /** 占用一次尝试；已用掉或次数用尽返回 false。 */
    private boolean reserveAttempt(long challengeId) {
        return jdbc.sql("""
            UPDATE otp_challenge SET attempts = attempts + 1
            WHERE id = :id AND consumed_at IS NULL AND attempts < max_attempts\
            """).param("id", challengeId).update() > 0;
    }

    /** 消费挑战：成功的这次不算失败，退回占用的计次，attempts 仍表示失败次数。 */
    private boolean consume(long challengeId) {
        return jdbc.sql("""
                    UPDATE otp_challenge SET consumed_at = :now, attempts = attempts - 1
                    WHERE id = :id AND consumed_at IS NULL\
                    """).param("now", now()).param("id", challengeId).update() > 0;
    }

    /** 用掉一个后，同一手机号同一用途其余未用的短信验证码一并作废。 */
    private void voidOthers(OtpChallengeRow row) {
        jdbc.sql("""
            UPDATE otp_challenge SET consumed_at = :now
            WHERE target_hash = :target AND channel = :channel AND purpose = :purpose AND consumed_at IS NULL\
            """)
                .param("now", now())
                .param("target", row.targetHash)
                .param("channel", row.channel)
                .param("purpose", row.purpose)
                .update();
    }

    private String codeHash(long challengeId, String code) {
        return Hashes.hmacSha256Hex(keys.hmacKey(), "otp:" + challengeId + ":" + code);
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }
}
