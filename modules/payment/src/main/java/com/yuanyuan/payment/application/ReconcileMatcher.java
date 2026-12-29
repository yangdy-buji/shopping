package com.yuanyuan.payment.application;

import com.yuanyuan.channel.payment.api.ChannelPaymentApi;
import com.yuanyuan.common.BizException;
import com.yuanyuan.payment.domain.PaymentMappings;
import com.yuanyuan.payment.infrastructure.PayOrderMapper;
import com.yuanyuan.payment.infrastructure.PayOrderRow;
import com.yuanyuan.payment.infrastructure.PayTransactionMapper;
import com.yuanyuan.payment.infrastructure.PayTransactionRow;
import com.yuanyuan.payment.infrastructure.ReconcileMapper;
import com.yuanyuan.payment.infrastructure.ReconcileMapper.BatchRow;
import com.yuanyuan.payment.infrastructure.ReconcileMapper.LineRow;
import com.yuanyuan.payment.infrastructure.RefundMapper;
import com.yuanyuan.payment.infrastructure.RefundRows.PayFlowRow;
import com.yuanyuan.payment.infrastructure.RefundRows.RefundAttemptRow;
import java.math.BigDecimal;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** 对账逐行匹配：渠道明细 ↔ 本地流水，缺流水时自动补单（支付状态推进、退款查询、补写手续费 / 提现流水）（从 {@link ReconcileService} 拆出，iteration-5 #891）。 */
@Component
class ReconcileMatcher {

    private static final Logger log = LoggerFactory.getLogger(ReconcileMatcher.class);

    private final PaySupport s;
    private final ReconcileMapper rec;
    private final PayTransactionMapper txns;
    private final PayOrderMapper orders;
    private final RefundMapper refunds;
    private final ChannelPaymentApi channels;
    private final PaymentResultProcessor results;
    private final RefundEngine refundEngine;
    private final ReconcileDiffs diffs;

    ReconcileMatcher(
            PaySupport s,
            ReconcileMapper rec,
            PayTransactionMapper txns,
            PayOrderMapper orders,
            RefundMapper refunds,
            ChannelPaymentApi channels,
            PaymentResultProcessor results,
            RefundEngine refundEngine,
            ReconcileDiffs diffs) {
        this.s = s;
        this.rec = rec;
        this.txns = txns;
        this.orders = orders;
        this.refunds = refunds;
        this.channels = channels;
        this.results = results;
        this.refundEngine = refundEngine;
        this.diffs = diffs;
    }

    void match(BatchRow batch, LineRow l, String paymentIntent, ReconcileService.Tally tally, Set<String> matched) {
        switch (l.type) {
            case "CHARGE" -> {
                PayFlowRow f = rec.findFlow(l.provider, l.channelRef, "COLLECT");
                boolean fixed = false;
                if (f == null && refreshPayment(l, paymentIntent)) {
                    f = rec.findFlow(l.provider, l.channelRef, "COLLECT");
                    fixed = f != null;
                }
                compare(batch, l, "COLLECT", f, ReconcileService.abs(l.grossAmount), fixed, tally, matched);
                fee(batch, l, l.channelRef, tally, matched, true);
            }
            case "REFUND" -> {
                PayFlowRow f = rec.findFlow(l.provider, l.channelRef, "REFUND");
                boolean fixed = false;
                if (f == null && refreshRefund(l.channelRef)) {
                    f = rec.findFlow(l.provider, l.channelRef, "REFUND");
                    fixed = f != null;
                }
                compare(batch, l, "REFUND", f, ReconcileService.abs(l.grossAmount), fixed, tally, matched);
                fee(batch, l, l.channelRef, tally, matched, true);
            }
            case "DISPUTE" -> {
                String type = l.grossAmount.signum() >= 0 ? "DISPUTE_REVERSAL" : "DISPUTE";
                compare(
                        batch,
                        l,
                        type,
                        rec.findFlow(l.provider, l.channelRef, type),
                        ReconcileService.abs(l.grossAmount),
                        false,
                        tally,
                        matched);
                // 拒付费按余额交易 ID 记（变更 iteration-4 #44），不自动补写：拒付事件补拉后由拒付处理器写入
                fee(batch, l, l.balanceTxnId, tally, matched, false);
            }
            case "SELLER_TRANSFER" ->
                // 转给商家与撤回（iteration-5 #1068）：流水只在我方转账成功时写，渠道有而我方没有的要人工核对
                compare(
                        batch,
                        l,
                        "SELLER_TRANSFER",
                        rec.findFlow(l.provider, l.channelRef, "SELLER_TRANSFER"),
                        ReconcileService.abs(l.grossAmount),
                        false,
                        tally,
                        matched);
            case "PAYOUT" -> payout(l, matched);
            default -> {
                diffs.diff(
                        batch,
                        l.channelRef,
                        l.balanceTxnId,
                        "ADJUSTMENT",
                        "CHANNEL_ONLY",
                        l.grossAmount,
                        null,
                        null,
                        l.currency,
                        "OPEN",
                        l.category,
                        tally);
                s.tx(st -> rec.markLine(l.id, "DIFF"));
            }
        }
    }

    /** 比对一条主流水；我方缺 → 待次日复核，金额不符 → 待处理。 */
    private void compare(
            BatchRow batch,
            LineRow l,
            String flowType,
            PayFlowRow f,
            BigDecimal channelAmount,
            boolean fixed,
            ReconcileService.Tally tally,
            Set<String> matched) {
        if (f == null) {
            diffs.diff(
                    batch,
                    l.channelRef,
                    l.balanceTxnId,
                    flowType,
                    "CHANNEL_ONLY",
                    channelAmount,
                    null,
                    null,
                    l.currency,
                    "PENDING_NEXT_DAY",
                    null,
                    tally);
            s.tx(st -> rec.markLine(l.id, "DIFF"));
            return;
        }
        if (f.amount.compareTo(channelAmount) != 0 || !f.currency.equals(l.currency)) {
            diffs.diff(
                    batch,
                    l.channelRef,
                    l.balanceTxnId,
                    flowType,
                    "AMOUNT_MISMATCH",
                    channelAmount,
                    f.amount,
                    f.flowNo,
                    l.currency,
                    "OPEN",
                    null,
                    tally);
            matched.add(f.flowNo);
            s.tx(st -> rec.markLine(l.id, "DIFF"));
            return;
        }
        matched.add(f.flowNo);
        s.tx(st -> {
            rec.markReconciled(f.flowNo);
            rec.markLine(l.id, fixed ? "AUTO_FIXED" : "MATCHED");
            return null;
        });
        if (fixed) {
            diffs.diff(
                    batch,
                    l.channelRef,
                    l.balanceTxnId,
                    flowType,
                    "CHANNEL_ONLY",
                    channelAmount,
                    f.amount,
                    f.flowNo,
                    l.currency,
                    "AUTO_FIXED",
                    "missed channel event replayed",
                    tally);
        }
    }

    /** 手续费：渠道明细 fee ≠ 0 时比对 FEE 流水；收款 / 退款的手续费我方缺失时按渠道明细补写（AUTO_FIXED）。 */
    private void fee(
            BatchRow batch,
            LineRow l,
            String ref,
            ReconcileService.Tally tally,
            Set<String> matched,
            boolean autoRecord) {
        if (l.feeAmount == null || l.feeAmount.signum() == 0) {
            return;
        }
        BigDecimal amount = l.feeAmount.abs();
        PayFlowRow f = rec.findFlow(l.provider, ref, "FEE");
        if (f == null && autoRecord && recordFee(l, ref)) {
            PayFlowRow written = rec.findFlow(l.provider, ref, "FEE");
            if (written != null) {
                matched.add(written.flowNo);
                s.tx(st -> rec.markReconciled(written.flowNo));
                diffs.diff(
                        batch,
                        ref,
                        l.balanceTxnId,
                        "FEE",
                        "CHANNEL_ONLY",
                        amount,
                        amount,
                        written.flowNo,
                        l.currency,
                        "AUTO_FIXED",
                        "fee recorded from settlement",
                        tally);
                return;
            }
        }
        if (f == null) {
            diffs.diff(
                    batch,
                    ref,
                    l.balanceTxnId,
                    "FEE",
                    "CHANNEL_ONLY",
                    amount,
                    null,
                    null,
                    l.currency,
                    "PENDING_NEXT_DAY",
                    null,
                    tally);
            return;
        }
        matched.add(f.flowNo);
        if (f.amount.compareTo(amount) != 0) {
            diffs.diff(
                    batch,
                    ref,
                    l.balanceTxnId,
                    "FEE",
                    "FEE_MISMATCH",
                    amount,
                    f.amount,
                    f.flowNo,
                    l.currency,
                    "OPEN",
                    null,
                    tally);
            return;
        }
        s.tx(st -> rec.markReconciled(f.flowNo));
    }

    /** 按渠道明细补写收款 / 退款手续费（找不到所属支付尝试时不补，留差异）。 */
    private boolean recordFee(LineRow l, String ref) {
        PayTransactionRow t = "CHARGE".equals(l.type) ? txns.findByCharge(l.provider, ref) : txnOfRefund(ref);
        if (t == null) {
            return false;
        }
        PayOrderRow o = orders.findByPayNo(t.payNo);
        int direction = l.feeAmount.signum() > 0 ? -1 : 1;
        return Boolean.TRUE.equals(s.tx(st -> s.recordFlow(
                "FEE",
                direction,
                PaymentMappings.money(l.feeAmount.abs(), l.currency),
                l.provider,
                ref,
                l.balanceTxnId,
                t.payNo,
                o == null ? null : o.parentOrderNo,
                t.txnNo,
                "PAY",
                t.payNo,
                DisputeProcessor.bizCode(o))));
    }

    private PayTransactionRow txnOfRefund(String channelRefundId) {
        RefundAttemptRow a = refunds.findAttemptByChannelRefund(channelRefundId);
        if (a == null) {
            return null;
        }
        var r = refunds.findByRefundNo(a.refundNo);
        return r == null ? null : txns.findByTxnNo(r.txnNo);
    }

    /** 提现：本地不另记，按渠道明细写 PAYOUT 流水（幂等）后即对平。 */
    private void payout(LineRow l, Set<String> matched) {
        PayFlowRow f = rec.findFlow(l.provider, l.channelRef, "PAYOUT");
        if (f == null) {
            int direction = l.grossAmount.signum() < 0 ? -1 : 1;
            s.tx(st -> s.recordFlow(
                    "PAYOUT",
                    direction,
                    PaymentMappings.money(l.grossAmount.abs(), l.currency),
                    l.provider,
                    l.channelRef,
                    l.balanceTxnId,
                    null,
                    null,
                    l.channelRef,
                    "PAYOUT",
                    l.channelRef,
                    ""));
            f = rec.findFlow(l.provider, l.channelRef, "PAYOUT");
        }
        if (f != null) {
            String flowNo = f.flowNo;
            matched.add(flowNo);
            s.tx(st -> {
                rec.markReconciled(flowNo);
                rec.markLine(l.id, "MATCHED");
                return null;
            });
        }
    }

    /** 漏处理的支付事件：按 charge 或 PaymentIntent 找到尝试后查渠道并推进（写 COLLECT 流水）。 */
    private boolean refreshPayment(LineRow l, String paymentIntent) {
        PayTransactionRow t = txns.findByCharge(l.provider, l.channelRef);
        if (t == null && paymentIntent != null) {
            t = txns.findByChannelPayment(l.provider, paymentIntent);
        }
        if (t == null || t.channelPaymentId == null) {
            return false;
        }
        try {
            results.apply(t.txnNo, channels.queryPayment(t.provider, t.channelPaymentId));
            return true;
        } catch (BizException e) {
            log.warn("reconcile refresh payment {} failed: {}", t.txnNo, e.code());
            return false;
        }
    }

    /** 漏处理的退款事件：按渠道退款 ID 找到尝试后查询推进（写 REFUND 流水）。 */
    private boolean refreshRefund(String channelRefundId) {
        RefundAttemptRow a = refunds.findAttemptByChannelRefund(channelRefundId);
        if (a == null) {
            return false;
        }
        try {
            refundEngine.query(a.attemptNo);
            return true;
        } catch (BizException e) {
            log.warn("reconcile refresh refund {} failed: {}", a.attemptNo, e.code());
            return false;
        }
    }
}
