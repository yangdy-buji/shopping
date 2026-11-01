package com.yuanyuan.notification.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.channel.messaging.api.EmailSender;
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
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

/**
 * 同步发送：查模板（最新 ACTIVE 版本）→ 抑制名单 → 先写发送日志占位（幂等）→ 调渠道发送 → 回写状态。
 * 日志只记地址哈希与消息号，不记收件地址与正文（验证码等）。
 */
@Service
class NotificationSendService implements NotificationSendApi {

    private static final Logger log = LoggerFactory.getLogger(NotificationSendService.class);

    private final NotificationTemplateMapper templates;
    private final SendLogMapper sendLogs;
    private final SuppressionMapper suppression;
    private final EmailSender email;
    private final Clock clock;

    NotificationSendService(
            NotificationTemplateMapper templates,
            SendLogMapper sendLogs,
            SuppressionMapper suppression,
            EmailSender email,
            Clock clock) {
        this.templates = templates;
        this.sendLogs = sendLogs;
        this.suppression = suppression;
        this.email = email;
        this.clock = clock;
    }

    @Override
    public SendResult sendNow(SendNowCommand cmd) {
        if (!"EMAIL".equals(cmd.channel())) {
            throw new BizException(NotificationError.NOTIFY_CHANNEL_NOT_SUPPORTED);
        }
        SendLogRow existing = findExisting(cmd);
        if (existing != null) {
            return new SendResult(existing.messageNo, existing.status);
        }
        NotificationTemplateRow tpl = templates
                .selectList(new QueryWrapper<NotificationTemplateRow>()
                        .eq("template_code", cmd.templateCode())
                        .eq("channel", cmd.channel())
                        .eq("status", "ACTIVE")
                        .orderByDesc("version")
                        .last("LIMIT 1"))
                .stream()
                .findFirst()
                .orElseThrow(() -> new BizException(NotificationError.NOTIFY_TEMPLATE_NOT_FOUND));

        String addressHash = Hashes.emailHash(cmd.address());
        LocalDateTime now = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        SendLogRow row = new SendLogRow();
        row.messageNo = newMessageNo();
        row.eventId = cmd.requestId();
        row.templateCode = cmd.templateCode();
        row.templateVersion = tpl.version;
        row.channel = cmd.channel();
        row.recipientType = cmd.recipientType();
        row.recipientId = cmd.recipientId();
        row.addressHash = addressHash;
        row.status = "PENDING";
        row.provider = "";
        row.providerMsgId = "";
        row.errorCode = "";
        row.retryCount = 0;
        row.createdAt = now;
        row.updatedAt = now;
        if (suppression.countAllScope(cmd.channel(), addressHash) > 0) {
            row.status = "SUPPRESSED";
        }
        try {
            sendLogs.insert(row);
        } catch (DuplicateKeyException e) {
            // 并发的同一请求：另一方已占位（其事务可能尚未提交，读不到时按处理中返回，不重复发送）
            SendLogRow first = findExisting(cmd);
            return first == null
                    ? new SendResult(row.messageNo, "PENDING")
                    : new SendResult(first.messageNo, first.status);
        }
        if ("SUPPRESSED".equals(row.status)) {
            return new SendResult(row.messageNo, row.status);
        }

        String subject = TemplateRenderer.render(tpl.subject, cmd.variables());
        String body = TemplateRenderer.render(tpl.body, cmd.variables());
        try {
            EmailSender.EmailResult r = email.send(new EmailSender.EmailMessage(cmd.address(), subject, body));
            row.status = "SENT";
            row.provider = r.provider();
            row.providerMsgId = r.providerMessageId();
        } catch (BizException e) {
            row.status = "FAILED";
            row.errorCode = e.code();
            log.warn(
                    "notification send failed: messageNo={}, template={}, code={}",
                    row.messageNo,
                    row.templateCode,
                    e.code());
        }
        row.updatedAt = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        sendLogs.updateById(row);
        return new SendResult(row.messageNo, row.status);
    }

    /** 消息号：M + 15 位十六进制随机数（长度固定）。 */
    static String newMessageNo() {
        return "M" + Hashes.sha256Hex(Hashes.randomToken()).substring(0, 15).toUpperCase(java.util.Locale.ROOT);
    }

    private SendLogRow findExisting(SendNowCommand cmd) {
        return sendLogs.selectOne(new QueryWrapper<SendLogRow>()
                .eq("event_id", cmd.requestId())
                .eq("template_code", cmd.templateCode())
                .eq("channel", cmd.channel())
                .eq("recipient_type", cmd.recipientType())
                .eq("recipient_id", cmd.recipientId()));
    }
}
