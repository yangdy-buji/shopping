package com.yuanyuan.channel.open.application;

import com.yuanyuan.channel.open.api.SupportWebhookApi;
import com.yuanyuan.channel.open.domain.SupportProvider;
import com.yuanyuan.channel.open.domain.SupportProvider.ParsedTicketWebhook;
import com.yuanyuan.channel.open.infrastructure.OpenWebhookInboxMapper;
import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.common.crypto.SecretCipher;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.events.channel.open.ChannelTicketEvent;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 外部客服工具入站 webhook（仿 PaymentWebhookService；变更 iteration-3 #20）：验签（经接入包，通用桩为共享密钥 HMAC + 时间窗；平台 SPI 计划 M2）→ 原文密文写 open_webhook_inbox
 * （(provider, channel_event_id) 唯一，重复投递返回 DUPLICATE）→ 同事务发布 ChannelTicketEvent（只带邮箱哈希与买家令牌，不含明文邮箱）。
 */
@Service
class SupportWebhookService implements SupportWebhookApi {

    private static final Logger log = LoggerFactory.getLogger(SupportWebhookService.class);

    private final SupportToolService tools;
    private final OpenWebhookInboxMapper inbox;
    private final ApplicationEventPublisher publisher;
    private final SecretCipher cipher;
    private final IdGenerator ids;
    private final TransactionTemplate tx;
    private final Clock clock;

    SupportWebhookService(
            SupportToolService tools,
            OpenWebhookInboxMapper inbox,
            ApplicationEventPublisher publisher,
            @Lazy SecretCipher cipher,
            IdGenerator ids,
            TransactionTemplate tx,
            Clock clock) {
        this.tools = tools;
        this.inbox = inbox;
        this.publisher = publisher;
        this.cipher = cipher;
        this.ids = ids;
        this.tx = tx;
        this.clock = clock;
    }

    @Override
    public WebhookAck receive(String provider, Map<String, String> headers, byte[] body) {
        return receive(provider, null, headers, body);
    }

    /** 新路径带连接 id（平台 SPI 计划 M2）；旧路径 {@code connectionId = null}，用默认连接。去重键不含连接，两条路径共用一份收件箱。 */
    @Override
    public WebhookAck receive(String provider, String connectionId, Map<String, String> headers, byte[] body) {
        SupportProvider p = tools.provider(provider);
        ParsedTicketWebhook w = p.parseWebhook(connectionId, headers, body);
        String payloadEnc = Base64.getEncoder().encodeToString(cipher.encrypt(body));
        return tx.execute(s -> {
            long id = ids.nextId();
            boolean wanted = w.eventType() != null && w.ticketId() != null;
            int n = inbox.insertIgnore(
                    id,
                    p.code(),
                    w.channelEventId(),
                    w.eventType() == null ? truncate(w.rawType()) : w.eventType(),
                    payloadEnc,
                    wanted ? "PUBLISHED" : "IGNORED",
                    LocalDateTime.ofInstant(clock.instant().truncatedTo(ChronoUnit.MILLIS), ZoneOffset.UTC));
            if (n == 0) {
                log.info("support webhook duplicate: provider={} event={}", p.code(), w.channelEventId());
                return new WebhookAck(p.code(), w.channelEventId(), "DUPLICATE");
            }
            if (!wanted) {
                return new WebhookAck(p.code(), w.channelEventId(), "IGNORED");
            }
            publisher.publishEvent(new ChannelTicketEvent(
                    DomainEvent.newEventId(),
                    p.code() + ":" + w.ticketId(),
                    clock.instant(),
                    p.code(),
                    w.channelEventId(),
                    w.eventType(),
                    w.ticketId(),
                    w.messageId(),
                    w.customerEmail() == null || w.customerEmail().isBlank()
                            ? null
                            : Hashes.emailHash(w.customerEmail()),
                    w.buyerToken(),
                    w.orderNo(),
                    w.fromAgent(),
                    w.occurredAt(),
                    id,
                    BizCoded.NONE));
            return new WebhookAck(p.code(), w.channelEventId(), "PUBLISHED");
        });
    }

    private static String truncate(String s) {
        return s == null ? "UNKNOWN" : s.length() > 32 ? s.substring(0, 32) : s;
    }
}
