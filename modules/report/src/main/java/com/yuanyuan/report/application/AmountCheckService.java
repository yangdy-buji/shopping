package com.yuanyuan.report.application;

import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.report.domain.AmountRules;
import com.yuanyuan.report.domain.AmountRules.Diff;
import com.yuanyuan.report.domain.BusinessDay;
import com.yuanyuan.report.infrastructure.ReportMapper;
import com.yuanyuan.report.infrastructure.readonly.CrossModuleQueries;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

/**
 * 金额一致性巡检 AmountCheckJob（专题“价格与金额一致性”§7；资金与结算 §8 一期日终核对）。设计由支付模块执行、交易提供数据；
 * 一期单库，按用户决定 #4 放在报表模块经只读数据源逐笔核对（变更 iteration-4 #22）：前一业务日付款的父单（订单应付 / 支付单 / 渠道收款流水 / 账本）、
 * 前一业务日成功的退款（交易退款账本 − 扣减项 / 退款单 / 渠道退款流水 / 账本）、日终待匹配科目合计余额。
 * 差异写 amount_check_diff（同日同核对项同单据幂等）、错误日志告警，指标 report.amount-check.diffs（按核对项计数）与 report.amount-check.open。
 */
@Service
public class AmountCheckService {

    private static final Logger log = LoggerFactory.getLogger(AmountCheckService.class);
    /** 待匹配科目跨午夜在途的宽限。 */
    static final Duration SUSPENSE_GRACE = Duration.ofMinutes(10);

    private final CrossModuleQueries queries;
    private final ReportMapper mapper;
    private final IdGenerator ids;
    private final ObjectProvider<MeterRegistry> meters;
    private final Clock clock;
    private final AtomicLong openGauge = new AtomicLong();
    private volatile boolean gaugeRegistered;

    AmountCheckService(
            CrossModuleQueries queries,
            ReportMapper mapper,
            IdGenerator ids,
            ObjectProvider<MeterRegistry> meters,
            Clock clock) {
        this.queries = queries;
        this.mapper = mapper;
        this.ids = ids;
        this.meters = meters;
        this.clock = clock;
    }

    /** 核对一个业务日；返回发现的差异（含此前已记录的同一差异）。 */
    public List<Diff> run(LocalDate businessDay) {
        Instant from = BusinessDay.start(businessDay);
        Instant to = BusinessDay.end(businessDay);
        List<Diff> diffs = new ArrayList<>();
        queries.paymentFacts(from, to).forEach(f -> diffs.addAll(AmountRules.checkPayment(f)));
        queries.refundFacts(from, to).forEach(f -> diffs.addAll(AmountRules.checkRefund(f)));
        AmountRules.checkSuspense(queries.suspenseBalance(to), queries.suspenseBalance(to.plus(SUSPENSE_GRACE)))
                .ifPresent(diffs::add);
        LocalDateTime now = BusinessDay.utc(clock.instant());
        for (Diff d : diffs) {
            if (mapper.insertAmount(
                            ids.nextId(),
                            businessDay,
                            d.checkCode(),
                            d.parentOrderNo(),
                            d.refNo(),
                            d.expected(),
                            d.actual(),
                            d.diff(),
                            now)
                    == 1) {
                log.error(
                        "amount check difference {} found: day={} parent={} ref={} expected={} actual={}",
                        d.checkCode(),
                        businessDay,
                        d.parentOrderNo(),
                        d.refNo(),
                        d.expected().toPlainString(),
                        d.actual().toPlainString());
            }
        }
        report(diffs);
        return diffs;
    }

    private void report(List<Diff> diffs) {
        MeterRegistry registry = meters.getIfAvailable();
        if (registry == null) {
            return;
        }
        diffs.forEach(d -> registry.counter("report.amount-check.diffs", "check", d.checkCode())
                .increment());
        if (!gaugeRegistered) {
            registry.gauge("report.amount-check.open", openGauge);
            gaugeRegistered = true;
        }
        openGauge.set(mapper.amountOpenCount());
    }
}
