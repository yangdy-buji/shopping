package com.yuanyuan.payment.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.events.payment.RefundSucceeded;
import com.yuanyuan.payment.api.PaymentApi;
import com.yuanyuan.payment.api.PaymentError;
import com.yuanyuan.payment.api.PaymentOpsAdminApi;
import com.yuanyuan.payment.domain.DualControl;
import com.yuanyuan.payment.domain.PaymentMappings;
import com.yuanyuan.payment.infrastructure.ChannelEventMapper;
import com.yuanyuan.payment.infrastructure.PayOrderMapper;
import com.yuanyuan.payment.infrastructure.PayOrderRow;
import com.yuanyuan.payment.infrastructure.PayTransactionMapper;
import com.yuanyuan.payment.infrastructure.PayTransactionRow;
import com.yuanyuan.payment.infrastructure.RefundMapper;
import com.yuanyuan.payment.infrastructure.RefundRows.PayFlowRow;
import com.yuanyuan.payment.infrastructure.RefundRows.RefundAttemptRow;
import com.yuanyuan.payment.infrastructure.RefundRows.RefundOrderRow;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 管理后台“支付与退款”（{@link PaymentOpsAdminApi}，切片 P A17）：支付单与退款单查询、退款失败重试、线下退款登记与双人复核。
 *
 * <p>线下退款登记与复核各一个事务（{@link PaySupport#tx}）：登记时条件更新 FAILED → OFFLINE_PENDING 并重新预留可退余额（预留失败整体回滚）；
 * 复核通过时条件更新 OFFLINE_PENDING → OFFLINE_DONE、确认退款（预留转已退）、支付单累加已退、写 REFUND 流水（provider = offline、channel_ref = 退款单号）
 * 并发 RefundSucceeded(method = OFFLINE)，售后、交易与账本照常闭环；驳回释放预留回到 FAILED。
 */
@Service
class PaymentOpsAdminService implements PaymentOpsAdminApi {

    private static final Logger log = LoggerFactory.getLogger(PaymentOpsAdminService.class);
    static final Set<String> OFFLINE_CHANNELS = Set.of("CHECK", "BANK_TRANSFER");
    private static final int MAX_REF = 128;
    private static final int MAX_REMARK = 500;

    private final PaySupport s;
    private final PayOrderMapper orders;
    private final PayTransactionMapper txns;
    private final RefundMapper refunds;
    private final ChannelEventMapper flows;
    private final PaymentApi payments;
    private final RefundExceptions exceptions;

    PaymentOpsAdminService(
            PaySupport s,
            PayOrderMapper orders,
            PayTransactionMapper txns,
            RefundMapper refunds,
            ChannelEventMapper flows,
            PaymentApi payments,
            RefundExceptions exceptions) {
        this.s = s;
        this.orders = orders;
        this.txns = txns;
        this.refunds = refunds;
        this.flows = flows;
        this.payments = payments;
        this.exceptions = exceptions;
    }

    // ---------------------------------------------------------------- 查询

    @Override
    public PageResult<PayOrderRowView> searchPayOrders(PayOrderSearchQuery q) {
        PageQuery p = q == null || q.page() == null ? new PageQuery(1, 20) : q.page();
        String keyword = q == null ? null : blankToNull(q.keyword());
        List<String> payNos = keyword == null ? null : resolvePayNos(keyword);
        if (payNos != null && payNos.isEmpty()) {
            return PageResult.of(List.of(), 0, p);
        }
        String status = q == null ? null : blankToNull(q.status());
        var from = q == null ? null : PaymentMappings.utc(q.from());
        var to = q == null ? null : PaymentMappings.utc(q.to());
        List<PayOrderRowView> items = orders.search(payNos, status, from, to, p.size(), p.offset()).stream()
                .map(this::orderRow)
                .toList();
        return PageResult.of(items, orders.count(payNos, status, from, to), p);
    }

    /** 关键字 → 支付单号：支付单号、父单号、支付尝试流水号、渠道 PaymentIntent / Charge ID。 */
    private List<String> resolvePayNos(String keyword) {
        Set<String> out = new LinkedHashSet<>();
        PayOrderRow o = orders.findByPayNo(keyword);
        if (o != null) {
            out.add(o.payNo);
        }
        o = orders.findByParent(keyword);
        if (o != null) {
            out.add(o.payNo);
        }
        PayTransactionRow t = txns.findByTxnNo(keyword);
        if (t == null) {
            t = txns.findByChannelPayment(CheckoutPaymentService.STRIPE, keyword);
            if (t == null) {
                t = txns.findByChannelPayment(CheckoutPaymentService.PAYPAL, keyword);
            }
        }
        if (t == null) {
            t = txns.findByCharge(CheckoutPaymentService.STRIPE, keyword);
            if (t == null) {
                t = txns.findByCharge(CheckoutPaymentService.PAYPAL, keyword);
            }
        }
        if (t != null) {
            out.add(t.payNo);
        }
        return new ArrayList<>(out);
    }

    @Override
    public PayOrderDetailView getPayOrder(String payNo) {
        PayOrderRow o = payNo == null ? null : orders.findByPayNo(payNo);
        if (o == null) {
            throw new BizException(PaymentError.PAY_ORDER_NOT_FOUND);
        }
        List<TxnRowView> ts = txns.listByPayNo(o.payNo).stream()
                .map(PaymentOpsAdminService::txnRow)
                .toList();
        List<FlowView> fs = flows.flowsByPayNo(o.payNo).stream()
                .map(PaymentOpsAdminService::flow)
                .toList();
        List<RefundRowView> rs = refunds.refundsOfPay(o.payNo).stream()
                .map(PaymentOpsAdminService::refundRow)
                .toList();
        return new PayOrderDetailView(orderRow(o), ts, fs, rs);
    }

    @Override
    public PageResult<RefundRowView> searchRefunds(RefundSearchQuery q) {
        PageQuery p = q == null || q.page() == null ? new PageQuery(1, 20) : q.page();
        String keyword = q == null ? null : blankToNull(q.keyword());
        String status = q == null ? null : blankToNull(q.status());
        String bizType = q == null ? null : blankToNull(q.bizType());
        List<RefundRowView> items = refunds.search(status, bizType, keyword, p.size(), p.offset()).stream()
                .map(PaymentOpsAdminService::refundRow)
                .toList();
        return PageResult.of(items, refunds.count(status, bizType, keyword), p);
    }

    @Override
    public RefundDetailView getRefund(String refundNo) {
        RefundOrderRow r = refundNo == null ? null : refunds.findByRefundNo(refundNo);
        if (r == null) {
            throw new BizException(PaymentError.PAY_REFUND_NOT_FOUND);
        }
        PayOrderRow o = orders.findByPayNo(r.payNo);
        List<RefundAttemptView> attempts = refunds.attemptsOf(r.refundNo).stream()
                .map(PaymentOpsAdminService::attempt)
                .toList();
        OfflineRefundView offline = r.offlineRequestedBy == null
                ? null
                : new OfflineRefundView(
                        r.offlineChannel,
                        r.offlineRef,
                        r.offlineRemark,
                        r.offlineRequestedBy,
                        PaymentMappings.instant(r.offlineRequestedAt),
                        r.offlineApprovedBy,
                        PaymentMappings.instant(r.offlineReviewedAt));
        return new RefundDetailView(
                refundRow(r), o == null ? null : o.parentOrderNo, r.reason, attempts, offline, actions(r.status));
    }

    static List<String> actions(String status) {
        return switch (status) {
            case "FAILED" -> List.of("RETRY", "OFFLINE_REQUEST");
            case "OFFLINE_PENDING" -> List.of("OFFLINE_REVIEW");
            default -> List.of();
        };
    }

    @Override
    public OpsCounts counts() {
        return new OpsCounts(refunds.count("FAILED", null, null), refunds.count("OFFLINE_PENDING", null, null));
    }

    // ---------------------------------------------------------------- 操作

    @Override
    public RefundDetailView retryRefund(String refundNo, long operatorId) {
        RefundOrderRow r = existing(refundNo);
        if (!"FAILED".equals(r.status)) {
            throw new BizException(PaymentError.PAY_REFUND_STATE);
        }
        payments.retryRefund(refundNo, operatorId);
        return getRefund(refundNo);
    }

    @Override
    public RefundDetailView requestOfflineRefund(OfflineRefundCommand cmd) {
        if (cmd == null) {
            throw new BizException(PaymentError.PAY_OFFLINE_REFUND_INVALID);
        }
        String channel = cmd.channel() == null ? "" : cmd.channel().trim().toUpperCase(Locale.ROOT);
        String ref = blankToNull(cmd.offlineRef());
        if (!OFFLINE_CHANNELS.contains(channel) || ref == null || ref.length() > MAX_REF) {
            throw new BizException(PaymentError.PAY_OFFLINE_REFUND_INVALID);
        }
        String remark = truncate(blankToNull(cmd.remark()), MAX_REMARK);
        s.tx(st -> {
            RefundOrderRow r = refunds.lockByRefundNo(cmd.refundNo());
            if (r == null) {
                throw new BizException(PaymentError.PAY_REFUND_NOT_FOUND);
            }
            if (refunds.startOffline(r.refundNo, channel, ref, remark, cmd.operatorId(), s.nowUtc()) == 0) {
                throw new BizException(PaymentError.PAY_REFUND_STATE);
            }
            // 失败时预留已释放：重新预留，复核期间可退余额不能被其他退款占用；不足或拒付中整体回滚
            if (txns.reserveRefund(r.txnNo, r.amount, s.nowUtc()) == 0) {
                PayTransactionRow cur = txns.findByTxnNo(r.txnNo);
                throw new BizException(
                        Boolean.TRUE.equals(cur.refundHold)
                                ? PaymentError.PAY_REFUND_ON_HOLD
                                : PaymentError.PAY_REFUND_EXCEEDED);
            }
            return null;
        });
        log.info(
                "offline refund requested: refund={} channel={} operator={}",
                cmd.refundNo(),
                channel,
                cmd.operatorId());
        return getRefund(cmd.refundNo());
    }

    @Override
    public RefundDetailView reviewOfflineRefund(String refundNo, boolean approved, long reviewerId) {
        s.tx(st -> {
            RefundOrderRow r = refunds.lockByRefundNo(refundNo);
            if (r == null) {
                throw new BizException(PaymentError.PAY_REFUND_NOT_FOUND);
            }
            if (!"OFFLINE_PENDING".equals(r.status)) {
                throw new BizException(PaymentError.PAY_REFUND_STATE);
            }
            DualControl.requireReviewer(r.offlineRequestedBy, reviewerId);
            if (!approved) {
                if (refunds.rejectOffline(refundNo, reviewerId, s.nowUtc()) == 0) {
                    throw new BizException(PaymentError.PAY_REFUND_STATE);
                }
                if (txns.releaseRefund(r.txnNo, r.amount, s.nowUtc()) == 0) {
                    log.error(
                            "offline refund {} rejected but the reservation on txn {} was already gone",
                            refundNo,
                            r.txnNo);
                }
                return null;
            }
            if (refunds.approveOffline(refundNo, reviewerId, s.nowUtc()) == 0) {
                throw new BizException(PaymentError.PAY_REFUND_STATE);
            }
            complete(r);
            return null;
        });
        log.info("offline refund reviewed: refund={} approved={} reviewer={}", refundNo, approved, reviewerId);
        return getRefund(refundNo);
    }

    /** 线下退款完成：与在线退款成功同一口径（预留转已退、支付单已退、REFUND 流水、RefundSucceeded），只是资金从银行出。 */
    private void complete(RefundOrderRow r) {
        exceptions.autoResolve(r.refundNo);
        if (txns.confirmRefund(r.txnNo, r.amount, s.nowUtc()) == 0) {
            // 预留不在了：后台同步操作，抛错回滚最干净（全局 review 2026-12-19 C-09）
            throw new IllegalStateException(
                    "refund reservation is gone, cannot complete offline refund " + r.refundNo);
        }
        // 支付单只在该交易是它的已付交易时累加，0 行是预期，不检查
        orders.addRefunded(r.payNo, r.txnNo, r.amount, s.nowUtc());
        PayOrderRow o = orders.findByPayNo(r.payNo);
        Money amount = PaymentMappings.money(r.amount, r.currency);
        s.recordFlow(
                "REFUND",
                -1,
                amount,
                OFFLINE_PROVIDER,
                r.refundNo,
                null,
                r.payNo,
                o.parentOrderNo,
                r.refundNo,
                "REFUND",
                r.refundNo,
                o.bizCode);
        s.publisher.publishEvent(new RefundSucceeded(
                DomainEvent.newEventId(),
                r.bizNo,
                s.now(),
                r.refundNo,
                r.bizType,
                r.payNo,
                o.parentOrderNo,
                r.txnNo,
                amount,
                "OFFLINE",
                s.now(),
                o.bizCode));
    }

    // ---------------------------------------------------------------- 视图

    private RefundOrderRow existing(String refundNo) {
        RefundOrderRow r = refundNo == null ? null : refunds.findByRefundNo(refundNo);
        if (r == null) {
            throw new BizException(PaymentError.PAY_REFUND_NOT_FOUND);
        }
        return r;
    }

    private PayOrderRowView orderRow(PayOrderRow o) {
        return new PayOrderRowView(
                o.payNo,
                o.parentOrderNo,
                o.status,
                PaymentMappings.money(o.amount, o.currency),
                PaymentMappings.money(o.paidAmount, o.currency),
                PaymentMappings.money(o.refundedAmount, o.currency),
                o.paidTxnNo,
                txns.listByPayNo(o.payNo).size(),
                PaymentMappings.instant(o.createdAt),
                PaymentMappings.instant(o.paidAt),
                PaymentMappings.instant(o.closedAt));
    }

    static TxnRowView txnRow(PayTransactionRow t) {
        return new TxnRowView(
                t.txnNo,
                t.provider,
                t.method,
                t.status,
                PaymentMappings.money(t.amount, t.currency),
                PaymentMappings.money(t.refundedAmount, t.currency),
                PaymentMappings.money(t.refundingAmount, t.currency),
                PaymentMappings.money(t.disputeLostAmount, t.currency),
                Boolean.TRUE.equals(t.refundHold),
                t.cardBrand,
                t.cardLast4,
                t.failCode,
                t.channelFailCode,
                t.channelPaymentId,
                t.channelChargeId,
                t.savedMethodId != null,
                PaymentMappings.instant(t.createdAt),
                PaymentMappings.instant(t.succeededAt),
                cardChecks(t));
    }

    /** 卡校验结果（变更 iteration-5 #805）；未记录时为空。 */
    static CardChecksView cardChecks(PayTransactionRow t) {
        if (t.cardChecksAt == null) {
            return null;
        }
        return new CardChecksView(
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
                t.channelRiskScore,
                PaymentMappings.instant(t.cardChecksAt));
    }

    static FlowView flow(PayFlowRow f) {
        return new FlowView(
                f.flowNo,
                f.type,
                f.direction == null ? 0 : f.direction,
                PaymentMappings.money(f.amount, f.currency),
                f.provider,
                f.channelRef,
                f.bizNo,
                Boolean.TRUE.equals(f.reconciled),
                PaymentMappings.instant(f.occurredAt));
    }

    static RefundRowView refundRow(RefundOrderRow r) {
        return new RefundRowView(
                r.refundNo,
                r.payNo,
                r.txnNo,
                r.bizType,
                r.bizNo,
                PaymentMappings.money(r.amount, r.currency),
                r.provider,
                r.refundMethod,
                r.status,
                r.failCode,
                r.attemptCount == null ? 0 : r.attemptCount,
                r.channelRefundId,
                PaymentMappings.instant(r.createdAt),
                PaymentMappings.instant(r.finishedAt));
    }

    static RefundAttemptView attempt(RefundAttemptRow a) {
        return new RefundAttemptView(
                a.attemptNo,
                a.seq == null ? 0 : a.seq,
                a.status,
                a.channelRefundId,
                a.failCode,
                Boolean.TRUE.equals(a.permanentFailure),
                a.retryCount == null ? 0 : a.retryCount,
                PaymentMappings.instant(a.nextRetryAt),
                a.operatorId,
                PaymentMappings.instant(a.createdAt),
                PaymentMappings.instant(a.updatedAt));
    }

    private static String blankToNull(String v) {
        return v == null || v.isBlank() ? null : v.trim();
    }

    private static String truncate(String v, int max) {
        return v == null || v.length() <= max ? v : v.substring(0, max);
    }
}
