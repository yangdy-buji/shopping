package com.yuanyuan.analytics.application;

import com.yuanyuan.analytics.api.ServerEventApi;
import com.yuanyuan.analytics.domain.EventPropertyGuard;
import com.yuanyuan.analytics.domain.FunnelEvents;
import com.yuanyuan.analytics.infrastructure.AnalyticsRepository;
import com.yuanyuan.analytics.infrastructure.EventOutboxRepository;
import com.yuanyuan.analytics.infrastructure.EventOutboxRepository.OutboxRow;
import com.yuanyuan.common.config.FeatureFlags;
import com.yuanyuan.common.id.IdGenerator;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/**
 * 服务端漏斗事件入发件箱（平台 SPI 计划 K2 步骤 3、4、7）：开关 {@code analytics.posthog} → 事件名白名单 → 属性守卫（丢弃的个人信息计指标
 * {@code shop.analytics.pii_dropped}）→ 写 {@code ana_event_outbox}（PENDING）。不调用外部；任何失败只告警、不抛（不影响结算与下单）。
 *
 * <p>事件 id 由「来源 + 事件名」确定（UUID v3）：领域事件按其 eventId，web-buyer 按去重键；重放与重复调用不产生第二条，分析服务也按它去重。
 * distinct_id：有用户为 {@code u_<id>}，否则为匿名访客 id。
 */
@Service
class ServerEventService implements ServerEventApi {

    static final String FLAG = "analytics.posthog";
    static final String PAYMENT_METHOD_KEY = "ana:pm:";
    static final Duration PAYMENT_METHOD_TTL = Duration.ofHours(2);

    private static final Logger log = LoggerFactory.getLogger(ServerEventService.class);
    private static final Pattern ANON = Pattern.compile("^[A-Za-z0-9-]{16,40}$");
    private static final Set<String> METHODS = Set.of("card", "paypal", "wallet", "bank", "none");

    private final EventOutboxRepository outbox;
    private final AnalyticsRepository touchpoints;
    private final FeatureFlags flags;
    private final IdGenerator ids;
    private final JsonMapper json;
    private final StringRedisTemplate redis;
    private final ObjectProvider<MeterRegistry> meters;
    private final Clock clock;

    ServerEventService(
            EventOutboxRepository outbox,
            AnalyticsRepository touchpoints,
            FeatureFlags flags,
            IdGenerator ids,
            JsonMapper json,
            StringRedisTemplate redis,
            ObjectProvider<MeterRegistry> meters,
            Clock clock) {
        this.outbox = outbox;
        this.touchpoints = touchpoints;
        this.flags = flags;
        this.ids = ids;
        this.json = json;
        this.redis = redis;
        this.meters = meters;
        this.clock = clock;
    }

    boolean enabled() {
        try {
            return flags.isOn(FLAG);
        } catch (RuntimeException e) {
            return false;
        }
    }

    @Override
    public boolean record(String name, String anonId, Long userId, Map<String, ?> properties, String dedupeKey) {
        if (!FunnelEvents.isServerEvent(name)) {
            return false;
        }
        String source =
                dedupeKey == null || dedupeKey.isBlank() ? UUID.randomUUID().toString() : "web:" + dedupeKey;
        return enqueue(name, source, anonId, userId, null, properties, clock.instant());
    }

    @Override
    public void identify(String anonId, long userId) {
        if (!enabled() || !validAnon(anonId)) {
            return;
        }
        try {
            insert(
                    "$identify",
                    "identify:" + anonId + ":" + userId,
                    anonId,
                    userId,
                    null,
                    Map.of("$anon_distinct_id", anonId),
                    clock.instant());
        } catch (RuntimeException e) {
            log.warn("analytics identify not recorded: {}", e.getClass().getSimpleName());
        }
    }

    @Override
    public void notePaymentMethod(String parentOrderNo, String method) {
        if (parentOrderNo == null || method == null || !METHODS.contains(method) || !enabled()) {
            return;
        }
        try {
            redis.opsForValue().set(PAYMENT_METHOD_KEY + parentOrderNo, method, PAYMENT_METHOD_TTL);
        } catch (RuntimeException e) {
            log.debug("payment method hint not stored: {}", e.getClass().getSimpleName());
        }
    }

    /** 提交时记下的支付方式；没有时为 unknown。 */
    String paymentMethodOf(String parentOrderNo) {
        if (parentOrderNo == null) {
            return "unknown";
        }
        try {
            String v = redis.opsForValue().get(PAYMENT_METHOD_KEY + parentOrderNo);
            return v != null && METHODS.contains(v) ? v : "unknown";
        } catch (RuntimeException e) {
            return "unknown";
        }
    }

    /**
     * 入发件箱（监听器与 web-buyer 共用）。
     *
     * @param sourceKey 来源键（领域事件 id 或 web 去重键），与事件名一起确定事件 id
     * @param bizNo 关联单号，可空
     */
    boolean enqueue(
            String name,
            String sourceKey,
            String anonId,
            Long userId,
            String bizNo,
            Map<String, ?> properties,
            Instant occurredAt) {
        try {
            if (!enabled()) {
                return false;
            }
            if (userId == null && !validAnon(anonId)) {
                return false;
            }
            if (userId != null && !validAnon(anonId)) {
                // 领域事件只带用户 id：取该用户登录时关联的匿名访客 id（同意层的决定常记在访客上），供转发时判定同意
                anonId = anonOf(userId);
            }
            EventPropertyGuard.Result r = EventPropertyGuard.clean(name, properties);
            if (!r.accepted()) {
                return false;
            }
            if (r.piiDropped() > 0) {
                MeterRegistry m = meters.getIfAvailable();
                if (m != null) {
                    m.counter("shop.analytics.pii_dropped", "event", name).increment(r.piiDropped());
                }
            }
            return insert(
                    name, sourceKey, validAnon(anonId) ? anonId : null, userId, bizNo, r.properties(), occurredAt);
        } catch (RuntimeException e) {
            // 分析不影响业务：发件箱写失败只告警
            log.warn("analytics event {} not recorded: {}", name, e.getClass().getSimpleName());
            return false;
        }
    }

    /** 用户最近关联的匿名访客 id：先看登录时的 $identify，再看已合并的触点；都没有为 null。 */
    String anonOf(long userId) {
        try {
            return outbox.latestIdentifiedAnon(userId)
                    .or(() -> touchpoints.latestAnonOf(userId))
                    .filter(ServerEventService::validAnon)
                    .orElse(null);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private boolean insert(
            String name,
            String sourceKey,
            String anonId,
            Long userId,
            String bizNo,
            Map<String, ?> properties,
            Instant occurredAt) {
        String eventId = eventId(sourceKey, name);
        String distinct = userId != null ? "u_" + userId : anonId;
        LocalDateTime now = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        return outbox.insert(
                new OutboxRow(
                        ids.nextId(),
                        eventId,
                        name,
                        distinct,
                        anonId,
                        userId,
                        bizNo,
                        json.writeValueAsString(properties),
                        LocalDateTime.ofInstant(occurredAt, ZoneOffset.UTC),
                        EventOutboxRepository.PENDING,
                        0,
                        null),
                now);
    }

    /** 放弃某业务号下还没转发的事件。 */
    void dropPending(String bizNo, String reason) {
        outbox.dropPendingOf(bizNo, reason, LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC));
    }

    static String eventId(String sourceKey, String name) {
        return UUID.nameUUIDFromBytes((sourceKey + "|" + name).getBytes(StandardCharsets.UTF_8))
                .toString();
    }

    static boolean validAnon(String anonId) {
        return anonId != null && ANON.matcher(anonId).matches();
    }
}
