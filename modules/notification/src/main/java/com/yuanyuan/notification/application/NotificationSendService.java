package com.yuanyuan.notification.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.channel.messaging.api.MessageChannel;
import com.yuanyuan.channel.messaging.api.SendReceipt;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.notification.api.NotificationError;
import com.yuanyuan.notification.api.NotificationSendApi;
import com.yuanyuan.notification.domain.TemplateRenderer;
import com.yuanyuan.notification.infrastructure.NotificationTemplateMapper;
import com.yuanyuan.notification.infrastructure.NotificationTemplateRow;
import com.yuanyuan.notification.infrastructure.SendLogMapper;
import com.yuanyuan.notification.infrastructure.SendLogRow;
import com.yuanyuan.notification.infrastructure.SuppressionMapper;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 发送：查模板（最新 ACTIVE 版本）→ 抑制名单 → 发送日志占位（幂等）→ 合规关口（{@link SendPolicy}）→ 调渠道发送 → 回写状态。
 * 日志只记地址哈希与消息号，不记收件地址与正文（验证码等）。
 *
 * <p>事务边界（review 跟进 C，变更 iteration-4 #190）：调渠道一律不在数据库事务内。
 * <ul>
 *   <li>占位与回写各自一个短的新事务（REQUIRES_NEW）。已提交的发送日志就是“发过 / 正在发”的凭据，
 *       调用方事务回滚、事件重投都不会因为日志随之回滚而重复发信；</li>
 *   <li>调用方处在事务中（如隐私请求受理回执）：登记到该事务提交后再发，回滚则不发（这时返回 PENDING）；</li>
 *   <li>事件驱动的邮件监听器不开事务（NOT_SUPPORTED），直接发送。渠道非业务异常（超时等）照常抛出，占位保持 PENDING；
 *       事件发布登记重投时，超过 {@link #CLAIM_LEASE} 的 PENDING 以条件更新重新占用再发，最多 {@link #MAX_ATTEMPTS} 次，之后置 FAILED。</li>
 * </ul>
 * 仍可能重复的窗口：渠道已受理、回写 SENT 之前进程退出（邮件渠道没有幂等键，一期接受）。
 *
 * <p>渠道分派（消息渠道 SPI，变更 iteration-4 #222）：按发送日志的渠道选 {@link ChannelDeliverer}。EMAIL / SMS 经 channel-messaging
 * 路由到配置的供应商；没有投递器（INBOX 尚未实现）或没有供应商（一期短信）时抛业务异常，发送日志记 FAILED 与错误码，不静默丢弃。
 * 渠道名不是已知渠道（EMAIL / SMS / INBOX）时直接拒绝（NOTIFY_CHANNEL_NOT_SUPPORTED），不写发送日志。
 */
@Service
class NotificationSendService implements NotificationSendApi {

    private static final Logger log = LoggerFactory.getLogger(NotificationSendService.class);

    /** 占位租约：短于事件发布登记的重投间隔（shop.events.resubmit-older-than，默认 5 分钟），长于一次渠道调用的超时。 */
    static final Duration CLAIM_LEASE = Duration.ofMinutes(2);
    /** 同一封邮件最多发送尝试次数（含首次）。 */
    static final int MAX_ATTEMPTS = 5;

    static final String PENDING = "PENDING";
    static final String SENT = "SENT";
    static final String FAILED = "FAILED";
    static final String SUPPRESSED = "SUPPRESSED";
    static final String RETRY_EXHAUSTED = "NOTIFY_RETRY_EXHAUSTED";

    private final NotificationTemplateMapper templates;
    private final SendLogMapper sendLogs;
    private final SuppressionMapper suppression;
    private final SendPolicy policy;
    private final Map<MessageChannel, ChannelDeliverer> deliverers = new EnumMap<>(MessageChannel.class);
    private final Clock clock;
    private final TransactionTemplate txNew;

    NotificationSendService(
            NotificationTemplateMapper templates,
            SendLogMapper sendLogs,
            SuppressionMapper suppression,
            SendPolicy policy,
            List<ChannelDeliverer> deliverers,
            Clock clock,
            PlatformTransactionManager tm) {
        this.templates = templates;
        this.sendLogs = sendLogs;
        this.suppression = suppression;
        this.policy = policy;
        for (ChannelDeliverer d : deliverers) {
            for (MessageChannel c : d.channels()) {
                if (this.deliverers.putIfAbsent(c, d) != null) {
                    throw new IllegalStateException("duplicate notification deliverer for channel " + c);
                }
            }
        }
        this.clock = clock;
        this.txNew = new TransactionTemplate(tm);
        this.txNew.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Override
    public SendResult sendNow(SendNowCommand cmd) {
        channelOf(cmd.channel());
        if (TransactionSynchronizationManager.isActualTransactionActive()
                && TransactionSynchronizationManager.isSynchronizationActive()) {
            SendLogRow existing = findExisting(cmd);
            if (existing != null && !PENDING.equals(existing.status)) {
                return new SendResult(existing.messageNo, existing.status);
            }
            deferUntilCommitted(cmd);
            return new SendResult(existing == null ? null : existing.messageNo, PENDING);
        }
        return deliver(cmd);
    }

    /**
     * 登记到调用方事务提交后发送。afterCommit 阶段之内再登记的同步回调收不到 afterCommit（Spring 只遍历快照），
     * 但仍会收到 afterCompletion，所以两处都接、只执行一次。回调里发送失败只记日志（调用方事务已提交，不能再回滚）。
     */
    private void deferUntilCommitted(SendNowCommand cmd) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            private boolean done;

            @Override
            public void afterCommit() {
                run();
            }

            @Override
            public void afterCompletion(int status) {
                if (status == STATUS_COMMITTED) {
                    run();
                }
            }

            private void run() {
                if (done) {
                    return;
                }
                done = true;
                try {
                    deliver(cmd);
                } catch (RuntimeException e) {
                    log.warn(
                            "deferred notification send failed: template={}, cause={}",
                            cmd.templateCode(),
                            e.getClass().getSimpleName());
                }
            }
        });
    }

    /** 不在调用方事务内执行：占位 → 渠道 → 回写，占位与回写各一个短事务。 */
    SendResult deliver(SendNowCommand cmd) {
        SendLogRow row = findExisting(cmd);
        if (row != null) {
            if (!PENDING.equals(row.status) || !reclaim(row)) {
                // 已有结果；或另一方正在发送（租约未过）；或次数已用尽
                return new SendResult(row.messageNo, row.status);
            }
        } else {
            row = newRow(cmd);
            if (!insertClaim(row)) {
                // 并发的同一请求：另一方已占位（读不到时按处理中返回，不重复发送）
                SendLogRow first = findExisting(cmd);
                return first == null
                        ? new SendResult(row.messageNo, PENDING)
                        : new SendResult(first.messageNo, first.status);
            }
            if (SUPPRESSED.equals(row.status)) {
                return new SendResult(row.messageNo, row.status);
            }
        }
        NotificationTemplateRow tpl = template(cmd.templateCode(), cmd.channel(), row.templateVersion);
        MessageChannel channel = channelOf(cmd.channel());
        // 合规关口（变更 iteration-5 #153）：占位之后判定，重投时也重新判定——买家在两次尝试之间退订，不再发
        SendPolicy.Verdict verdict = policy.evaluate(cmd, channel, tpl.category, row.addressHash);
        if (verdict.blocked()) {
            finish(row, verdict.blockedStatus(), "", "", verdict.blockedCode());
            return new SendResult(row.messageNo, row.status);
        }
        String subject = TemplateRenderer.render(tpl.subject, cmd.variables());
        String body = TemplateRenderer.render(tpl.body, cmd.variables());
        if (verdict.footer() != null) {
            body = body + "\n\n" + verdict.footer();
        }
        try {
            ChannelDeliverer deliverer = deliverers.get(channel);
            if (deliverer == null) {
                throw new BizException(NotificationError.NOTIFY_CHANNEL_NOT_SUPPORTED);
            }
            SendReceipt r = deliverer.deliver(new ChannelDeliverer.Delivery(
                    channel,
                    row.messageNo,
                    cmd.recipientType(),
                    cmd.recipientId(),
                    cmd.address(),
                    subject,
                    body,
                    tpl.category,
                    cmd.variables() == null ? null : cmd.variables().get("link"),
                    verdict.headers()));
            finish(row, SENT, r.provider(), r.providerMessageId(), "");
        } catch (BizException e) {
            // 渠道明确拒绝（地址无效、未配置等）：终态 FAILED，不再重试
            log.warn(
                    "notification send failed: messageNo={}, template={}, channel={}, code={}",
                    row.messageNo,
                    row.templateCode,
                    channel,
                    e.code());
            finish(row, FAILED, "", "", e.code());
        }
        // 其他异常（超时、连接失败）向上抛出：占位保持 PENDING，等租约过期后由重投重新占用
        return new SendResult(row.messageNo, row.status);
    }

    private SendLogRow newRow(SendNowCommand cmd) {
        NotificationTemplateRow tpl = template(cmd.templateCode(), cmd.channel(), null);
        MessageChannel ch = channelOf(cmd.channel());
        // 站内信没有地址：按收件人身份（类型:id）取哈希（变更 iteration-4 #311）
        String addressHash = addressHash(
                ch,
                ch == MessageChannel.INBOX
                                && (cmd.address() == null || cmd.address().isBlank())
                        ? cmd.recipientType() + ":" + cmd.recipientId()
                        : cmd.address());
        LocalDateTime now = now();
        SendLogRow row = new SendLogRow();
        row.messageNo = newMessageNo();
        row.eventId = cmd.requestId();
        row.templateCode = cmd.templateCode();
        row.templateVersion = tpl.version;
        row.channel = cmd.channel();
        row.recipientType = cmd.recipientType();
        row.recipientId = cmd.recipientId();
        row.addressHash = addressHash;
        row.status = suppression.countAllScope(cmd.channel(), addressHash) > 0 ? SUPPRESSED : PENDING;
        row.provider = "";
        row.providerMsgId = "";
        row.errorCode = "";
        row.retryCount = 0;
        row.createdAt = now;
        row.updatedAt = now;
        return row;
    }

    /** 占位（新事务立即提交）；唯一键冲突返回 false。 */
    private boolean insertClaim(SendLogRow row) {
        try {
            txNew.executeWithoutResult(st -> sendLogs.insert(row));
            return true;
        } catch (DuplicateKeyException e) {
            return false;
        }
    }

    /**
     * 重新占用租约已过期的 PENDING（上次发送中途异常或进程退出）：以读到的 retry_count 与 updated_at 为条件更新，
     * 并发的重投只有一方成功。次数用尽置 FAILED。
     */
    private boolean reclaim(SendLogRow row) {
        LocalDateTime now = now();
        if (row.updatedAt != null && row.updatedAt.isAfter(now.minus(CLAIM_LEASE))) {
            return false;
        }
        int attempts = row.retryCount == null ? 0 : row.retryCount;
        if (attempts + 1 >= MAX_ATTEMPTS) {
            log.warn("notification send gave up after {} attempts: messageNo={}", attempts + 1, row.messageNo);
            finish(row, FAILED, "", "", RETRY_EXHAUSTED);
            return false;
        }
        Integer n = txNew.execute(st -> sendLogs.update(
                null,
                new UpdateWrapper<SendLogRow>()
                        .set("retry_count", attempts + 1)
                        .set("updated_at", now)
                        .eq("id", row.id)
                        .eq("status", PENDING)
                        .eq("retry_count", attempts)
                        .eq("updated_at", row.updatedAt)));
        if (n == null || n == 0) {
            return false;
        }
        row.retryCount = attempts + 1;
        row.updatedAt = now;
        return true;
    }

    /** 回写结果（只从 PENDING 迁出）。 */
    private void finish(SendLogRow row, String status, String provider, String providerMsgId, String errorCode) {
        LocalDateTime now = now();
        txNew.executeWithoutResult(st -> sendLogs.update(
                null,
                new UpdateWrapper<SendLogRow>()
                        .set("status", status)
                        .set("provider", provider)
                        .set("provider_msg_id", providerMsgId)
                        .set("error_code", errorCode)
                        .set("updated_at", now)
                        .eq("id", row.id)
                        .eq("status", PENDING)));
        row.status = status;
        row.provider = provider;
        row.providerMsgId = providerMsgId;
        row.errorCode = errorCode;
        row.updatedAt = now;
    }

    /** 模板：version 为空取最新 ACTIVE 版本，否则取占位时记录的版本（重发与首发内容一致）。 */
    private NotificationTemplateRow template(String code, String channel, Integer version) {
        QueryWrapper<NotificationTemplateRow> q = new QueryWrapper<NotificationTemplateRow>()
                .eq("template_code", code)
                .eq("channel", channel);
        if (version == null) {
            q.eq("status", "ACTIVE");
        } else {
            q.eq("version", version);
        }
        return templates.selectList(q.orderByDesc("version").last("LIMIT 1")).stream()
                .findFirst()
                .orElseThrow(() -> new BizException(NotificationError.NOTIFY_TEMPLATE_NOT_FOUND));
    }

    /** 渠道名 → 枚举；不是已知渠道直接拒绝（调用方参数错误）。 */
    static MessageChannel channelOf(String channel) {
        if (channel != null) {
            for (MessageChannel c : MessageChannel.values()) {
                if (c.name().equals(channel)) {
                    return c;
                }
            }
        }
        throw new BizException(NotificationError.NOTIFY_CHANNEL_NOT_SUPPORTED);
    }

    /**
     * 地址哈希（发送日志与抑制名单共用）：邮箱小写去空白（与用户模块的邮箱哈希一致）；手机号去空白（调用方给 E.164）；
     * 站内信没有地址，按收件人身份由调用方传入的标识取哈希。
     */
    static String addressHash(MessageChannel channel, String address) {
        String a = address == null ? "" : address;
        return channel == MessageChannel.EMAIL ? Hashes.emailHash(a) : Hashes.sha256Hex(a.trim());
    }

    /** 消息号：M + 15 位十六进制随机数（长度固定）。 */
    static String newMessageNo() {
        return "M" + Hashes.sha256Hex(Hashes.randomToken()).substring(0, 15).toUpperCase(Locale.ROOT);
    }

    private SendLogRow findExisting(SendNowCommand cmd) {
        return sendLogs.selectOne(new QueryWrapper<SendLogRow>()
                .eq("event_id", cmd.requestId())
                .eq("template_code", cmd.templateCode())
                .eq("channel", cmd.channel())
                .eq("recipient_type", cmd.recipientType())
                .eq("recipient_id", cmd.recipientId()));
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }
}
