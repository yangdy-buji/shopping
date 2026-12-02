package com.yuanyuan.trade.application.order;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.channel.tax.api.TaxProvider;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.event.ConsumedEventGuard;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.events.payment.DisputeClosed;
import com.yuanyuan.events.payment.DisputeOpened;
import com.yuanyuan.events.payment.EarlyFraudWarningReceived;
import com.yuanyuan.pricing.core.DisputeSplit;
import com.yuanyuan.trade.api.AutoCompleteHoldReason;
import com.yuanyuan.trade.api.CancelRequestReason;
import com.yuanyuan.trade.api.OperatorType;
import com.yuanyuan.trade.api.OrderStatus;
import com.yuanyuan.trade.domain.DisputeTaxLines;
import com.yuanyuan.trade.infrastructure.OrderDisputeMapper;
import com.yuanyuan.trade.infrastructure.TaxRecalcMapper;
import com.yuanyuan.trade.infrastructure.TaxRecalcRow;
import com.yuanyuan.trade.infrastructure.TradeOrderRow;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Currency;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

/**
 * 交易消费拒付与早期欺诈预警（交易“消费事件”表支付行；专题“交易状态机与钱货一致性”§4；变更 iteration-4 #46、#47）：
 *
 * <ul>
 *   <li>DisputeOpened：父单下全部已付子单记拒付台账（OPEN，订单可执行操作与售后订单视图的 disputeHold 据此为 true）并写自动完成暂停 DISPUTE
 *       （已完成 / 已关闭的子单不写暂停）；未出库发货单的拦截由履约消费同一事件完成
 *   <li>DisputeClosed：解除暂停；败诉或接受时按拒付金额用 pricing-core DisputeSplit 按子单实付比例拆分（与结算冲回同口径）回写台账，
 *       再按行调 TaxProvider.reverse（幂等键 = 拒付号-序号：tax_reversal.refund_no 唯一，一个拒付涉及多张子单时逐张提交，变更 #47）
 *   <li>EarlyFraudWarningReceived：子单待发货且未出库 → 发 OrderCancelRequested(EARLY_FRAUD_WARNING)，售后建系统单先拦截后退款；
 *       已出库 / 已发货、该子单已有进行中的拒付（钱已被扣回，退款会重复退钱）或进行中的售后 → 订单日志 EFW_MANUAL_REVIEW 并告警，由运营人工复核
 *       （退款仍只由售后发起；变更 iteration-4 #49）
 * </ul>
 * 税务冲回与台账写入分开：渠道失败抛出由事件发布登记重试，guard 只在冲回成功后才记消费（冲回本身按幂等键去重）。
 */
@Component
class OrderDisputeListener {

    private static final Logger log = LoggerFactory.getLogger(OrderDisputeListener.class);

    private final ConsumedEventGuard guard;
    private final OrderLines orders;
    private final OrderDisputeMapper disputes;
    private final OrderCompletionService completion;
    private final OrderCancelService cancels;
    private final TaxProvider tax;
    private final TaxRecalcMapper recalc;
    private final Clock clock;

    OrderDisputeListener(
            ConsumedEventGuard guard,
            OrderLines orders,
            OrderDisputeMapper disputes,
            OrderCompletionService completion,
            OrderCancelService cancels,
            TaxProvider tax,
            TaxRecalcMapper recalc,
            Clock clock) {
        this.recalc = recalc;
        this.guard = guard;
        this.orders = orders;
        this.disputes = disputes;
        this.completion = completion;
        this.cancels = cancels;
        this.tax = tax;
        this.clock = clock;
    }

    @ApplicationModuleListener
    void on(DisputeOpened e) {
        if (!guard.firstTime(e.eventId(), "trade.disputeOpened")) {
            return;
        }
        LocalDateTime now = now();
        for (TradeOrderRow o : paidOrders(e.parentOrderNo())) {
            if (disputes.open(o.orderNo, e.disputeNo(), o.parentOrderNo, currency(o), now) == 1) {
                orders.log(
                        o.orderNo,
                        o.status,
                        o.status,
                        "DISPUTE_OPENED",
                        OperatorType.SYSTEM.name(),
                        null,
                        e.disputeNo(),
                        now);
                completion.pause(o.orderNo, AutoCompleteHoldReason.DISPUTE, e.disputeNo(), "SYSTEM");
            }
            // 已有该拒付的台账行（关闭事件先到并已结案）：不再写暂停，避免留下解不掉的 DISPUTE 暂停
        }
    }

    @ApplicationModuleListener
    void on(DisputeClosed e) {
        if (!guard.firstTime(e.eventId(), "trade.disputeClosed")) {
            return;
        }
        LocalDateTime now = now();
        List<TradeOrderRow> subs = paidOrders(e.parentOrderNo());
        boolean loss = "LOST".equals(e.outcome()) || "ACCEPTED".equals(e.outcome());
        Map<String, DisputeSplit.Part> parts = loss ? split(e.amount(), subs) : Map.of();
        for (TradeOrderRow o : subs) {
            DisputeSplit.Part p = parts.get(o.orderNo);
            // 开立事件丢失（或先于付款记录到达）时补建台账行再关闭
            disputes.open(o.orderNo, e.disputeNo(), o.parentOrderNo, currency(o), now);
            if (disputes.close(
                            o.orderNo,
                            e.disputeNo(),
                            e.outcome(),
                            p == null ? null : p.amount().amount(),
                            p == null ? null : p.tax().amount(),
                            now)
                    == 1) {
                orders.log(
                        o.orderNo,
                        o.status,
                        o.status,
                        "DISPUTE_CLOSED",
                        OperatorType.SYSTEM.name(),
                        null,
                        e.disputeNo() + ":" + e.outcome(),
                        now);
            }
            completion.resume(o.orderNo, AutoCompleteHoldReason.DISPUTE, e.disputeNo(), "SYSTEM");
        }
        if (loss) {
            reverseTax(e, subs, parts);
        }
    }

    @ApplicationModuleListener
    void on(EarlyFraudWarningReceived e) {
        if (!guard.firstTime(e.eventId(), "trade.earlyFraudWarning")) {
            return;
        }
        LocalDateTime now = now();
        for (TradeOrderRow o : paidOrders(e.parentOrderNo())) {
            if (OrderStatus.CLOSED.name().equals(o.status)) {
                continue;
            }
            // 已有进行中的拒付：钱已由拒付扣回，再退款会重复退钱（售后也拒绝建单），转人工
            // 已有进行中的售后：售后会拒绝再建系统单，留下没有售后单的取消请求，转人工
            String requestNo = disputes.countOpen(o.orderNo) > 0 || "IN_PROGRESS".equals(o.aftersaleStatus)
                    ? null
                    : cancels.requestSystemCancel(
                            o, CancelRequestReason.EARLY_FRAUD_WARNING, "early fraud warning " + e.warningId());
            if (requestNo == null) {
                orders.log(
                        o.orderNo,
                        o.status,
                        o.status,
                        "EFW_MANUAL_REVIEW",
                        OperatorType.SYSTEM.name(),
                        null,
                        e.warningId(),
                        now);
                log.error(
                        "early fraud warning on shipped order, manual review required: order={} warning={}",
                        o.orderNo,
                        e.warningId());
            }
        }
    }

    /** 税务冲回：子单逐张提交，幂等键 = 拒付号-序号（按子单号排序的序号，与重投无关）；降级估算且补算尚未提交的子单没有税务交易可冲，跳过并告警（同售后退款冲回，iteration-3 #105）。 */
    void reverseTax(DisputeClosed e, List<TradeOrderRow> subs, Map<String, DisputeSplit.Part> parts) {
        List<TradeOrderRow> sorted = new ArrayList<>(subs);
        sorted.sort((a, b) -> a.orderNo.compareTo(b.orderNo));
        for (int i = 0; i < sorted.size(); i++) {
            TradeOrderRow o = sorted.get(i);
            DisputeSplit.Part p = parts.get(o.orderNo);
            if (p == null || p.tax().isZero()) {
                continue;
            }
            Map<Long, String> keys = orders.itemsOf(o.orderNo).stream()
                    .collect(Collectors.toMap(it -> it.itemId, it -> it.lineKey, (a, b) -> a, HashMap::new));
            List<DisputeTaxLines.Detail> details = orders.detailsOf(o.orderNo).stream()
                    .map(d -> new DisputeTaxLines.Detail(d.itemId, d.type, Money.of(d.amount, cur(d.currency))))
                    .toList();
            List<TaxProvider.TaxReverseLine> lines = DisputeTaxLines.lines(o.orderNo, keys, details, p).stream()
                    .map(l -> new TaxProvider.TaxReverseLine(l.lineRef(), l.taxable(), l.tax()))
                    .toList();
            if (lines.isEmpty()) {
                continue;
            }
            if (Boolean.TRUE.equals(o.taxEstimated) && !recalcCommitted(o.orderNo)) {
                log.warn(
                        "dispute tax reverse skipped for estimated-tax order, reconcile manually: order={} dispute={}",
                        o.orderNo,
                        e.disputeNo());
                continue;
            }
            tax.reverse(o.orderNo, e.disputeNo() + "-" + (i + 1), lines);
        }
    }

    private boolean recalcCommitted(String orderNo) {
        TaxRecalcRow r = recalc.selectOne(new QueryWrapper<TaxRecalcRow>().eq("order_no", orderNo));
        return r != null && "COMMITTED".equals(r.status);
    }

    static Map<String, DisputeSplit.Part> split(Money amount, List<TradeOrderRow> subs) {
        List<DisputeSplit.Share> shares = subs.stream()
                .map(o -> new DisputeSplit.Share(
                        o.orderNo,
                        Money.of(nz(o.payAmount), cur(o.currency)),
                        Money.of(nz(o.taxAmount).add(nz(o.regulatoryFeeAmount)), cur(o.currency))))
                .toList();
        if (shares.isEmpty() || shares.stream().allMatch(s -> s.paid().isZero())) {
            return Map.of();
        }
        return DisputeSplit.split(amount, shares).stream()
                .collect(Collectors.toMap(DisputeSplit.Part::key, Function.identity()));
    }

    private List<TradeOrderRow> paidOrders(String parentOrderNo) {
        if (parentOrderNo == null) {
            return List.of();
        }
        return orders.ordersOf(parentOrderNo).stream()
                .filter(o -> o.paidAt != null)
                .toList();
    }

    private static String currency(TradeOrderRow o) {
        return o.currency == null ? SiteContext.currencyCode() : o.currency;
    }

    private static Currency cur(String c) {
        return Currency.getInstance(c == null ? SiteContext.currencyCode() : c);
    }

    private static BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }
}
