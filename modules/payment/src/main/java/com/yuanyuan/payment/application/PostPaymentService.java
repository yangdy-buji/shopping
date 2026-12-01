package com.yuanyuan.payment.application;

import com.yuanyuan.channel.payment.api.ChannelPaymentApi;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelCardChecks;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelPaymentQueryResult;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.payment.api.PaymentMethodType;
import com.yuanyuan.payment.domain.CardCheckRules;
import com.yuanyuan.payment.infrastructure.PayOrderMapper;
import com.yuanyuan.payment.infrastructure.PayOrderRow;
import com.yuanyuan.payment.infrastructure.PayTransactionMapper;
import com.yuanyuan.payment.infrastructure.PayTransactionRow;
import java.util.Set;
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
 *   <li>卡校验结果（AVS / CVC / 3DS，变更 iteration-5 #805）：同一次查询的 latest_charge / capture 里取，按 {@link CardCheckRules} 合并写入
 *       pay_transaction；失败尝试由渠道失败事件触发 {@link #afterFailed}（只对卡类，买家同步确认不等这次查询）
 * </ul>
 * 失败只记日志，不影响支付结果。
 */
@Component
class PostPaymentService {

    private static final Logger log = LoggerFactory.getLogger(PostPaymentService.class);
    /** 有卡校验结果的支付方式（Apple Pay / Google Pay 走卡网络）。 */
    static final Set<String> CARD_METHODS = Set.of(
            PaymentMethodType.CARD.name(), PaymentMethodType.APPLE_PAY.name(), PaymentMethodType.GOOGLE_PAY.name());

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
        recordCardChecks(t, q);
        if (t.setupFutureUsage != null && t.savedMethodId == null) {
            savedMethods.saveFromPayment(t, q);
        }
    }

    /**
     * 渠道失败事件（payment_failed，webhook 或补拉）处理后调用：查一次渠道，记下失败扣款的卡校验结果（有就存）。只对卡类、未成功的尝试；
     * 在事件处理路径而不是买家同步确认路径上执行，不增加确认请求的耗时。
     */
    void afterFailed(String txnNo) {
        PayTransactionRow t = failedCardTxn(txnNo);
        if (t == null) {
            return;
        }
        try {
            recordCardChecks(t, channels.queryPayment(t.provider, t.channelPaymentId));
        } catch (BizException e) {
            log.warn("card checks query {} failed ({}), skipped", txnNo, e.code());
        }
    }

    /** 已有渠道查询结果的失败（兜底查询、关单查询、同步确认后的查询）：直接记下，不再查渠道。 */
    void afterFailed(String txnNo, ChannelPaymentQueryResult q) {
        PayTransactionRow t = failedCardTxn(txnNo);
        if (t != null && q != null) {
            recordCardChecks(t, q);
        }
    }

    private PayTransactionRow failedCardTxn(String txnNo) {
        PayTransactionRow t = txns.findByTxnNo(txnNo);
        if (t == null
                || "SUCCEEDED".equals(t.status)
                || t.channelPaymentId == null
                || !CARD_METHODS.contains(t.method)
                || CheckoutPaymentService.INTERNAL.equals(t.provider)) {
            return null;
        }
        return t;
    }

    /** 合并写入卡校验结果；渠道没给时不写。并发写入冲突（影响 0 行）放弃，下一次写入再合并；写库失败只记日志。 */
    void recordCardChecks(PayTransactionRow t, ChannelPaymentQueryResult q) {
        CardCheckRules.Values incoming = values(q.cardChecks(), q.channelChargeId());
        if (incoming == null) {
            return;
        }
        CardCheckRules.Values merged = CardCheckRules.merge(current(t), incoming);
        if (merged == null) {
            return;
        }
        try {
            if (txns.writeCardChecks(t.txnNo, merged, t.cardChecksAt, s.nowUtc()) == 0) {
                log.info("card checks for {} changed concurrently, skipped", t.txnNo);
            }
        } catch (RuntimeException e) {
            // 不影响同一次查询里的保存卡等后续步骤
            log.warn("card checks for {} not recorded: {}", t.txnNo, e.toString());
        }
    }

    static CardCheckRules.Values values(ChannelCardChecks c, String charge) {
        if (c == null) {
            return null;
        }
        CardCheckRules.Values v = new CardCheckRules.Values(
                charge,
                c.avs(),
                c.addressLine(),
                c.postalCode(),
                c.avsRaw(),
                c.cvc(),
                c.cvcRaw(),
                c.threeDs(),
                c.liabilityShift(),
                c.threeDsVersion(),
                c.threeDsRaw(),
                c.riskLevel(),
                c.riskScore());
        return v.isEmpty() ? null : v;
    }

    static CardCheckRules.Values current(PayTransactionRow t) {
        if (t.cardChecksAt == null) {
            return null;
        }
        return new CardCheckRules.Values(
                t.cardChecksCharge,
                t.avsCheck,
                t.avsLine1Check,
                t.avsPostalCheck,
                t.avsRaw,
                t.cvcCheck,
                t.cvcRaw,
                t.threeDsResult,
                t.threeDsLiabilityShift,
                t.threeDsVersion,
                t.threeDsRaw,
                t.channelRiskLevel,
                t.channelRiskScore);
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
