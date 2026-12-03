package com.yuanyuan.channel.payment.application;

import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelEventView;
import com.yuanyuan.channel.payment.api.PaymentWebhookApi;
import com.yuanyuan.channel.payment.domain.PaymentProvider;
import com.yuanyuan.channel.payment.domain.PaymentProvider.ParsedWebhook;
import com.yuanyuan.channel.payment.infrastructure.WebhookInboxMapper;
import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.crypto.SecretCipher;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.events.channel.payment.ChannelPaymentEvent;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 入站 webhook（支付“webhook 处理”；API 与鉴权规范 §10）：验签（Stripe-Signature + 时间戳容忍 5 分钟）→ 原文密文写收件箱
 * （(provider, channel_event_id) 唯一，重复投递返回 DUPLICATE）→ 同一事务内发布 ChannelPaymentEvent（事件发布登记保证至少一次）。
 * 乱序与重放由 payment 的状态机与 channel_event 去重处理；本模块不含业务规则。
 */
@Service
class PaymentWebhookService implements PaymentWebhookApi {

    private static final Logger log = LoggerFactory.getLogger(PaymentWebhookService.class);

    private final ChannelPaymentService channels;
    private final WebhookInboxMapper inbox;
    private final ApplicationEventPublisher publisher;
    private final SecretCipher cipher;
    private final IdGenerator ids;
    private final TransactionTemplate tx;
    private final Clock clock;

    PaymentWebhookService(
            ChannelPaymentService channels,
            WebhookInboxMapper inbox,
            ApplicationEventPublisher publisher,
            @Lazy SecretCipher cipher,
            IdGenerator ids,
            TransactionTemplate tx,
            Clock clock) {
        this.channels = channels;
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

    /**
     * 按连接验签（平台 SPI 计划 M5 步骤 6）：新路径带连接 id，旧路径为 {@code null}（默认连接）。收件箱去重键 (provider, channel_event_id) 不变，
     * 同一事件不管从哪条路径进来、由哪套实现解析，都只发布一次。
     */
    @Override
    public WebhookAck receive(String provider, String connectionId, Map<String, String> headers, byte[] body) {
        PaymentProvider p = channels.provider(provider);
        ParsedWebhook w = p.parseWebhook(connectionId, headers, body);
        String payloadEnc = Base64.getEncoder().encodeToString(cipher.encrypt(body));
        return tx.execute(s -> {
            long id = ids.nextId();
            ChannelEventView e = w.event();
            int n = inbox.insertIgnore(
                    id,
                    p.code(),
                    w.channelEventId(),
                    w.rawType(),
                    e == null ? null : e.type().name(),
                    payloadEnc,
                    e == null ? "IGNORED" : "PUBLISHED",
                    LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC));
            if (n == 0) {
                log.info("payment webhook duplicate: provider={} event={}", p.code(), w.channelEventId());
                return new WebhookAck(p.code(), w.channelEventId(), "DUPLICATE", w.ackBody());
            }
            if (e == null) {
                return new WebhookAck(p.code(), w.channelEventId(), "IGNORED", w.ackBody());
            }
            publisher.publishEvent(toEvent(e, id, clock));
            return new WebhookAck(p.code(), w.channelEventId(), "PUBLISHED", w.ackBody());
        });
    }

    static ChannelPaymentEvent toEvent(ChannelEventView e, long inboxId, Clock clock) {
        String bizNo = e.channelRefundId() != null
                ? e.channelRefundId()
                : e.channelDisputeId() != null
                        ? e.channelDisputeId()
                        : e.warningId() != null ? e.warningId() : e.channelPaymentId();
        return new ChannelPaymentEvent(
                DomainEvent.newEventId(),
                bizNo == null ? e.eventId() : bizNo,
                e.occurredAt() == null ? clock.instant() : e.occurredAt(),
                e.provider(),
                e.eventId(),
                e.type().name(),
                e.rawType(),
                e.channelPaymentId(),
                e.channelChargeId(),
                e.channelRefundId(),
                e.channelDisputeId(),
                e.balanceTxnId(),
                e.amount(),
                e.fee(),
                e.channelFailCode(),
                e.failReason() == null ? null : e.failReason().name(),
                inboxId,
                e.disputeStatus(),
                e.disputeReason(),
                e.evidenceDueBy(),
                e.warningId(),
                e.fraudType(),
                e.disputeFunds() == null
                        ? List.of()
                        : e.disputeFunds().stream()
                                .map(f -> new ChannelPaymentEvent.DisputeFunds(f.balanceTxnId(), f.amount(), f.fee()))
                                .toList(),
                BizCoded.NONE);
    }
}
