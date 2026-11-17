package com.yuanyuan.payment.application;

import com.yuanyuan.channel.payment.api.ChannelPaymentApi;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelPaymentQueryResult;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.payment.infrastructure.PayOrderMapper;
import com.yuanyuan.payment.infrastructure.PayOrderRow;
import com.yuanyuan.payment.infrastructure.PayTransactionMapper;
import com.yuanyuan.payment.infrastructure.PayTransactionRow;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 收款成功后的渠道补充信息（切片 P，变更 iteration-4 #363、#366），在推进事务提交后、事务外执行一次渠道查询：
 *
 * <ul>
 *   <li>收款手续费：展开 latest_charge.balance_transaction 取 fee，写 FEE 流水（channel_ref = charge id，(provider, channel_ref, type) 唯一）并发
 *       PayFlowRecorded（账本借 CHANNEL_FEE）。查询失败或渠道未给手续费时不补，由日对账按渠道明细补写（AUTO_FIXED）
 *   <li>保存本次的卡：尝试带 setup_future_usage 时，按渠道返回的支付方式写 saved_payment_method（{@link SavedMethodService#saveFromPayment}）
 * </ul>
 * 失败只记日志，不影响支付结果。
 */
@Component
class PostPaymentService {

    private static final Logger log = LoggerFactory.getLogger(PostPaymentService.class);

    private final PaySupport s;
    private final PayTransactionMapper txns;
    private final PayOrderMapper orders;
    private final ChannelPaymentApi channels;
    private final SavedMethodService savedMethods;

    PostPaymentService(
            PaySupport s,
            PayTransactionMapper txns,
            PayOrderMapper orders,
            ChannelPaymentApi channels,
            SavedMethodService savedMethods) {
        this.s = s;
        this.txns = txns;
        this.orders = orders;
        this.channels = channels;
        this.savedMethods = savedMethods;
    }

    /** 收款成功（尝试已 SUCCEEDED 且事务已提交）后调用。 */
    void afterSucceeded(String txnNo) {
        PayTransactionRow t = txns.findByTxnNo(txnNo);
        // 内部“无需支付”（零元单）没有渠道：无手续费、无可保存的卡
        if (t == null
                || !"SUCCEEDED".equals(t.status)
                || t.channelPaymentId == null
                || CheckoutPaymentService.INTERNAL.equals(t.provider)) {
            return;
        }
        ChannelPaymentQueryResult q;
        try {
            q = channels.queryPayment(t.provider, t.channelPaymentId);
        } catch (BizException e) {
            log.warn("post-payment query {} failed ({}), fee left for reconciliation", txnNo, e.code());
            return;
        }
        recordFee(t, q);
        if (t.setupFutureUsage != null && t.savedMethodId == null) {
            savedMethods.saveFromPayment(t, q);
        }
    }

    private void recordFee(PayTransactionRow t, ChannelPaymentQueryResult q) {
        Money fee = q.fee();
        String charge = t.channelChargeId != null ? t.channelChargeId : q.channelChargeId();
        if (fee == null || fee.isZero() || charge == null) {
            return;
        }
        PayOrderRow o = orders.findByPayNo(t.payNo);
        s.tx(st -> s.recordFlow(
                "FEE",
                fee.isNegative() ? 1 : -1,
                fee.isNegative() ? fee.negate() : fee,
                t.provider,
                charge,
                q.balanceTxnId(),
                t.payNo,
                o == null ? null : o.parentOrderNo,
                t.txnNo,
                "PAY",
                t.payNo,
                DisputeProcessor.bizCode(o)));
    }
}
