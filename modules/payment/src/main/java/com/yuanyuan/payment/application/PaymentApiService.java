package com.yuanyuan.payment.application;

import com.yuanyuan.channel.payment.api.ChannelPaymentApi;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.payment.api.CloseOutcome;
import com.yuanyuan.payment.api.PayOrderStatus;
import com.yuanyuan.payment.api.PaymentApi;
import com.yuanyuan.payment.api.PaymentError;
import com.yuanyuan.payment.api.PaymentMethodType;
import com.yuanyuan.payment.api.RefundBizType;
import com.yuanyuan.payment.api.RefundMethod;
import com.yuanyuan.payment.api.RefundStatus;
import com.yuanyuan.payment.api.TxnStatus;
import com.yuanyuan.payment.domain.PaymentMappings;
import com.yuanyuan.payment.infrastructure.PayOrderMapper;
import com.yuanyuan.payment.infrastructure.PayOrderRow;
import com.yuanyuan.payment.infrastructure.PayRedis;
import com.yuanyuan.payment.infrastructure.PayTransactionMapper;
import com.yuanyuan.payment.infrastructure.PayTransactionRow;
import com.yuanyuan.payment.infrastructure.RefundMapper;
import com.yuanyuan.payment.infrastructure.RefundRows.RefundOrderRow;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/** PaymentApi 实现（支付“服务接口”）：收银台委托 CheckoutPaymentService（发起与零元单）、PaymentMethodPreparer（准备）、PaymentConfirmer（确认），关单委托 PayCloseService，退款委托 RefundEngine。 */
@Service
class PaymentApiService implements PaymentApi {

    private final CheckoutPaymentService checkout;
    private final PaymentMethodPreparer preparer;
    private final PaymentConfirmer confirmer;
    private final PayCloseService close;
    private final RefundEngine refunds;
    private final PaySupport s;
    private final PayOrderMapper orders;
    private final PayTransactionMapper txns;
    private final RefundMapper refundMapper;
    private final ChannelRouter router;
    private final ChannelPaymentApi channels;
    private final PaymentCompensation compensation;
    private final PayRedis redis;
    /** 主动查单节流：同一尝试每 3 秒最多向渠道查一次（结果页轮询间隔 2 秒左右）。 */
    static final java.time.Duration SYNC_THROTTLE = java.time.Duration.ofSeconds(3);

    private static final Logger log = LoggerFactory.getLogger(PaymentApiService.class);

    PaymentApiService(
            CheckoutPaymentService checkout,
            PaymentMethodPreparer preparer,
            PaymentConfirmer confirmer,
            PayCloseService close,
            RefundEngine refunds,
            PaySupport s,
            PayOrderMapper orders,
            PayTransactionMapper txns,
            RefundMapper refundMapper,
            ChannelRouter router,
            ChannelPaymentApi channels,
            PaymentCompensation compensation,
            PayRedis redis) {
        this.compensation = compensation;
        this.redis = redis;
        this.router = router;
        this.channels = channels;
        this.checkout = checkout;
        this.preparer = preparer;
        this.confirmer = confirmer;
        this.close = close;
        this.refunds = refunds;
        this.s = s;
        this.orders = orders;
        this.txns = txns;
        this.refundMapper = refundMapper;
    }

    @Override
    public PaymentStartView startPayment(StartPaymentCommand cmd) {
        return checkout.start(cmd, List.of());
    }

    @Override
    public PaymentStartView startPayment(StartPaymentCommand cmd, List<SellerShare> shares) {
        return checkout.start(cmd, shares);
    }

    @Override
    public PaymentStartView settleWithoutCharge(SettleZeroCommand cmd) {
        return checkout.settleWithoutCharge(cmd);
    }

    @Override
    public WalletOrderStartView createWalletOrder(CreateWalletOrderCommand cmd) {
        return preparer.createWalletOrder(cmd);
    }

    @Override
    public List<PaymentOptionView> paymentOptions(long userId, Money amount) {
        return paymentOptions(userId, amount, false);
    }

    @Override
    public List<PaymentOptionView> paymentOptions(long userId, Money amount, boolean marketplace) {
        return router.options(amount, userId, marketplace).stream()
                .map(o -> new PaymentOptionView(o.method(), o.provider(), clientConfig(o.provider())))
                .toList();
    }

    private java.util.Map<String, String> clientConfig(String provider) {
        try {
            return channels.clientConfig(provider);
        } catch (RuntimeException e) {
            log.warn("client config for {} unavailable: {}", provider, e.toString());
            return java.util.Map.of();
        }
    }

    @Override
    public PaymentMethodPreviewView preparePaymentMethod(PreparePaymentMethodCommand cmd) {
        return preparer.prepare(cmd);
    }

    @Override
    public PaymentConfirmView confirmPayment(ConfirmPaymentCommand cmd) {
        return confirmer.confirm(cmd);
    }

    @Override
    public PayOrderView syncByParentOrder(String parentOrderNo) {
        PayOrderRow o = parentOrderNo == null ? null : orders.findByParent(parentOrderNo);
        if (o != null && "WAIT_PAY".equals(o.status)) {
            List<PayTransactionRow> all = txns.listByPayNo(o.payNo);
            PayTransactionRow last = all.isEmpty() ? null : all.getLast();
            if (last != null
                    && PaymentCompensation.awaitsBuyerOnFrontAction(last)
                    && redis.tryLock("sync:" + last.txnNo, SYNC_THROTTLE) != null) {
                try {
                    compensation.queryOne(last);
                } catch (RuntimeException e) {
                    log.info("payment sync for {} skipped: {}", last.txnNo, e.toString());
                }
            }
        }
        return queryByParentOrder(parentOrderNo);
    }

    @Override
    public java.util.Optional<String> parentOrderNoOfTxn(String txnNo) {
        PayTransactionRow t = txnNo == null ? null : txns.findByTxnNo(txnNo);
        PayOrderRow o = t == null ? null : orders.findByPayNo(t.payNo);
        return o == null ? java.util.Optional.empty() : java.util.Optional.of(o.parentOrderNo);
    }

    @Override
    public PayOrderView queryByParentOrder(String parentOrderNo) {
        PayOrderRow o = parentOrderNo == null ? null : orders.findByParent(parentOrderNo);
        if (o == null || o.userId == 0L) {
            throw new BizException(PaymentError.PAY_ORDER_NOT_FOUND);
        }
        List<TxnView> list = txns.listByPayNo(o.payNo).stream()
                .map(PaymentApiService::txnView)
                .toList();
        return new PayOrderView(
                o.payNo,
                o.parentOrderNo,
                PayOrderStatus.valueOf(o.status),
                PaymentMappings.money(o.amount, o.currency),
                PaymentMappings.money(o.paidAmount, o.currency),
                PaymentMappings.money(o.refundedAmount, o.currency),
                o.paidTxnNo,
                PaymentMappings.instant(o.paidAt),
                PaymentMappings.instant(o.expireAt),
                list);
    }

    static TxnView txnView(PayTransactionRow t) {
        return new TxnView(
                t.txnNo,
                t.provider,
                PaymentMethodType.valueOf(t.method),
                TxnStatus.valueOf(t.status),
                t.cardBrand,
                t.cardLast4,
                PaymentMappings.money(t.refundedAmount, t.currency),
                "FAILED".equals(t.status) ? PaymentMappings.failReason(t.failCode) : null,
                PaymentMappings.instant(t.createdAt));
    }

    @Override
    public boolean refundOnHold(String payNo) {
        return payNo != null && txns.countRefundHoldByPay(payNo) > 0;
    }

    @Override
    public CloseOutcome tryClose(String parentOrderNo, String reason) {
        return close.tryClose(parentOrderNo, reason);
    }

    @Override
    public CloseOutcome tryClose(String parentOrderNo, String reason, String bizCode) {
        return close.tryClose(parentOrderNo, reason, bizCode);
    }

    @Override
    public RefundView refund(RefundRequestCommand cmd) {
        if (cmd.bizType() == null || cmd.bizNo() == null || cmd.bizNo().isBlank()) {
            throw new BizException(PaymentError.PAY_REFUND_NOT_FOUND);
        }
        PayOrderRow o = cmd.payNo() == null ? null : orders.findByPayNo(cmd.payNo());
        if (o == null) {
            throw new BizException(PaymentError.PAY_ORDER_NOT_FOUND);
        }
        String txnNo = cmd.txnNo() != null ? cmd.txnNo() : o.paidTxnNo;
        if (txnNo == null) {
            throw new BizException(PaymentError.PAY_REFUND_EXCEEDED);
        }
        RefundEngine.Created c = s.tx(st ->
                refunds.create(cmd.bizType(), cmd.bizNo(), o.payNo, txnNo, cmd.amount(), cmd.reason(), cmd.orderNo()));
        submitOutsideTx(c.attemptNo());
        return queryRefund(c.refund().refundNo);
    }

    @Override
    public RefundView retryRefund(String refundNo, long operatorId) {
        String attemptNo = s.tx(st -> refunds.reopen(refundNo, operatorId));
        submitOutsideTx(attemptNo);
        return queryRefund(refundNo);
    }

    /**
     * 渠道请求不放在调用方的数据库事务里（review 跟进 B，变更 iteration-4 #182）：退款单与预留已在独立事务（REQUIRES_NEW）提交；
     * 调用方在事务内调用时（售后人工重试、改地址差额退款的监听器），渠道请求推迟到调用方提交后，返回值为处理中，结果以渠道回执 / webhook 为准；
     * 调用方回滚时不立即请求，由 payment.pending-refund-query 按同一尝试号补发（调用方重试按 (bizType, bizNo) 拿回同一退款单）。
     * 没有事务时立即请求（同步返回渠道结果）。
     */
    private void submitOutsideTx(String attemptNo) {
        if (attemptNo != null) {
            s.afterCommit("refund " + attemptNo, () -> refunds.submit(attemptNo));
        }
    }

    @Override
    public RefundView queryRefund(String refundNo) {
        RefundOrderRow r = refundNo == null ? null : refundMapper.findByRefundNo(refundNo);
        if (r == null) {
            throw new BizException(PaymentError.PAY_REFUND_NOT_FOUND);
        }
        return new RefundView(
                r.refundNo,
                RefundBizType.valueOf(r.bizType),
                r.bizNo,
                r.txnNo,
                PaymentMappings.money(r.amount, r.currency),
                RefundMethod.valueOf(r.refundMethod),
                RefundStatus.valueOf(r.status),
                r.attemptCount == null ? 0 : r.attemptCount,
                PaymentMappings.instant(r.finishedAt));
    }
}
