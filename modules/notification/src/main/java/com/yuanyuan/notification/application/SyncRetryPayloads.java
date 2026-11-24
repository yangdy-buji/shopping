package com.yuanyuan.notification.application;

import com.yuanyuan.channel.messaging.api.MessageChannel;
import com.yuanyuan.common.crypto.SecretCipher;
import com.yuanyuan.notification.api.NotificationSendApi.SendNowCommand;
import com.yuanyuan.notification.api.NotificationSendApi.SendOptions;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Lazy;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * 同步发送的重发载荷（变更 iteration-5 #453）。发送日志不存地址与正文，重投要有来源：地址与变量以 AES-GCM 加密存到 notification_retry_payload，
 * 明文列只有幂等键。占位时写入，到终态（已发、明确失败、被抑制、次数用尽、过期）即删除，正常情况只存活一次发送的时间。正文不存：按发送日志的模板版本重新渲染，内容与首发一致。
 *
 * <ul>
 *   <li>验证码（{@code AUTH_OTP}）不重投：10 分钟过期，晚到没有意义，保持 FAILED + 503，买家重新获取。弃购提醒有自己的扫表任务。
 *       B2B 登录链接（{@code B2B_LOGIN_LINK}）同样不重投：令牌 30 分钟有效，采购商重新获取（b2b-#20）。
 *   <li>隐私回执（{@code PRIVACY_*}、{@code ACCOUNT_CLOSED}）优先：先重投、尝试 {@value #PRIORITY_MAX_ATTEMPTS} 次（约 23 小时）、载荷存 26 小时，
 *       权利请求的回执有法定时限，覆盖一整天的渠道故障。其余 {@link NotificationSendService#MAX_ATTEMPTS} 次（约 3 小时），载荷存 6 小时。
 *   <li>存载荷失败（数据密钥未配置等）不影响发送：退回只试一次。
 * </ul>
 */
@Component
class SyncRetryPayloads {

    private static final Logger log = LoggerFactory.getLogger(SyncRetryPayloads.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    static final Set<String> NOT_RETRIED = Set.of("AUTH_OTP", "B2B_LOGIN_LINK", AbandonedCartService.TEMPLATE);
    static final int PRIORITY_MAX_ATTEMPTS = 28;
    static final Duration TTL = Duration.ofHours(6);
    static final Duration PRIORITY_TTL = Duration.ofHours(26);

    private final JdbcClient jdbc;
    private final SecretCipher cipher;
    private final Clock clock;

    SyncRetryPayloads(JdbcClient jdbc, @Lazy SecretCipher cipher, Clock clock) {
        this.jdbc = jdbc;
        this.cipher = cipher;
        this.clock = clock;
    }

    /** 明文列（幂等键）与密文。 */
    record Stored(
            String eventId,
            String templateCode,
            String channel,
            String recipientType,
            long recipientId,
            byte[] payloadCipher) {}

    boolean eligible(SendNowCommand cmd) {
        return MessageChannel.EMAIL.name().equals(cmd.channel()) && !NOT_RETRIED.contains(cmd.templateCode());
    }

    static boolean priority(String templateCode) {
        return templateCode.startsWith("PRIVACY_") || "ACCOUNT_CLOSED".equals(templateCode);
    }

    int maxAttempts(String templateCode) {
        return priority(templateCode) ? PRIORITY_MAX_ATTEMPTS : NotificationSendService.MAX_ATTEMPTS;
    }

    /**
     * 写载荷（幂等）。调用方在事务中时随事务提交：回滚则不存在，提交后进程退出也还能由任务发出。首次到期时间留一个租约，让正常的首发先走完。
     *
     * @return 是否已有载荷可供重投；失败只记日志
     */
    boolean save(SendNowCommand cmd) {
        return save(cmd, SendOptions.NONE);
    }

    /** 同 {@link #save(SendNowCommand)}，发送选项（身份、语言、回信地址）一起进密文，重投与首发相同（b2b-#20）。 */
    boolean save(SendNowCommand cmd, SendOptions options) {
        try {
            LocalDateTime now = now();
            byte[] cipherText =
                    cipher.encrypt(JSON.writeValueAsBytes(new Plain(cmd.address(), cmd.variables(), options)));
            boolean priority = priority(cmd.templateCode());
            jdbc.sql("""
                            INSERT IGNORE INTO notification_retry_payload
                              (event_id, template_code, channel, recipient_type, recipient_id, priority, payload_cipher,
                               next_attempt_at, expires_at, created_at)
                            VALUES (:event, :template, :channel, :type, :id, :priority, :payload, :next, :expires, :now)""")
                    .param("event", cmd.requestId())
                    .param("template", cmd.templateCode())
                    .param("channel", cmd.channel())
                    .param("type", cmd.recipientType())
                    .param("id", cmd.recipientId())
                    .param("priority", priority ? 1 : 0)
                    .param("payload", cipherText)
                    .param("next", now.plus(NotificationSendService.CLAIM_LEASE))
                    .param("expires", now.plus(priority ? PRIORITY_TTL : TTL))
                    .param("now", now)
                    .update();
            return true;
        } catch (RuntimeException e) {
            log.error(
                    "retry payload not stored, this send gets one attempt: template={} cause={}",
                    cmd.templateCode(),
                    e.getClass().getSimpleName());
            return false;
        }
    }

    /** 下次到期时间（渠道临时失败后按退避）。失败不影响：到期时间只是提前或推后一轮，发送日志的条件更新保证不重复。 */
    void delay(SendNowCommand cmd, Duration wait) {
        try {
            where(jdbc.sql("UPDATE notification_retry_payload SET next_attempt_at = :next WHERE " + IDENTITY), cmd)
                    .param("next", now().plus(wait))
                    .update();
        } catch (RuntimeException e) {
            log.warn(
                    "retry payload not delayed: template={} cause={}",
                    cmd.templateCode(),
                    e.getClass().getSimpleName());
        }
    }

    /** 删载荷。失败不影响调用方：邮件已有结果，任务下一轮读到发送日志的终态会再删。 */
    void clear(SendNowCommand cmd) {
        try {
            where(jdbc.sql("DELETE FROM notification_retry_payload WHERE " + IDENTITY), cmd)
                    .update();
        } catch (RuntimeException e) {
            log.warn(
                    "retry payload not cleared: template={} cause={}",
                    cmd.templateCode(),
                    e.getClass().getSimpleName());
        }
    }

    void clear(Stored s) {
        jdbc.sql("DELETE FROM notification_retry_payload WHERE " + IDENTITY)
                .param("event", s.eventId())
                .param("template", s.templateCode())
                .param("channel", s.channel())
                .param("type", s.recipientType())
                .param("id", s.recipientId())
                .update();
    }

    private static final String IDENTITY =
            "event_id = :event AND template_code = :template AND channel = :channel AND recipient_type = :type"
                    + " AND recipient_id = :id";

    private static JdbcClient.StatementSpec where(JdbcClient.StatementSpec spec, SendNowCommand cmd) {
        return spec.param("event", cmd.requestId())
                .param("template", cmd.templateCode())
                .param("channel", cmd.channel())
                .param("type", cmd.recipientType())
                .param("id", cmd.recipientId());
    }

    /** 到期的载荷：隐私回执在前。只取未过期的，过期的由 {@link #expired} 收尾。 */
    List<Stored> due(int limit) {
        LocalDateTime now = now();
        return jdbc.sql("""
                        SELECT event_id, template_code, channel, recipient_type, recipient_id, payload_cipher
                          FROM notification_retry_payload
                         WHERE next_attempt_at <= :now AND expires_at > :now
                         ORDER BY priority DESC, next_attempt_at
                         LIMIT :limit""")
                .param("now", now)
                .param("limit", limit)
                .query(SyncRetryPayloads::stored)
                .list();
    }

    List<Stored> expired(int limit) {
        return jdbc.sql("""
                        SELECT event_id, template_code, channel, recipient_type, recipient_id, payload_cipher
                          FROM notification_retry_payload
                         WHERE expires_at <= :now
                         LIMIT :limit""")
                .param("now", now())
                .param("limit", limit)
                .query(SyncRetryPayloads::stored)
                .list();
    }

    private static Stored stored(java.sql.ResultSet rs, int i) throws java.sql.SQLException {
        return new Stored(
                rs.getString("event_id"),
                rs.getString("template_code"),
                rs.getString("channel"),
                rs.getString("recipient_type"),
                rs.getLong("recipient_id"),
                rs.getBytes("payload_cipher"));
    }

    /** 解密还原发送命令。 */
    SendNowCommand open(Stored s) {
        Plain p = decrypt(s);
        return new SendNowCommand(
                s.eventId(), s.templateCode(), s.channel(), s.recipientType(), s.recipientId(), p.address, p.variables);
    }

    /** 载荷里的发送选项；没有（零售邮件、b2b-#20 之前写入的载荷）为空。 */
    Optional<SendOptions> options(Stored s) {
        Plain p = decrypt(s);
        SendOptions o = new SendOptions(p.bizIdentity, p.locale, p.replyTo);
        return SendOptions.NONE.equals(o) ? Optional.empty() : Optional.of(o);
    }

    private Plain decrypt(Stored s) {
        return JSON.readValue(
                new String(cipher.decrypt(s.payloadCipher()), StandardCharsets.UTF_8), new TypeReference<Plain>() {});
    }

    /** 让这一轮的处理先占一个租约：进程在发送途中退出时，下一轮不会马上重复处理。 */
    void lease(Stored s) {
        jdbc.sql("UPDATE notification_retry_payload SET next_attempt_at = :next WHERE " + IDENTITY)
                .param("next", now().plus(NotificationSendService.CLAIM_LEASE))
                .param("event", s.eventId())
                .param("template", s.templateCode())
                .param("channel", s.channel())
                .param("type", s.recipientType())
                .param("id", s.recipientId())
                .update();
    }

    /**
     * 隐私删除：删掉该收件人待重投的载荷，对应发送日志收尾（NOTIFY_RECIPIENT_ERASED）。隐私回执与注销确认除外：它们正是告诉本人请求已完成，到期自动删除。
     * 游客（recipient_id = 0）的载荷对不上人，靠 6 小时到期。
     */
    int eraseRecipient(String recipientType, long recipientId) {
        if (recipientId == 0) {
            return 0;
        }
        LocalDateTime now = now();
        jdbc.sql("""
                        UPDATE notification_send_log s
                          JOIN notification_retry_payload p
                            ON s.event_id = p.event_id AND s.template_code = p.template_code AND s.channel = p.channel
                           AND s.recipient_type = p.recipient_type AND s.recipient_id = p.recipient_id
                           SET s.status = 'FAILED', s.error_code = 'NOTIFY_RECIPIENT_ERASED', s.updated_at = :now
                         WHERE p.recipient_type = :type AND p.recipient_id = :id AND p.priority = 0
                           AND s.status = 'PENDING'""")
                .param("now", now)
                .param("type", recipientType)
                .param("id", recipientId)
                .update();
        return jdbc.sql("""
                        DELETE FROM notification_retry_payload
                         WHERE recipient_type = :type AND recipient_id = :id AND priority = 0""")
                .param("type", recipientType)
                .param("id", recipientId)
                .update();
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }

    /** 加密内容。字段名不进日志。 */
    static final class Plain {
        public String address;
        public Map<String, String> variables;
        public String bizIdentity;
        public String locale;
        public String replyTo;

        Plain() {}

        Plain(String address, Map<String, String> variables) {
            this.address = address;
            this.variables = variables;
        }

        Plain(String address, Map<String, String> variables, SendOptions options) {
            this(address, variables);
            this.bizIdentity = options.bizIdentity();
            this.locale = options.locale();
            this.replyTo = options.replyTo();
        }
    }
}
