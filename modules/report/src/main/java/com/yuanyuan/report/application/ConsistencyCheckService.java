package com.yuanyuan.report.application;

import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.report.domain.BusinessDay;
import com.yuanyuan.report.domain.ConsistencyRules;
import com.yuanyuan.report.infrastructure.ReportMapper;
import com.yuanyuan.report.infrastructure.readonly.CrossModuleQueries;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/**
 * 钱货互锁禁止组合巡检（专题“交易状态机与钱货一致性”§7）：迭代 3 在交易模块（trade.consistency-check，变更 iteration-3 #106），
 * 迭代 4 随用户决定 #4 迁到报表模块（变更 iteration-4 #23）。扫描前一业务日（America/Los_Angeles）子单、售后单、发货单或退款单有变化的已付款子单，
 * 经只读数据源取五个维度事实交给 {@link ConsistencyRules} 判定，命中写 consistency_diff（同日同组合同单幂等）、错误日志告警，
 * 指标 report.consistency.violations（按组合计数）与 report.consistency.open（未处置数）。单张子单取数失败不影响其他子单。
 */
@Service
public class ConsistencyCheckService {

    private static final Logger log = LoggerFactory.getLogger(ConsistencyCheckService.class);
    static final JsonMapper JSON = JsonMapper.builder().build();

    private final CrossModuleQueries queries;
    private final ReportMapper mapper;
    private final SysConfig config;
    private final IdGenerator ids;
    private final ObjectProvider<MeterRegistry> meters;
    private final Clock clock;
    private final Map<Integer, AtomicLong> open = new ConcurrentHashMap<>();

    ConsistencyCheckService(
            CrossModuleQueries queries,
            ReportMapper mapper,
            SysConfig config,
            IdGenerator ids,
            ObjectProvider<MeterRegistry> meters,
            Clock clock) {
        this.queries = queries;
        this.mapper = mapper;
        this.config = config;
        this.ids = ids;
        this.meters = meters;
        this.clock = clock;
    }

    /** 巡检一个业务日；返回各组合命中数（组合编号 → 子单数）。 */
    public Map<Integer, Integer> run(LocalDate businessDay) {
        Instant now = clock.instant();
        ConsistencyRules.Durations d = durations(config);
        Map<Integer, Integer> hits = new TreeMap<>();
        Instant from = BusinessDay.start(businessDay);
        Instant to = BusinessDay.end(businessDay);
        // 按子单号游标翻页（变更 iteration-4 #195）：候选再多也只一页页取，不一次性载入
        String after = "";
        List<String> page;
        do {
            page = queries.consistencyCandidates(from, to, after, CrossModuleQueries.CANDIDATE_PAGE);
            for (String orderNo : page) {
                check(businessDay, orderNo, d, now, hits);
            }
            if (!page.isEmpty()) {
                after = page.getLast();
            }
        } while (page.size() == CrossModuleQueries.CANDIDATE_PAGE);
        report(hits);
        return hits;
    }

    /** 时长参数（与自动完成同一组 sys_config；巡检与复核共用）。 */
    static ConsistencyRules.Durations durations(SysConfig config) {
        return new ConsistencyRules.Durations(
                config.getDuration("trade.auto-complete.after-delivered", Duration.ofDays(7)),
                config.getDuration("trade.auto-complete.promise-buffer", Duration.ofDays(7)),
                config.getDuration("trade.auto-complete.no-promise", Duration.ofDays(10)),
                Duration.ofDays(5));
    }

    /** 巡检一张子单；单张取数失败只记日志，不影响其他子单。 */
    private void check(
            LocalDate businessDay,
            String orderNo,
            ConsistencyRules.Durations d,
            Instant now,
            Map<Integer, Integer> hits) {
        try {
            Optional<ConsistencyRules.Facts> facts = queries.consistencyFacts(orderNo);
            if (facts.isEmpty()) {
                return;
            }
            for (Integer no : ConsistencyRules.check(facts.get(), d, now)) {
                hits.merge(no, 1, Integer::sum);
                record(businessDay, no, orderNo, facts.get());
            }
        } catch (RuntimeException e) {
            log.warn("consistency check skipped an order: order={}", orderNo, e);
        }
    }

    private void record(LocalDate day, int no, String orderNo, ConsistencyRules.Facts f) {
        if (mapper.insertConsistency(
                        ids.nextId(),
                        day,
                        no,
                        orderNo,
                        JSON.writeValueAsString(snapshot(f)),
                        BusinessDay.utc(clock.instant()))
                == 1) {
            log.error("consistency violation #{} found, manual review required: order={}", no, orderNo);
        }
    }

    /** 各维度状态快照（不含个人信息）。 */
    static Map<String, Object> snapshot(ConsistencyRules.Facts f) {
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("status", f.status());
        s.put("payStatus", f.payStatus());
        s.put("fulfillmentType", f.fulfillmentType());
        s.put("deliveryBy", f.deliveryBy());
        s.put("refundStatus", f.refundStatus());
        s.put("payAmount", plain(f.payAmount()));
        s.put("refundedAmount", plain(f.refundedAmount()));
        s.put("ledgerRefunded", plain(f.ledgerRefunded()));
        s.put("disputeLost", plain(f.disputeLost()));
        s.put("completeType", f.completeType());
        s.put("holdCount", f.holdCount());
        s.put("addressVersion", f.addressVersion());
        s.put(
                "deliveries",
                f.deliveries() == null
                        ? List.of()
                        : f.deliveries().stream()
                                .map(x -> x.status() + "@v" + x.addressVersion())
                                .toList());
        ConsistencyRules.CrossFacts x = f.cross();
        if (x != null) {
            s.put(
                    "aftersales",
                    x.aftersales() == null
                            ? List.of()
                            : x.aftersales().stream()
                                    .map(a -> a.aftersaleNo() + ":" + a.type() + ":" + a.status() + ":"
                                            + (a.refundOrderStatus() == null ? "-" : a.refundOrderStatus()))
                                    .toList());
            s.put(
                    "lines",
                    x.lines() == null
                            ? List.of()
                            : x.lines().stream()
                                    .filter(l -> l.unshippedRefunded() != null
                                            && l.unshippedRefunded().signum() > 0)
                                    .map(l -> l.itemId() + ":qty=" + plain(l.quantity()) + ",refunded="
                                            + plain(l.unshippedRefunded()) + ",outbound=" + plain(l.outbound()))
                                    .toList());
            if (x.payment() != null) {
                Map<String, Object> p = new LinkedHashMap<>();
                p.put("amount", plain(x.payment().amount()));
                p.put("refunded", plain(x.payment().refunded()));
                p.put("refunding", plain(x.payment().refunding()));
                p.put("disputeLost", plain(x.payment().disputeLost()));
                p.put("refundHold", x.payment().refundHold());
                s.put("payment", p);
            }
        }
        return s;
    }

    private void report(Map<Integer, Integer> hits) {
        MeterRegistry registry = meters.getIfAvailable();
        if (registry == null) {
            return;
        }
        hits.forEach((no, n) -> registry.counter("report.consistency.violations", "check", String.valueOf(no))
                .increment(n));
        open.values().forEach(v -> v.set(0));
        for (Map<String, Object> m : mapper.consistencyOpenCounts()) {
            int no = ((Number) Rows.get(m, "checkNo")).intValue();
            open.computeIfAbsent(
                            no,
                            k -> registry.gauge(
                                    "report.consistency.open", Tags.of("check", String.valueOf(k)), new AtomicLong()))
                    .set(((Number) Rows.get(m, "n")).longValue());
        }
    }

    private static String plain(BigDecimal v) {
        return v == null ? null : v.toPlainString();
    }
}
