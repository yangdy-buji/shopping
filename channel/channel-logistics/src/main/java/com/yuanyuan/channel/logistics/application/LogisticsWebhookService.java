package com.yuanyuan.channel.logistics.application;

import com.yuanyuan.channel.logistics.api.ChannelLogisticsApi.TrackingEvent;
import com.yuanyuan.channel.logistics.api.LogisticsProvider;
import com.yuanyuan.channel.logistics.api.LogisticsProvider.TrackingNotification;
import com.yuanyuan.channel.logistics.api.LogisticsWebhookApi;
import com.yuanyuan.channel.logistics.api.NotificationKind;
import com.yuanyuan.channel.logistics.infrastructure.LogisticsInboxMapper;
import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.crypto.SecretCipher;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.events.channel.logistics.ChannelCostAdjustedEvent;
import com.yuanyuan.events.channel.logistics.ChannelTrackingEvent;
import com.yuanyuan.events.channel.logistics.ChannelVoidResultEvent;
import com.yuanyuan.events.channel.logistics.TrackingPoint;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 物流入站 webhook（变更 iteration-3 #13）：验签 → 原文密文写 logistics_webhook_inbox（(provider, provider_event_id) 唯一，重复投递 DUPLICATE）
 * → 同一事务发布 ChannelTrackingEvent / ChannelCostAdjustedEvent / ChannelVoidResultEvent。
 * 测试模式事件（mode = test）只有 shop.channel.easypost.accept-test-events = true（dev / staging 对接模拟服务）时才发布，生产环境记 IGNORED（履约“测试事件进入生产环境一律丢弃”）。
 * 没有可用轨迹点（只有 unknown）的 tracker 事件记 IGNORED。
 */
@Service
class LogisticsWebhookService implements LogisticsWebhookApi {

    private static final Logger log = LoggerFactory.getLogger(LogisticsWebhookService.class);

    private final ChannelLogisticsService channels;
    private final LogisticsInboxMapper inbox;
    private final ApplicationEventPublisher publisher;
    private final SecretCipher cipher;
    private final IdGenerator ids;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final boolean acceptTestEvents;

    LogisticsWebhookService(
            ChannelLogisticsService channels,
            LogisticsInboxMapper inbox,
            ApplicationEventPublisher publisher,
            @Lazy SecretCipher cipher,
            IdGenerator ids,
            TransactionTemplate tx,
            Clock clock,
            @Value("${shop.channel.easypost.accept-test-events:false}") boolean acceptTestEvents) {
        this.channels = channels;
        this.inbox = inbox;
        this.publisher = publisher;
        this.cipher = cipher;
        this.ids = ids;
        this.tx = tx;
        this.clock = clock;
        this.acceptTestEvents = acceptTestEvents;
    }

    @Override
    public WebhookAck receive(String provider, Map<String, String> headers, byte[] body) {
        return receive(provider, null, headers, body);
    }

    /** 统一入口（平台 SPI 计划 M3）：按连接验签；旧路径传 null（默认连接）。收件箱按 (provider, 事件 id) 去重，与连接无关。 */
    @Override
    public WebhookAck receive(String provider, String connectionId, Map<String, String> headers, byte[] body) {
        LogisticsProvider p = channels.provider(provider);
        LogisticsProvider.WebhookBatch batch =
                p.parseWebhooks(connectionId, new LogisticsProvider.WebhookRequest(headers, body));
        String payloadEnc = Base64.getEncoder().encodeToString(cipher.encrypt(body));
        // 一次推送多单（快递鸟，cn-#33）：每单一行收件箱、各自去重与发布，同一事务；应答一次
        List<String> statuses = new java.util.ArrayList<>();
        String firstEventId = null;
        for (TrackingNotification n : batch.notifications()) {
            // 供应商没给事件 id 时生成一次性 id：这类推送无法按 id 去重，重推一次就会再进收件箱、再发布一次
            String eventId = n.providerEventId() == null ? "missing-" + ids.nextId() : n.providerEventId();
            if (firstEventId == null) {
                firstEventId = eventId;
            }
            statuses.add(store(p, n, eventId, payloadEnc));
        }
        // 整批应答取最“有效”的一单：有一单发布即 PUBLISHED，否则有重复即 DUPLICATE，其余（含空批、测试事件）为 IGNORED
        String status =
                statuses.contains("PUBLISHED") ? "PUBLISHED" : statuses.contains("DUPLICATE") ? "DUPLICATE" : "IGNORED";
        return new WebhookAck(p.code(), firstEventId, status, batch.ackBody(), batch.ackContentType());
    }

    private String store(LogisticsProvider p, TrackingNotification n, String eventId, String payloadEnc) {
        // 收件箱行 id 先取好，事件只构造一次（事件带 inboxId 以便追溯原文）；测试模式事件在生产环境丢弃
        long id = ids.nextId();
        DomainEvent event = (n.testMode() && !acceptTestEvents) ? null : toEvent(p.code(), n, id);
        return tx.execute(s -> {
            int rows = inbox.insertIgnore(
                    id,
                    p.code(),
                    eventId,
                    n.eventType() == null ? "" : n.eventType(),
                    payloadEnc,
                    event == null ? "IGNORED" : "PUBLISHED",
                    LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC));
            if (rows == 0) {
                log.info("logistics webhook duplicate: provider={} event={}", p.code(), eventId);
                return "DUPLICATE";
            }
            if (event == null) {
                return "IGNORED";
            }
            publisher.publishEvent(event);
            return "PUBLISHED";
        });
    }

    DomainEvent toEvent(String provider, TrackingNotification n, long inboxId) {
        if (n.kind() == NotificationKind.TRACKING && !n.events().isEmpty()) {
            TrackingEvent first = n.events().getFirst();
            List<TrackingPoint> points = n.events().stream()
                    .map(e -> new TrackingPoint(
                            e.eventTime(),
                            e.stdStatus().name(),
                            e.rawCode(),
                            e.description(),
                            e.location(),
                            e.zip(),
                            e.signatureObtained(),
                            e.deliveryPhotoAvailable()))
                    .toList();
            return new ChannelTrackingEvent(
                    DomainEvent.newEventId(),
                    first.trackingNo(),
                    clock.instant(),
                    provider,
                    n.providerEventId(),
                    n.providerShipmentId(),
                    first.carrierCode(),
                    first.trackingNo(),
                    points,
                    inboxId,
                    BizCoded.NONE);
        }
        if (n.kind() == NotificationKind.VOID_RESULT && n.providerShipmentId() != null) {
            return new ChannelVoidResultEvent(
                    DomainEvent.newEventId(),
                    n.providerShipmentId(),
                    clock.instant(),
                    provider,
                    n.providerEventId(),
                    n.providerShipmentId(),
                    n.voidStatus().name(),
                    null,
                    inboxId,
                    BizCoded.NONE);
        }
        if (n.kind() == NotificationKind.COST_ADJUSTMENT
                && n.providerShipmentId() != null
                && n.costAdjustment() != null) {
            return new ChannelCostAdjustedEvent(
                    DomainEvent.newEventId(),
                    n.providerShipmentId(),
                    clock.instant(),
                    provider,
                    n.providerEventId(),
                    n.providerShipmentId(),
                    null,
                    n.costAdjustment(),
                    n.eventType(),
                    inboxId,
                    BizCoded.NONE);
        }
        return null;
    }
}
