package com.yuanyuan.channel.logistics.application;

import com.yuanyuan.channel.logistics.api.InstantWebhookApi;
import com.yuanyuan.channel.logistics.api.LogisticsError;
import com.yuanyuan.channel.logistics.api.LogisticsWebhookApi.WebhookAck;
import com.yuanyuan.channel.logistics.infrastructure.LogisticsInboxMapper;
import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.crypto.SecretCipher;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.events.channel.logistics.ChannelInstantDeliveryEvent;
import com.yuanyuan.spi.BizContext;
import com.yuanyuan.spi.BizIdentity;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.instant.CallbackPort;
import com.yuanyuan.spi.instant.InstantOrder;
import com.yuanyuan.spi.instant.InstantProvider;
import com.yuanyuan.spi.runtime.SpiInvoker;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** {@link InstantWebhookApi} 的实现（中国站，cn-#170）：验签在接入包里，收件箱、去重与发布事件在这里（做法同 {@link LogisticsWebhookService}）。 */
@Service
class InstantWebhookService implements InstantWebhookApi {

    private static final Logger log = LoggerFactory.getLogger(InstantWebhookService.class);

    private final SpiInvoker invoker;
    private final String siteIdentity;
    private final LogisticsInboxMapper inbox;
    private final ApplicationEventPublisher publisher;
    private final SecretCipher cipher;
    private final IdGenerator ids;
    private final TransactionTemplate tx;
    private final Clock clock;

    InstantWebhookService(
            SpiInvoker invoker,
            @Value("#{T(com.yuanyuan.common.site.SiteIdentity).code()}") String siteIdentity,
            LogisticsInboxMapper inbox,
            ApplicationEventPublisher publisher,
            @Lazy SecretCipher cipher,
            IdGenerator ids,
            TransactionTemplate tx,
            Clock clock) {
        this.invoker = invoker;
        this.siteIdentity = siteIdentity;
        this.inbox = inbox;
        this.publisher = publisher;
        this.cipher = cipher;
        this.ids = ids;
        this.tx = tx;
        this.clock = clock;
    }

    @Override
    public WebhookAck receive(String provider, String connectionId, Map<String, String> headers, byte[] body) {
        CallbackPort.Parsed parsed = parse(provider, connectionId, headers, body);
        String payloadEnc = Base64.getEncoder().encodeToString(cipher.encrypt(body));
        List<String> statuses = new ArrayList<>();
        for (CallbackPort.Notice n : parsed.notices()) {
            statuses.add(store(provider, n, payloadEnc));
        }
        String status =
                statuses.contains("PUBLISHED") ? "PUBLISHED" : statuses.contains("DUPLICATE") ? "DUPLICATE" : "IGNORED";
        return new WebhookAck(
                provider,
                parsed.notices().getFirst().eventId(),
                status,
                parsed.responseBody(),
                parsed.responseContentType());
    }

    private CallbackPort.Parsed parse(String provider, String connectionId, Map<String, String> headers, byte[] body) {
        BizContext biz = new BizContext(BizIdentity.of(siteIdentity), Set.of(), null, null);
        try {
            return invoker.provider(InstantProvider.class, biz)
                    .byCode(provider)
                    .connection(connectionId)
                    .call((p, ctx) -> p.callbacks()
                            .orElseThrow(() -> SpiException.unsupported("instant callbacks"))
                            .parse(ctx, headers, body));
        } catch (SpiException e) {
            throw switch (e.kind()) {
                // 签名不对、连接或服务商不存在都按验签失败拒绝，不暴露哪些连接存在
                case INVALID_REQUEST, UNSUPPORTED ->
                    new BizException(LogisticsError.CHANNEL_LOGISTICS_WEBHOOK_SIGNATURE_INVALID);
                default -> ShippingSpiAdapter.translate(e);
            };
        }
    }

    private String store(String provider, CallbackPort.Notice n, String payloadEnc) {
        long id = ids.nextId();
        ChannelInstantDeliveryEvent event = event(provider, n, id, clock.instant());
        return tx.execute(s -> {
            int rows = inbox.insertIgnore(
                    id,
                    provider,
                    n.eventId(),
                    n.rawStatus() == null ? "" : n.rawStatus(),
                    payloadEnc,
                    event == null ? "IGNORED" : "PUBLISHED",
                    LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC));
            if (rows == 0) {
                log.info("instant delivery webhook duplicate: provider={} event={}", provider, n.eventId());
                return "DUPLICATE";
            }
            if (event == null) {
                return "IGNORED";
            }
            publisher.publishEvent(event);
            return "PUBLISHED";
        });
    }

    /** 与配送无关的通知（没有订单信息）只进收件箱，不发事件。 */
    static ChannelInstantDeliveryEvent event(String provider, CallbackPort.Notice n, long inboxId, Instant now) {
        InstantOrder o = n.order();
        if (o == null) {
            return null;
        }
        return new ChannelInstantDeliveryEvent(
                DomainEvent.newEventId(),
                o.clientOrderNo() == null ? o.providerOrderNo() : o.clientOrderNo(),
                now,
                provider,
                n.eventId(),
                o.providerOrderNo(),
                o.clientOrderNo(),
                o.status() == null ? null : o.status().name(),
                o.courier(),
                o.cost(),
                o.penalty(),
                o.reason(),
                n.occurredAt() == null ? now : n.occurredAt(),
                inboxId,
                BizCoded.NONE);
    }
}
