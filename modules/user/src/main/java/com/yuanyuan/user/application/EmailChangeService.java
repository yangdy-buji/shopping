package com.yuanyuan.user.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.common.crypto.SecretCipher;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.notification.api.NotificationSendApi;
import com.yuanyuan.user.api.EmailChangeApi;
import com.yuanyuan.user.api.UserError;
import com.yuanyuan.user.domain.BuyerStatus;
import com.yuanyuan.user.domain.EmailAddresses;
import com.yuanyuan.user.infrastructure.UserMapper;
import com.yuanyuan.user.infrastructure.UserRow;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Lazy;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 更换登录邮箱（一期收尾 A2，设计变更 iteration-4 #314、#315）：两步验证码 → 条件更新账号邮箱 → 其他设备登出 → 原邮箱通知（7 天撤销）、
 * 新邮箱确认。验证码校验不在外层事务内（失败计次必须落库，与登录一致）。
 */
@Service
class EmailChangeService implements EmailChangeApi {

    static final String PURPOSE_OLD = "EMAIL_CHANGE_OLD";
    static final String PURPOSE_NEW = "EMAIL_CHANGE_NEW";
    static final Duration FLOW_TTL = Duration.ofMinutes(30);
    static final Duration REVERT_WINDOW = Duration.ofDays(7);

    private static final Logger log = LoggerFactory.getLogger(EmailChangeService.class);
    private static final DateTimeFormatter WHEN =
            DateTimeFormatter.ofPattern("MMM d, yyyy h:mm a z", Locale.US).withZone(SiteContext.businessZone());

    private final JdbcClient jdbc;
    private final UserMapper users;
    private final OtpService otp;
    private final LoginSessions sessions;
    private final NotificationSendApi notifications;
    private final SecretCipher cipher;
    private final IdGenerator ids;
    private final Clock clock;
    private final String buyerBaseUrl;
    private final org.springframework.transaction.support.TransactionTemplate tx;

    EmailChangeService(
            JdbcClient jdbc,
            UserMapper users,
            OtpService otp,
            LoginSessions sessions,
            NotificationSendApi notifications,
            @Lazy SecretCipher cipher,
            IdGenerator ids,
            Clock clock,
            @Value("${shop.buyer.base-url:http://localhost:8000}") String buyerBaseUrl,
            org.springframework.transaction.PlatformTransactionManager tm) {
        this.tx = new org.springframework.transaction.support.TransactionTemplate(tm);
        this.jdbc = jdbc;
        this.users = users;
        this.otp = otp;
        this.sessions = sessions;
        this.notifications = notifications;
        this.cipher = cipher;
        this.ids = ids;
        this.clock = clock;
        this.buyerBaseUrl = buyerBaseUrl;
    }

    record ChangeRow(
            long id,
            String changeNo,
            long userId,
            String status,
            byte[] oldEmailCipher,
            byte[] newEmailCipher,
            Long oldChallengeId,
            Long newChallengeId,
            LocalDateTime expiresAt,
            LocalDateTime revertExpiresAt,
            int version) {}

    @Override
    public StartResult start(long userId, String ip, String deviceId) {
        UserRow u = activeUser(userId);
        long challengeId = otp.send(u.email, PURPOSE_OLD, ip, deviceId, u.id);
        long id = ids.nextId();
        String changeNo = "EC" + id;
        LocalDateTime now = now();
        jdbc.sql("""
                        INSERT INTO email_change_request (id, change_no, user_id, status, old_email_cipher, old_challenge_id,
                          expires_at, version, created_at, updated_at)
                        VALUES (:id, :no, :uid, 'PENDING_OLD', :old, :cid, :exp, 0, :now, :now)""")
                .param("id", id)
                .param("no", changeNo)
                .param("uid", userId)
                .param("old", encrypt(u.email))
                .param("cid", challengeId)
                .param("exp", now.plus(FLOW_TTL))
                .param("now", now)
                .update();
        return new StartResult(changeNo, String.valueOf(challengeId), EmailAddresses.mask(u.email), (int)
                OtpService.COOLDOWN.toSeconds());
    }

    @Override
    public StepResult confirmCurrent(
            long userId, String changeNo, long challengeId, String code, String newEmail, String ip) {
        ChangeRow c = pending(userId, changeNo, "PENDING_OLD");
        if (c.oldChallengeId() == null || c.oldChallengeId() != challengeId) {
            throw new BizException(UserError.AUTH_OTP_INVALID);
        }
        String oldEmail = decrypt(c.oldEmailCipher());
        if (!EmailAddresses.isValid(newEmail)) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "user.email"),
                    Map.of("field", "newEmail"));
        }
        String next = EmailAddresses.normalize(newEmail);
        if (next.equals(oldEmail)) {
            throw new BizException(
                    UserError.USER_EMAIL_CHANGE_INVALID,
                    MessageText.variant(UserError.USER_EMAIL_CHANGE_INVALID, "sameEmail"));
        }
        // 先验原邮箱（失败计次落库），再查占用，避免被用来探测邮箱是否注册
        otp.verify(challengeId, oldEmail, PURPOSE_OLD, code);
        if (emailTaken(next)) {
            throw new BizException(UserError.USER_EMAIL_TAKEN);
        }
        long newChallenge = otp.send(next, PURPOSE_NEW, ip, null, userId);
        int n = jdbc.sql("""
                        UPDATE email_change_request SET status = 'PENDING_NEW', new_email_cipher = :cipher, new_email_hash = :h,
                               new_challenge_id = :cid, version = version + 1, updated_at = :now
                         WHERE id = :id AND status = 'PENDING_OLD' AND version = :v""")
                .param("cipher", encrypt(next))
                .param("h", Hashes.emailHash(next))
                .param("cid", newChallenge)
                .param("now", now())
                .param("id", c.id())
                .param("v", c.version())
                .update();
        if (n == 0) {
            throw notPending();
        }
        return new StepResult(c.changeNo(), String.valueOf(newChallenge), EmailAddresses.mask(next));
    }

    @Override
    public void confirmNew(long userId, String changeNo, long challengeId, String code, long keepAuthSessionId) {
        ChangeRow c = pending(userId, changeNo, "PENDING_NEW");
        if (c.newChallengeId() == null || c.newChallengeId() != challengeId || c.newEmailCipher() == null) {
            throw new BizException(UserError.AUTH_OTP_INVALID);
        }
        String oldEmail = decrypt(c.oldEmailCipher());
        String next = decrypt(c.newEmailCipher());
        otp.verify(challengeId, next, PURPOSE_NEW, code);
        String token = Hashes.randomToken();
        tx.executeWithoutResult(st -> apply(c, oldEmail, next, token));
        // 事务提交后：其他设备下线（当前会话由接口层换新 id）、新旧邮箱各一封安全提醒
        sessions.revokeOthers("BUYER", userId, keepAuthSessionId);
        Instant now = clock.instant();
        send(
                "email-changed-old-" + c.changeNo(),
                "EMAIL_CHANGED_OLD",
                userId,
                oldEmail,
                Map.of(
                        "newEmailMasked", EmailAddresses.mask(next),
                        "changedAt", WHEN.format(now),
                        "undoUrl", buyerBaseUrl + "/account/email/undo?token=" + token));
        send(
                "email-changed-new-" + c.changeNo(),
                "EMAIL_CHANGED_NEW",
                userId,
                next,
                Map.of("contactUrl", buyerBaseUrl + "/contact"));
    }

    /** 账号邮箱与流程状态同一事务（{@link #confirmNew} 经 TransactionTemplate 调用）。 */
    void apply(ChangeRow c, String oldEmail, String next, String token) {
        LocalDateTime now = now();
        int changed;
        try {
            changed = jdbc.sql("""
                            UPDATE `user` SET email = :next, email_verified = 1, version = version + 1, updated_at = :now
                             WHERE id = :id AND email = :old AND status <> :closed""")
                    .param("next", next)
                    .param("now", now)
                    .param("id", c.userId())
                    .param("old", oldEmail)
                    .param("closed", BuyerStatus.CLOSED.name())
                    .update();
        } catch (DuplicateKeyException e) {
            throw new BizException(UserError.USER_EMAIL_TAKEN);
        }
        if (changed == 0) {
            throw notPending();
        }
        int n = jdbc.sql("""
                        UPDATE email_change_request SET status = 'COMPLETED', revert_token_hash = :t, revert_expires_at = :rexp,
                               completed_at = :now, version = version + 1, updated_at = :now
                         WHERE id = :id AND status = 'PENDING_NEW' AND version = :v""")
                .param("t", Hashes.sha256Hex(token))
                .param("rexp", now.plus(REVERT_WINDOW))
                .param("now", now)
                .param("id", c.id())
                .param("v", c.version())
                .update();
        if (n == 0) {
            throw notPending();
        }
    }

    @Override
    @Transactional
    public boolean revert(String token) {
        if (token == null || token.isBlank() || token.length() > 128) {
            return false;
        }
        ChangeRow c = jdbc.sql("""
                        SELECT id, change_no, user_id, status, old_email_cipher, new_email_cipher, old_challenge_id,
                               new_challenge_id, expires_at, revert_expires_at, version
                          FROM email_change_request WHERE revert_token_hash = :t""")
                .param("t", Hashes.sha256Hex(token))
                .query(ChangeRow.class)
                .optional()
                .orElse(null);
        LocalDateTime now = now();
        if (c == null
                || !"COMPLETED".equals(c.status())
                || c.revertExpiresAt() == null
                || c.revertExpiresAt().isBefore(now)) {
            return false;
        }
        String oldEmail = decrypt(c.oldEmailCipher());
        String next = decrypt(c.newEmailCipher());
        int restored;
        try {
            restored = jdbc.sql("""
                            UPDATE `user` SET email = :old, version = version + 1, updated_at = :now
                             WHERE id = :id AND email = :next AND status <> :closed""")
                    .param("old", oldEmail)
                    .param("now", now)
                    .param("id", c.userId())
                    .param("next", next)
                    .param("closed", BuyerStatus.CLOSED.name())
                    .update();
        } catch (DuplicateKeyException e) {
            log.warn("email change revert blocked, old address taken: changeNo={}", c.changeNo());
            return false;
        }
        if (restored == 0) {
            return false;
        }
        jdbc.sql("""
                        UPDATE email_change_request SET status = 'REVERTED', reverted_at = :now, revert_token_hash = NULL,
                               version = version + 1, updated_at = :now WHERE id = :id AND status = 'COMPLETED'""").param("now", now).param("id", c.id()).update();
        sessions.revokeAll("BUYER", c.userId());
        send(
                "email-reverted-" + c.changeNo(),
                "EMAIL_CHANGE_REVERTED",
                c.userId(),
                oldEmail,
                Map.of("contactUrl", buyerBaseUrl + "/contact"));
        return true;
    }

    // ---------------------------------------------------------------- 内部

    private UserRow activeUser(long userId) {
        UserRow u = users.selectById(userId);
        if (u == null || u.email == null || !BuyerStatus.NORMAL.is(u.status)) {
            throw new BizException(UserError.AUTH_ACCOUNT_UNAVAILABLE);
        }
        return u;
    }

    private ChangeRow pending(long userId, String changeNo, String status) {
        ChangeRow c = changeNo == null
                ? null
                : jdbc.sql("""
                                SELECT id, change_no, user_id, status, old_email_cipher, new_email_cipher, old_challenge_id,
                                       new_challenge_id, expires_at, revert_expires_at, version
                                  FROM email_change_request WHERE change_no = :no""")
                        .param("no", changeNo)
                        .query(ChangeRow.class)
                        .optional()
                        .orElse(null);
        if (c == null || c.userId() != userId) {
            throw new BizException(UserError.USER_EMAIL_CHANGE_INVALID);
        }
        if (!status.equals(c.status()) || c.expiresAt().isBefore(now())) {
            throw notPending();
        }
        return c;
    }

    private boolean emailTaken(String email) {
        Integer n = jdbc.sql("SELECT COUNT(*) FROM `user` WHERE email = :e")
                .param("e", email)
                .query(Integer.class)
                .single();
        return n > 0;
    }

    private static BizException notPending() {
        return new BizException(
                UserError.USER_EMAIL_CHANGE_INVALID,
                MessageText.variant(UserError.USER_EMAIL_CHANGE_INVALID, "notPending"));
    }

    private void send(String requestId, String template, long userId, String to, Map<String, String> v) {
        try {
            notifications.sendNow(
                    new NotificationSendApi.SendNowCommand(requestId, template, "EMAIL", "BUYER", userId, to, v));
        } catch (RuntimeException e) {
            log.warn(
                    "email change notice not sent: template={} cause={}",
                    template,
                    e.getClass().getSimpleName());
        }
    }

    private byte[] encrypt(String s) {
        return cipher.encrypt(s.getBytes(StandardCharsets.UTF_8));
    }

    private String decrypt(byte[] b) {
        return new String(cipher.decrypt(b), StandardCharsets.UTF_8);
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }
}
