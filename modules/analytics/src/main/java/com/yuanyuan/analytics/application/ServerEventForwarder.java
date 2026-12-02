package com.yuanyuan.analytics.application;

import com.yuanyuan.analytics.api.AttributionQueryApi;
import com.yuanyuan.analytics.domain.FunnelEvents;
import com.yuanyuan.analytics.infrastructure.EventOutboxRepository;
import com.yuanyuan.analytics.infrastructure.EventOutboxRepository.OutboxRow;
import com.yuanyuan.common.config.FeatureFlags;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.spi.BizContext;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.analytics.AnalyticsCapability;
import com.yuanyuan.spi.analytics.AnalyticsEvent;
import com.yuanyuan.spi.analytics.AnalyticsLimits;
import com.yuanyuan.spi.analytics.AnalyticsSinkProvider;
import com.yuanyuan.spi.analytics.CaptureOutcome;
import com.yuanyuan.spi.runtime.SpiInvoker;
import io.micrometer.core.instrument.MeterRegistry;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 发件箱转发（平台 SPI 计划 K2 步骤 5、6）：开关 {@code analytics.posthog} 打开时取到期的 PENDING 行，先按同意（第三方先同意制）筛掉——未同意的置
 * DROPPED、不发送；再补转发时才确定的属性（order_paid 的 attributed_source、order_submitted 的 payment_method），经 {@link SpiInvoker} 调分析接入包。
 * 不在事务内调用外部（运行时负责超时与熔断）。结果：
 *
 * <ul>
 *   <li>Accepted → SENT；Rejected → 被拒的 DROPPED、其余 SENT
 *   <li>RATE_LIMITED → 按 retry-after 与指数退避取大者；RETRYABLE / AUTH_FAILED / 其他 → 指数退避（1、2、4… 分钟，上限 1 小时）
 *   <li>QUOTA_EXHAUSTED → 不计失败次数，推迟到下个整点
 *   <li>本轮连续失败超过 {@code analytics.posthog.give-up-after}（默认 24 小时）→ DROPPED，记错误日志与指标 {@code shop.analytics.forward_dropped}
 * </ul>
 */
@Service
class ServerEventForwarder {

    static final String FLAG = ServerEventService.FLAG;
    static final Duration MAX_BACKOFF = Duration.ofHours(1);
    /** order_paid 等订单归因的时长：归因监听器与本模块的监听器并行消费 OrderPaid，支付后 2 分钟内还没有归因就再等 30 秒。 */
    static final Duration ATTRIBUTION_WAIT = Duration.ofSeconds(30);

    static final Duration ATTRIBUTION_GRACE = Duration.ofMinutes(2);

    private static final Logger log = LoggerFactory.getLogger(ServerEventForwarder.class);

    private final EventOutboxRepository outbox;
    private final ServerEventService events;
    private final TrackingConsent consent;
    private final AttributionQueryApi attribution;
    private final SpiInvoker spi;
    private final SysConfig config;
    private final FeatureFlags flags;
    private final JsonMapper json;
    private final ObjectProvider<MeterRegistry> meters;
    private final Clock clock;
    private final String siteIdentity;

    ServerEventForwarder(
            EventOutboxRepository outbox,
            ServerEventService events,
            TrackingConsent consent,
            AttributionQueryApi attribution,
            SpiInvoker spi,
            SysConfig config,
            FeatureFlags flags,
            JsonMapper json,
            ObjectProvider<MeterRegistry> meters,
            Clock clock,
            @Value("#{T(com.yuanyuan.common.site.SiteIdentity).code()}") String siteIdentity) {
        this.outbox = outbox;
        this.events = events;
        this.consent = consent;
        this.attribution = attribution;
        this.spi = spi;
        this.config = config;
        this.flags = flags;
        this.json = json;
        this.meters = meters;
        this.clock = clock;
        this.siteIdentity = siteIdentity;
    }

    /** 转发一批；返回本批处理的行数（含置为 DROPPED 的）。 */
    int forwardOnce() {
        if (!events.enabled()) {
            return 0;
        }
        LocalDateTime now = now();
        int size = Math.max(1, Math.min(AnalyticsLimits.MAX_BATCH, config.getInt("analytics.posthog.batch-size", 500)));
        List<OutboxRow> due = outbox.due(now, size);
        if (due.isEmpty()) {
            return 0;
        }
        Map<String, Boolean> consentCache = new HashMap<>();
        List<Long> noConsent = new ArrayList<>();
        List<Long> unsupported = new ArrayList<>();
        Map<String, OutboxRow> byEventId = new LinkedHashMap<>();
        List<AnalyticsEvent> batch = new ArrayList<>();
        Boolean identify = null;
        List<Long> waitAttribution = new ArrayList<>();
        for (OutboxRow r : due) {
            String key = r.anonId() + "|" + r.userId();
            boolean allowed = consentCache.computeIfAbsent(key, k -> allowed(r));
            if (!allowed) {
                noConsent.add(r.id());
                continue;
            }
            if (awaitingAttribution(r, now)) {
                waitAttribution.add(r.id());
                continue;
            }
            if (AnalyticsEvent.IDENTIFY.equals(r.name())) {
                if (identify == null) {
                    identify = declaresIdentify();
                }
                if (!identify) {
                    unsupported.add(r.id());
                    continue;
                }
            }
            try {
                AnalyticsEvent e = toEvent(r);
                batch.add(e);
                byEventId.put(e.eventId(), r);
            } catch (RuntimeException ex) {
                unsupported.add(r.id());
            }
        }
        outbox.postpone(waitAttribution, now.plus(ATTRIBUTION_WAIT), "awaiting attribution", now);
        outbox.markDropped(noConsent, "no analytics consent", now);
        outbox.markDropped(unsupported, "not deliverable", now);
        if (batch.isEmpty()) {
            return due.size();
        }
        List<OutboxRow> sending = new ArrayList<>(byEventId.values());
        try {
            CaptureOutcome out = spi.provider(AnalyticsSinkProvider.class, BizContext.of(siteIdentity))
                    .call((p, c) -> p.capture(c, batch));
            if (out instanceof CaptureOutcome.Rejected rej) {
                Set<String> rejected = new HashSet<>(rej.eventIds());
                List<Long> drop = new ArrayList<>();
                List<Long> ok = new ArrayList<>();
                for (OutboxRow r : sending) {
                    (rejected.contains(r.eventId()) ? drop : ok).add(r.id());
                }
                outbox.markDropped(drop, "rejected " + rej.reason(), now);
                outbox.markSent(ok, now);
                log.warn("analytics forward: {} events rejected by provider ({})", drop.size(), rej.reason());
            } else {
                outbox.markSent(ids(sending), now);
            }
        } catch (SpiException e) {
            failed(sending, e, now);
        } catch (RuntimeException e) {
            failed(sending, SpiException.retryable(e.getClass().getSimpleName()), now);
        }
        return due.size();
    }

    /** 清理已结束的旧行；返回删除行数。 */
    int purge() {
        Duration keep = config.getDuration("analytics.posthog.sent-retention", Duration.ofDays(7));
        LocalDateTime cutoff = now().minus(keep);
        int total = 0;
        int n;
        do {
            n = outbox.purgeFinishedBefore(cutoff, 1000);
            total += n;
        } while (n == 1000);
        return total;
    }

    private void failed(List<OutboxRow> rows, SpiException e, LocalDateTime now) {
        String error = e.kind().name();
        if (e.kind() == SpiException.Kind.QUOTA_EXHAUSTED) {
            LocalDateTime nextHour = now.truncatedTo(ChronoUnit.HOURS).plusHours(1);
            outbox.postpone(ids(rows), nextHour, error, now);
            log.warn("analytics forward: provider quota exhausted, postponed to {}", nextHour);
            return;
        }
        Duration giveUp = config.getDuration("analytics.posthog.give-up-after", Duration.ofHours(24));
        List<Long> drop = new ArrayList<>();
        Map<LocalDateTime, List<Long>> retry = new LinkedHashMap<>();
        for (OutboxRow r : rows) {
            if (r.firstFailedAt() != null && !r.firstFailedAt().plus(giveUp).isAfter(now)) {
                drop.add(r.id());
                continue;
            }
            Duration delay = backoff(r.attempts());
            if (e.kind() == SpiException.Kind.RATE_LIMITED && e.retryAfter().isPresent()) {
                Duration after = e.retryAfter().get();
                delay = after.compareTo(delay) > 0 ? after : delay;
            }
            retry.computeIfAbsent(now.plus(delay), k -> new ArrayList<>()).add(r.id());
        }
        retry.forEach((next, ids) -> outbox.markFailed(ids, error, next, now));
        if (!drop.isEmpty()) {
            outbox.markDropped(drop, "gave up after " + giveUp + ": " + error, now);
            MeterRegistry m = meters.getIfAvailable();
            if (m != null) {
                m.counter("shop.analytics.forward_dropped").increment(drop.size());
            }
            log.error("analytics forward: dropped {} events after failing for {} ({})", drop.size(), giveUp, error);
        } else {
            log.warn("analytics forward failed ({}), {} events will be retried", error, rows.size());
        }
    }

    /** 第 n 次失败后的等待：1、2、4、8… 分钟，上限 1 小时。 */
    static Duration backoff(int attempts) {
        int exp = Math.min(Math.max(attempts, 0), 6);
        Duration d = Duration.ofMinutes(1L << exp);
        return d.compareTo(MAX_BACKOFF) > 0 ? MAX_BACKOFF : d;
    }

    /** 归因开关打开、支付不到 2 分钟、还没有归因行的 order_paid：先等归因（attributed_source 才准）。 */
    private boolean awaitingAttribution(OutboxRow r, LocalDateTime now) {
        if (!FunnelEvents.ORDER_PAID.equals(r.name()) || r.bizNo() == null) {
            return false;
        }
        if (!r.occurredAt().plus(ATTRIBUTION_GRACE).isAfter(now)) {
            return false;
        }
        try {
            return flags.isOn(OrderAttributionService.FLAG)
                    && attribution.byOrder(r.bizNo()).isEmpty();
        } catch (RuntimeException e) {
            return false;
        }
    }

    private boolean allowed(OutboxRow r) {
        try {
            return consent.thirdPartyAllowed(r.anonId(), r.userId());
        } catch (RuntimeException e) {
            // 同意状态查不到：按未同意处理会永久丢弃，这里视为暂时不发（本行留待下次）
            throw new IllegalStateException("consent lookup failed", e);
        }
    }

    private boolean declaresIdentify() {
        try {
            return spi.provider(AnalyticsSinkProvider.class, BizContext.of(siteIdentity))
                    .call(p -> p.descriptor().declares(AnalyticsCapability.IDENTIFY.name()));
        } catch (RuntimeException e) {
            return false;
        }
    }

    AnalyticsEvent toEvent(OutboxRow r) {
        Map<String, Object> props = new LinkedHashMap<>();
        JsonNode node = json.readTree(r.propertiesJson());
        node.properties().forEach(en -> {
            JsonNode v = en.getValue();
            if (v.isBoolean()) {
                props.put(en.getKey(), v.asBoolean());
            } else if (v.isNumber()) {
                props.put(en.getKey(), v.decimalValue());
            } else if (v.isString()) {
                props.put(en.getKey(), v.asString());
            }
        });
        if (FunnelEvents.ORDER_PAID.equals(r.name()) && !props.containsKey("attributed_source")) {
            props.put("attributed_source", attributedSource(r.bizNo()));
        }
        if (FunnelEvents.ORDER_SUBMITTED.equals(r.name()) && !props.containsKey("payment_method")) {
            BigDecimal amount = props.get("amount") instanceof BigDecimal b ? b : null;
            String method = events.paymentMethodOf(r.bizNo());
            props.put(
                    "payment_method",
                    "unknown".equals(method) && amount != null && amount.signum() == 0 ? "none" : method);
        }
        return new AnalyticsEvent(
                r.eventId(), r.name(), r.distinctId(), r.occurredAt().toInstant(ZoneOffset.UTC), props);
    }

    private String attributedSource(String orderNo) {
        if (orderNo == null) {
            return "unknown";
        }
        try {
            return attribution.byOrder(orderNo).stream()
                    .filter(a -> "LAST_NON_DIRECT".equals(a.model()))
                    .map(AttributionQueryApi.AttributionView::source)
                    .filter(Objects::nonNull)
                    .map(s -> s.toLowerCase(Locale.ROOT))
                    .filter(s -> s.matches("^[a-z0-9._-]{1,64}$"))
                    .findFirst()
                    .orElse("unknown");
        } catch (RuntimeException e) {
            return "unknown";
        }
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(Instant.now(clock), ZoneOffset.UTC);
    }

    private static List<Long> ids(List<OutboxRow> rows) {
        return rows.stream().map(OutboxRow::id).toList();
    }
}
