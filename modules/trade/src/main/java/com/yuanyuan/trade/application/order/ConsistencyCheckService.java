package com.yuanyuan.trade.application.order;

import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.fulfillment.api.Direction;
import com.yuanyuan.fulfillment.api.FulfillmentApi;
import com.yuanyuan.trade.domain.ConsistencyRules;
import com.yuanyuan.trade.infrastructure.ConsistencyDiffMapper;
import com.yuanyuan.trade.infrastructure.TradeJson;
import io.micrometer.core.instrument.MeterRegistry;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

/**
 * 钱货互锁禁止组合巡检（专题“交易状态机与钱货一致性”§7；变更 iteration-3 #106）：扫描前一业务日（America/Los_Angeles）有变化的已付款子单，
 * 交易自有事实 + 履约 listDeliveries / listPackages 交给 {@link ConsistencyRules} 判定，命中写 trade_consistency_diff（同日同组合同单幂等）、
 * 打错误日志告警，并上报指标 trade.consistency.violations（按组合编号计数）与 trade.consistency.open（未处置数）。
 * 一期单库，只读交易自有表；单张子单取履约事实失败不影响其他子单。
 */
@Service
public class ConsistencyCheckService {

    private static final Logger log = LoggerFactory.getLogger(ConsistencyCheckService.class);
    static final ZoneId BUSINESS_ZONE = ZoneId.of("America/Los_Angeles");

    private final ConsistencyDiffMapper diffs;
    private final FulfillmentApi fulfillment;
    private final SysConfig config;
    private final IdGenerator ids;
    private final ObjectProvider<MeterRegistry> meters;
    private final Clock clock;
    private final Map<Integer, java.util.concurrent.atomic.AtomicLong> open =
            new java.util.concurrent.ConcurrentHashMap<>();

    ConsistencyCheckService(
            ConsistencyDiffMapper diffs,
            FulfillmentApi fulfillment,
            SysConfig config,
            IdGenerator ids,
            ObjectProvider<MeterRegistry> meters,
            Clock clock) {
        this.diffs = diffs;
        this.fulfillment = fulfillment;
        this.config = config;
        this.ids = ids;
        this.meters = meters;
        this.clock = clock;
    }

    /** 巡检一个业务日；返回各组合命中数（组合编号 → 子单数）。 */
    public Map<Integer, Integer> run(LocalDate businessDay) {
        LocalDateTime from = utc(businessDay.atStartOfDay(BUSINESS_ZONE).toInstant());
        LocalDateTime to =
                utc(businessDay.plusDays(1).atStartOfDay(BUSINESS_ZONE).toInstant());
        Instant now = clock.instant();
        ConsistencyRules.Durations d = new ConsistencyRules.Durations(
                config.getDuration("trade.auto-complete.after-delivered", Duration.ofDays(7)),
                config.getDuration("trade.auto-complete.promise-buffer", Duration.ofDays(7)),
                config.getDuration("trade.auto-complete.no-promise", Duration.ofDays(10)),
                Duration.ofDays(5));
        Map<Integer, Integer> hits = new TreeMap<>();
        long after = 0;
        while (true) {
            List<Map<String, Object>> rows = diffs.candidates(from, to, after, 200);
            if (rows.isEmpty()) {
                break;
            }
            for (Map<String, Object> r : rows) {
                after = ((Number) get(r, "id")).longValue();
                String orderNo = String.valueOf(get(r, "orderNo"));
                try {
                    ConsistencyRules.Facts f = facts(r, orderNo);
                    for (Integer no : ConsistencyRules.check(f, d, now)) {
                        hits.merge(no, 1, Integer::sum);
                        record(businessDay, no, orderNo, f);
                    }
                } catch (RuntimeException e) {
                    log.warn("consistency check skipped an order: order={}", orderNo, e);
                }
            }
            if (rows.size() < 200) {
                break;
            }
        }
        report(hits);
        return hits;
    }

    private ConsistencyRules.Facts facts(Map<String, Object> r, String orderNo) {
        boolean over = false;
        for (Map<String, Object> c : diffs.componentRefunds(orderNo)) {
            BigDecimal original = dec(get(c, "original"));
            BigDecimal refunded = dec(get(c, "refunded"));
            if (refunded.signum() != 0
                    && (original.signum() != refunded.signum() || refunded.abs().compareTo(original.abs()) > 0)) {
                over = true;
            }
        }
        List<ConsistencyRules.DeliveryFact> deliveries = new ArrayList<>();
        for (FulfillmentApi.DeliveryView v : fulfillment.listDeliveries(orderNo)) {
            deliveries.add(new ConsistencyRules.DeliveryFact(
                    v.status() == null ? "" : v.status().name(),
                    v.addressVersion(),
                    v.currentShipBy() != null ? v.currentShipBy() : v.promisedShipBy()));
        }
        boolean pickedUp = !deliveries.isEmpty()
                && fulfillment.listPackages(orderNo).stream()
                        .anyMatch(p -> p.direction() != Direction.RETURN && p.pickedUpAt() != null);
        LocalDate promisedTo = date(get(r, "promisedDeliveryTo"));
        return new ConsistencyRules.Facts(
                str(get(r, "status")),
                str(get(r, "payStatus")),
                str(get(r, "deliveryBy")),
                dec(get(r, "payAmount")),
                dec(get(r, "refundedAmount")),
                str(get(r, "refundStatus")),
                dec(get(r, "ledgerRefunded")),
                instant(get(r, "outboundAt")),
                instant(get(r, "shippedAt")),
                instant(get(r, "deliveredAt")),
                instant(get(r, "completedAt")),
                str(get(r, "completeType")),
                instant(get(r, "promisedShipBy")),
                FulfillCommands.endOfDay(promisedTo),
                get(r, "addressVersion") == null ? 1 : ((Number) get(r, "addressVersion")).intValue(),
                get(r, "cancelRequestNo") != null,
                get(r, "holdCount") == null ? 0 : ((Number) get(r, "holdCount")).intValue(),
                over,
                pickedUp,
                deliveries);
    }

    private void record(LocalDate day, int no, String orderNo, ConsistencyRules.Facts f) {
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("status", f.status());
        snapshot.put("payStatus", f.payStatus());
        snapshot.put("refundStatus", f.refundStatus());
        snapshot.put("payAmount", f.payAmount() == null ? null : f.payAmount().toPlainString());
        snapshot.put(
                "ledgerRefunded",
                f.ledgerRefunded() == null ? null : f.ledgerRefunded().toPlainString());
        snapshot.put("completeType", f.completeType());
        snapshot.put("holdCount", f.holdCount());
        snapshot.put(
                "deliveries",
                f.deliveries().stream()
                        .map(x -> x.status() + "@v" + x.addressVersion())
                        .toList());
        if (diffs.insert(ids.nextId(), day, no, orderNo, TradeJson.write(snapshot), utc(clock.instant())) == 1) {
            log.error("consistency violation #{} found, manual review required: order={}", no, orderNo);
        }
    }

    private void report(Map<Integer, Integer> hits) {
        MeterRegistry registry = meters.getIfAvailable();
        if (registry == null) {
            return;
        }
        hits.forEach((no, n) -> registry.counter("trade.consistency.violations", "check", String.valueOf(no))
                .increment(n));
        open.values().forEach(v -> v.set(0));
        for (Map<String, Object> m : diffs.openCounts()) {
            int no = ((Number) get(m, "checkNo")).intValue();
            open.computeIfAbsent(
                            no,
                            k -> registry.gauge(
                                    "trade.consistency.open",
                                    io.micrometer.core.instrument.Tags.of("check", String.valueOf(k)),
                                    new java.util.concurrent.atomic.AtomicLong()))
                    .set(((Number) get(m, "n")).longValue());
        }
    }

    /** MySQL 驱动返回的列名大小写不定。 */
    private static Object get(Map<String, Object> m, String key) {
        Object v = m.get(key);
        if (v != null) {
            return v;
        }
        for (Map.Entry<String, Object> e : m.entrySet()) {
            if (e.getKey().equalsIgnoreCase(key)) {
                return e.getValue();
            }
        }
        return null;
    }

    private static String str(Object v) {
        return v == null ? null : v.toString();
    }

    private static BigDecimal dec(Object v) {
        return v == null ? BigDecimal.ZERO : new BigDecimal(v.toString());
    }

    private static Instant instant(Object v) {
        if (v instanceof LocalDateTime t) {
            return t.toInstant(ZoneOffset.UTC);
        }
        if (v instanceof Timestamp t) {
            return t.toLocalDateTime().toInstant(ZoneOffset.UTC);
        }
        return null;
    }

    private static LocalDate date(Object v) {
        if (v instanceof LocalDate d) {
            return d;
        }
        if (v instanceof java.sql.Date d) {
            return d.toLocalDate();
        }
        return null;
    }

    private static LocalDateTime utc(Instant t) {
        return LocalDateTime.ofInstant(t, ZoneOffset.UTC);
    }
}
