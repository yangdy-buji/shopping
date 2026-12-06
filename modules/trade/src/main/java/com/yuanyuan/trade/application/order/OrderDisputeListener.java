package com.yuanyuan.trade.application.order;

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
import com.yuanyuan.trade.infrastructure.OrderDisputeMapper;
import com.yuanyuan.trade.infrastructure.TradeOrderRow;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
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
 *   <li>DisputeClosed：解除暂停；败诉或接受时按拒付金额用 pricing-core DisputeSplit 按子单剩余额（实付 − 已退、税 − 已退税）拆分，
 *       金额与税额回写台账（变更 #47 修订）。税务冲回（{@link DisputeTaxReverseListener}）、败诉取消（{@link DisputeLossCloser}）与结算冲回都读台账
 *   <li>EarlyFraudWarningReceived：子单待发货且未出库 → 发 OrderCancelRequested(EARLY_FRAUD_WARNING)，售后建系统单先拦截后退款；
 *       已出库 / 已发货、该子单已有进行中的拒付（钱已被扣回，退款会重复退钱）或进行中的售后 → 订单日志 EFW_MANUAL_REVIEW 并告警，由运营人工复核
 *       （退款仍只由售后发起；变更 iteration-4 #49）
 * </ul>
 * 税务冲回在单独的监听器里：渠道失败只让冲回重试，不挡住台账结案与解除暂停。
 */
@Component
class OrderDisputeListener {

    private static final Logger log = LoggerFactory.getLogger(OrderDisputeListener.class);

    private final ConsumedEventGuard guard;
    private final OrderLines orders;
    private final OrderDisputeMapper disputes;
    private final OrderCompletionService completion;
    private final OrderCancelService cancels;
    private final DisputeShares shares;
    private final Clock clock;

    OrderDisputeListener(
            ConsumedEventGuard guard,
            OrderLines orders,
            OrderDisputeMapper disputes,
            OrderCompletionService completion,
            OrderCancelService cancels,
            DisputeShares shares,
            Clock clock) {
        this.guard = guard;
        this.orders = orders;
        this.disputes = disputes;
        this.completion = completion;
        this.cancels = cancels;
        this.shares = shares;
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
        Map<String, DisputeSplit.Part> parts = loss ? shares.split(e.disputeNo(), e.amount(), subs) : Map.of();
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
        // 税务冲回由 DisputeTaxReverseListener 读台账完成：渠道失败不再挡住台账结案与解除暂停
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

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }
}
