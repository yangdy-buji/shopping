package com.yuanyuan.payment.application;

import com.yuanyuan.channel.payment.api.ChannelPaymentApi;
import com.yuanyuan.channel.payment.api.ChannelPaymentError;
import com.yuanyuan.common.BizException;
import com.yuanyuan.payment.api.PaymentError;
import com.yuanyuan.payment.infrastructure.PayOrderMapper;
import com.yuanyuan.payment.infrastructure.PayOrderRow;
import com.yuanyuan.payment.infrastructure.PayTransactionMapper;
import com.yuanyuan.payment.infrastructure.PayTransactionRow;
import java.math.BigDecimal;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** 支付尝试的公共操作（收银台各步骤共用）：取单校验归属、按渠道状态刷新、记收款连接、可复用判定与渠道错误转换。 */
@Component
class PaymentAttempts {

    private static final Logger log = LoggerFactory.getLogger(PaymentAttempts.class);

    private final PayOrderMapper orders;
    private final PayTransactionMapper txns;
    private final ChannelPaymentApi channels;
    private final PaymentResultProcessor results;

    PaymentAttempts(
            PayOrderMapper orders,
            PayTransactionMapper txns,
            ChannelPaymentApi channels,
            PaymentResultProcessor results) {
        this.orders = orders;
        this.txns = txns;
        this.channels = channels;
        this.results = results;
    }

    /** 记下渠道调用选中的收款连接（平台 SPI 计划 M5；旧实现不返回连接，为空时不写）。 */
    void recordConnection(String txnNo, String connectionId) {
        if (connectionId != null && !connectionId.isBlank()) {
            txns.recordConnection(txnNo, connectionId);
        }
    }

    static boolean reusable(PayTransactionRow t, BigDecimal amount) {
        boolean statusOk =
                "CREATED".equals(t.status) || "FAILED".equals(t.status) && !"RISK_BLOCKED".equals(t.failCode);
        return statusOk
                && CheckoutPaymentService.STRIPE.equals(t.provider)
                && t.channelPaymentId != null
                && t.amount.compareTo(amount) == 0;
    }

    /** 渠道前端动作的类型名（与 payment api 的 FrontAction.type 同名；Stripe 为 CLIENT_SECRET）。 */
    static String actionType(com.yuanyuan.channel.payment.api.ChannelPaymentApi.FrontAction fa) {
        return fa == null || fa.type() == null ? "CLIENT_SECRET" : fa.type().name();
    }

    /** 按渠道最新状态推进（失败时不影响主流程）。 */
    void refresh(PayTransactionRow t) {
        if (t == null || t.channelPaymentId == null) {
            return;
        }
        try {
            results.apply(t.txnNo, channels.queryPayment(t.provider, t.channelPaymentId));
        } catch (BizException e) {
            log.warn("query payment {} failed: {}", t.txnNo, e.code());
        }
    }

    PayOrderRow ownedOrder(String payNo, long userId) {
        PayOrderRow o = payNo == null ? null : orders.findByPayNo(payNo);
        if (o == null || o.userId != userId) {
            throw new BizException(PaymentError.PAY_ORDER_NOT_FOUND);
        }
        if ("CLOSED".equals(o.status)) {
            throw new BizException(PaymentError.PAY_ORDER_CLOSED);
        }
        if ("PAID".equals(o.status)) {
            throw new BizException(PaymentError.PAY_ALREADY_PAID);
        }
        return o;
    }

    PayTransactionRow txnOf(PayOrderRow order, String txnNo) {
        PayTransactionRow t = txnNo == null ? null : txns.findByTxnNo(txnNo);
        if (t == null || !t.payNo.equals(order.payNo)) {
            throw new BizException(PaymentError.PAY_ORDER_NOT_FOUND);
        }
        return t;
    }

    static BizException channelError(BizException e) {
        if (ChannelPaymentError.CHANNEL_PAYMENT_TOKEN_INVALID.code().equals(e.code())) {
            return new BizException(PaymentError.PAY_TOKEN_INVALID);
        }
        if (ChannelPaymentError.CHANNEL_PAYMENT_STATE.code().equals(e.code())) {
            return new BizException(PaymentError.PAY_IN_PROGRESS);
        }
        return new BizException(PaymentError.PAY_CHANNEL_UNAVAILABLE);
    }
}
