package com.yuanyuan.trade.application.checkout;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.paytoken.PayableToken;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.payment.api.PaymentApi;
import com.yuanyuan.payment.api.TxnStatus;
import com.yuanyuan.trade.api.CheckoutApi.SubmitOrderView;
import com.yuanyuan.trade.api.CheckoutApi.SubmitResultView;
import com.yuanyuan.trade.api.TradeError;
import com.yuanyuan.trade.application.order.OrderLines;
import com.yuanyuan.trade.domain.PayStatus;
import com.yuanyuan.trade.infrastructure.ParentOrderRow;
import com.yuanyuan.trade.infrastructure.TradeSqlMapper;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.springframework.stereotype.Service;

/** 提交结果：同一 submitToken 重复提交的首次结果、前端超时后的轮询查询。只读。 */
@Service
class SubmitResultQuery {

    private final CheckoutStore store;
    private final OrderLines orders;
    private final TradeSqlMapper sql;
    private final PaymentApi payment;
    private final Clock clock;
    private final CheckoutPayments payments;

    SubmitResultQuery(
            CheckoutStore store,
            OrderLines orders,
            TradeSqlMapper sql,
            PaymentApi payment,
            Clock clock,
            CheckoutPayments payments) {
        this.store = store;
        this.orders = orders;
        this.sql = sql;
        this.payment = payment;
        this.clock = clock;
        this.payments = payments;
    }

    /** 提交结果查询（前端提交超时后轮询）：已落单 CREATED、处理中 PROCESSING、否则按废单记录返回 ABORTED 与原因。 */
    public SubmitResultView getSubmitResult(long userId, String submitToken) {
        ParentOrderRow p = orders.parentByToken(submitToken);
        if (p != null) {
            if (p.userId != userId) {
                throw new BizException(TradeError.TRADE_ORDER_NOT_FOUND);
            }
            return new SubmitResultView("CREATED", p.parentOrderNo, replay(p), null);
        }
        if (store.processing(submitToken)) {
            return new SubmitResultView("PROCESSING", null, null, null);
        }
        String reason = sql.abortReason(submitToken, userId);
        return new SubmitResultView("ABORTED", null, null, reason == null ? "NOT_SUBMITTED" : reason);
    }

    /**
     * 同一 submitToken 的重复提交：返回首次结果，支付状态取支付模块当前状态。
     * 仍待支付且未过期时重新签发 PayableToken，前端可直接继续支付；已关闭返回 FAILED（ORDER_CLOSED）。
     */
    SubmitOrderView replay(ParentOrderRow p) {
        List<String> orderNos =
                orders.ordersOf(p.parentOrderNo).stream().map(o -> o.orderNo).toList();
        Money amount = Money.of(p.totalPayAmount, SiteContext.currency());
        Instant deadline = p.payDeadline.toInstant(ZoneOffset.UTC);
        String status;
        String failReason = null;
        String payNo = p.payNo;
        if (PayStatus.PAID.is(p.payStatus)) {
            status = "SUCCEEDED";
        } else if (PayStatus.CLOSED.is(p.payStatus)) {
            status = "FAILED";
            failReason = "ORDER_CLOSED";
        } else {
            status = "FAILED";
            try {
                PaymentApi.PayOrderView v = payment.queryByParentOrder(p.parentOrderNo);
                payNo = v.payNo();
                if (v.status() == com.yuanyuan.payment.api.PayOrderStatus.PAID) {
                    status = "SUCCEEDED";
                } else if (v.transactions() != null && !v.transactions().isEmpty()) {
                    PaymentApi.TxnView last = v.transactions().getLast();
                    status = last.status() == TxnStatus.SUCCEEDED
                            ? "SUCCEEDED"
                            : last.status().isFinal() ? "FAILED" : "PROCESSING";
                    failReason =
                            last.failReason() == null ? null : last.failReason().name();
                }
            } catch (BizException e) {
                failReason = e.code();
            }
        }
        PayableToken token = PayStatus.UNPAID.is(p.payStatus) && clock.instant().isBefore(deadline)
                ? payments.issue(p.parentOrderNo, p.userId, amount, deadline)
                : null;
        return new SubmitOrderView(p.parentOrderNo, orderNos, amount, deadline, token, payNo, status, null, failReason);
    }
}
