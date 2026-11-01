package com.yuanyuan.payment.application;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.event.ConsumedEventGuard;
import com.yuanyuan.events.trade.OrderClosed;
import com.yuanyuan.events.trade.PaidAfterClosed;
import com.yuanyuan.payment.api.RefundBizType;
import com.yuanyuan.payment.domain.PaymentMappings;
import com.yuanyuan.payment.infrastructure.PayOrderMapper;
import com.yuanyuan.payment.infrastructure.PayOrderRow;
import com.yuanyuan.payment.infrastructure.PayTransactionMapper;
import com.yuanyuan.payment.infrastructure.PayTransactionRow;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

/**
 * 订阅交易事件（支付“订阅的事件”）：
 *
 * <ul>
 *   <li>OrderClosed：兜底——支付单若仍为 WAIT_PAY（正常已由 tryClose 关闭），提交后执行 tryClose（取消未终结尝试并关闭）
 *   <li>PaidAfterClosed：对该笔交易自动全额退款（biz_type = PAID_AFTER_CLOSED，biz_no = txnNo）；与支付侧关单后到账的自动退款
 *       共用 (biz_type, biz_no) 唯一键，两条路径只退一次
 * </ul>
 */
@Component
class TradeEventListener {

    private static final Logger log = LoggerFactory.getLogger(TradeEventListener.class);

    private final ConsumedEventGuard guard;
    private final PaySupport s;
    private final PayOrderMapper orders;
    private final PayTransactionMapper txns;
    private final PayCloseService close;
    private final RefundEngine refunds;

    TradeEventListener(
            ConsumedEventGuard guard,
            PaySupport s,
            PayOrderMapper orders,
            PayTransactionMapper txns,
            PayCloseService close,
            RefundEngine refunds) {
        this.guard = guard;
        this.s = s;
        this.orders = orders;
        this.txns = txns;
        this.close = close;
        this.refunds = refunds;
    }

    @ApplicationModuleListener
    void on(OrderClosed e) {
        if (!guard.firstTime(e.eventId(), "payment.orderClosedFallback")) {
            return;
        }
        PayOrderRow o = orders.findByParent(e.parentOrderNo());
        if (o != null && "WAIT_PAY".equals(o.status)) {
            log.warn("pay order {} still WAIT_PAY after OrderClosed, fallback tryClose", o.payNo);
            s.afterCommit("fallback tryClose " + o.payNo, () -> close.tryClose(e.parentOrderNo(), "ORDER_CLOSED"));
        }
    }

    @ApplicationModuleListener
    void on(PaidAfterClosed e) {
        if (!guard.firstTime(e.eventId(), "payment.paidAfterClosedRefund")) {
            return;
        }
        PayTransactionRow t = e.txnNo() == null ? null : txns.findByTxnNo(e.txnNo());
        if (t == null || !"SUCCEEDED".equals(t.status)) {
            log.error("PaidAfterClosed for unknown or unpaid txn {}", e.txnNo());
            return;
        }
        Money full = PaymentMappings.money(t.amount, t.currency);
        RefundEngine.Created c =
                refunds.create(RefundBizType.PAID_AFTER_CLOSED, t.txnNo, t.payNo, t.txnNo, full, "PAID_AFTER_CLOSED");
        if (c.attemptNo() != null) {
            s.afterCommit("refund " + c.attemptNo(), () -> refunds.submit(c.attemptNo()));
        }
    }
}
