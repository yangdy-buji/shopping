package com.yuanyuan.web.admin.payment;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.payment.api.PaymentOpsAdminApi;
import com.yuanyuan.payment.api.PaymentOpsAdminApi.CardChecksView;
import com.yuanyuan.payment.api.PaymentOpsAdminApi.FlowView;
import com.yuanyuan.payment.api.PaymentOpsAdminApi.OfflineRefundCommand;
import com.yuanyuan.payment.api.PaymentOpsAdminApi.PayOrderDetailView;
import com.yuanyuan.payment.api.PaymentOpsAdminApi.PayOrderRowView;
import com.yuanyuan.payment.api.PaymentOpsAdminApi.RefundAttemptView;
import com.yuanyuan.payment.api.PaymentOpsAdminApi.RefundDetailView;
import com.yuanyuan.payment.api.PaymentOpsAdminApi.RefundRowView;
import com.yuanyuan.payment.api.PaymentOpsAdminApi.TxnRowView;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.Permissions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理后台“支付与退款”（管理后台 #12，切片 P A17，变更 iteration-4 #361、#362）：支付流水（支付单、尝试、资金流水）、退款单与每次渠道尝试的查询（payment:read），
 * 退款失败重试与线下退款登记 / 复核（payment:refund:manage，复核人 ≠ 发起人）。资金操作的审计与拒付、退款异常同一口径：调用后单独事务记录（失败也记一条）。
 */
@Tag(name = "admin-payment-ops")
@RestController
@RequestMapping("/api/admin/v1/payment")
class PaymentOpsAdminController {

    static final ZoneId BUSINESS_ZONE = SiteContext.businessZone();
    private static final Set<String> PAY_STATUSES = Set.of("WAIT_PAY", "PAID", "CLOSED");
    private static final Set<String> REFUND_STATUSES =
            Set.of("PROCESSING", "SUCCEEDED", "FAILED", "OFFLINE_PENDING", "OFFLINE_DONE");

    private final PaymentOpsAdminApi ops;
    private final AuditApi audit;
    private final TransactionTemplate tx;

    PaymentOpsAdminController(PaymentOpsAdminApi ops, AuditApi audit, TransactionTemplate tx) {
        this.ops = ops;
        this.audit = audit;
        this.tx = tx;
    }

    record PayMoney(String amount, String currency) {
        static PayMoney of(Money m) {
            return m == null
                    ? null
                    : new PayMoney(m.toPlainString(), m.currency().getCurrencyCode());
        }
    }

    record PayOrderRow(
            String payNo,
            String parentOrderNo,
            String status,
            PayMoney amount,
            PayMoney paidAmount,
            PayMoney refundedAmount,
            String paidTxnNo,
            int attemptCount,
            Instant createdAt,
            Instant paidAt,
            Instant closedAt) {
        static PayOrderRow of(PayOrderRowView v) {
            return new PayOrderRow(
                    v.payNo(),
                    v.parentOrderNo(),
                    v.status(),
                    PayMoney.of(v.amount()),
                    PayMoney.of(v.paidAmount()),
                    PayMoney.of(v.refundedAmount()),
                    v.paidTxnNo(),
                    v.attemptCount(),
                    v.createdAt(),
                    v.paidAt(),
                    v.closedAt());
        }
    }

    record PayTxnRow(
            String txnNo,
            String provider,
            String method,
            String status,
            PayMoney amount,
            PayMoney refundedAmount,
            PayMoney refundingAmount,
            PayMoney disputeLostAmount,
            boolean refundHold,
            String cardBrand,
            String cardLast4,
            String failCode,
            String channelFailCode,
            String channelPaymentId,
            String channelChargeId,
            boolean savedMethod,
            Instant createdAt,
            Instant succeededAt,
            PayCardChecks cardChecks) {
        static PayTxnRow of(TxnRowView v) {
            return new PayTxnRow(
                    v.txnNo(),
                    v.provider(),
                    v.method(),
                    v.status(),
                    PayMoney.of(v.amount()),
                    PayMoney.of(v.refundedAmount()),
                    PayMoney.of(v.refundingAmount()),
                    PayMoney.of(v.disputeLostAmount()),
                    v.refundHold(),
                    v.cardBrand(),
                    v.cardLast4(),
                    v.failCode(),
                    v.channelFailCode(),
                    v.channelPaymentId(),
                    v.channelChargeId(),
                    v.savedMethod(),
                    v.createdAt(),
                    v.succeededAt(),
                    PayCardChecks.of(v.cardChecks()));
        }
    }

    /**
     * 卡校验结果（变更 iteration-5 #805）：avs / addressLine / postalCode / cvc 取 MATCH / PARTIAL / NO_MATCH / UNAVAILABLE / UNCHECKED，threeDs 取
     * AUTHENTICATED / ATTEMPTED / FAILED / NOT_PERFORMED；*Raw 为渠道原始码。没有记录时整个为空。
     */
    record PayCardChecks(
            String charge,
            String avs,
            String addressLine,
            String postalCode,
            String avsRaw,
            String cvc,
            String cvcRaw,
            String threeDs,
            Boolean liabilityShift,
            String threeDsVersion,
            String threeDsRaw,
            String riskLevel,
            Integer riskScore,
            Instant recordedAt) {
        static PayCardChecks of(CardChecksView c) {
            return c == null
                    ? null
                    : new PayCardChecks(
                            c.charge(),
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
                            c.riskScore(),
                            c.recordedAt());
        }
    }

    record PayFlowRow(
            String flowNo,
            String type,
            int direction,
            PayMoney amount,
            String provider,
            String channelRef,
            String bizNo,
            boolean reconciled,
            Instant occurredAt) {
        static PayFlowRow of(FlowView v) {
            return new PayFlowRow(
                    v.flowNo(),
                    v.type(),
                    v.direction(),
                    PayMoney.of(v.amount()),
                    v.provider(),
                    v.channelRef(),
                    v.bizNo(),
                    v.reconciled(),
                    v.occurredAt());
        }
    }

    record PayRefundRow(
            String refundNo,
            String payNo,
            String txnNo,
            String bizType,
            String bizNo,
            PayMoney amount,
            String provider,
            String method,
            String status,
            String failCode,
            int attemptCount,
            String channelRefundId,
            Instant createdAt,
            Instant finishedAt) {
        static PayRefundRow of(RefundRowView v) {
            return new PayRefundRow(
                    v.refundNo(),
                    v.payNo(),
                    v.txnNo(),
                    v.bizType(),
                    v.bizNo(),
                    PayMoney.of(v.amount()),
                    v.provider(),
                    v.method(),
                    v.status(),
                    v.failCode(),
                    v.attemptCount(),
                    v.channelRefundId(),
                    v.createdAt(),
                    v.finishedAt());
        }
    }

    record PayOrderDetail(
            PayOrderRow order, List<PayTxnRow> transactions, List<PayFlowRow> flows, List<PayRefundRow> refunds) {
        static PayOrderDetail of(PayOrderDetailView v) {
            return new PayOrderDetail(
                    PayOrderRow.of(v.order()),
                    v.transactions().stream().map(PayTxnRow::of).toList(),
                    v.flows().stream().map(PayFlowRow::of).toList(),
                    v.refunds().stream().map(PayRefundRow::of).toList());
        }
    }

    record RefundAttemptRow(
            String attemptNo,
            int seq,
            String status,
            String channelRefundId,
            String failCode,
            boolean permanentFailure,
            int retryCount,
            Instant nextRetryAt,
            String operatorId,
            Instant createdAt,
            Instant updatedAt) {
        static RefundAttemptRow of(RefundAttemptView v) {
            return new RefundAttemptRow(
                    v.attemptNo(),
                    v.seq(),
                    v.status(),
                    v.channelRefundId(),
                    v.failCode(),
                    v.permanentFailure(),
                    v.retryCount(),
                    v.nextRetryAt(),
                    v.operatorId() == null ? null : String.valueOf(v.operatorId()),
                    v.createdAt(),
                    v.updatedAt());
        }
    }

    record OfflineRefundInfo(
            String channel,
            String offlineRef,
            String remark,
            String requestedBy,
            Instant requestedAt,
            String approvedBy,
            Instant reviewedAt) {}

    /** @param allowedActions RETRY / OFFLINE_REQUEST / OFFLINE_REVIEW */
    record PayRefundDetail(
            PayRefundRow refund,
            String parentOrderNo,
            String reason,
            List<RefundAttemptRow> attempts,
            OfflineRefundInfo offline,
            List<String> allowedActions) {
        static PayRefundDetail of(RefundDetailView v) {
            var o = v.offline();
            return new PayRefundDetail(
                    PayRefundRow.of(v.refund()),
                    v.parentOrderNo(),
                    v.reason(),
                    v.attempts().stream().map(RefundAttemptRow::of).toList(),
                    o == null
                            ? null
                            : new OfflineRefundInfo(
                                    o.channel(),
                                    o.offlineRef(),
                                    o.remark(),
                                    o.requestedBy() == null ? null : String.valueOf(o.requestedBy()),
                                    o.requestedAt(),
                                    o.approvedBy() == null ? null : String.valueOf(o.approvedBy()),
                                    o.reviewedAt()),
                    v.allowedActions());
        }
    }

    record PaymentOpsCounts(long failedRefunds, long offlinePending) {}

    record OfflineRefundRequest(String channel, String offlineRef, String remark) {}

    record OfflineRefundReviewRequest(Boolean approved, String remark) {}

    // ---------------------------------------------------------------- 查询

    @Operation(
            operationId = "paymentOpsSearchPayOrders",
            summary = "支付单搜索（keyword：支付单号 / 父单号 / 尝试流水号 / 渠道 PaymentIntent 或 Charge ID；from、to 为站点业务日 yyyy-MM-dd）")
    @RequirePermission(Permissions.PAYMENT_READ)
    @GetMapping("/orders")
    PageResult<PayOrderRow> searchPayOrders(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        checkStatus(status, PAY_STATUSES);
        Instant f = day(from, false);
        Instant t = day(to, true);
        return ops.searchPayOrders(new PaymentOpsAdminApi.PayOrderSearchQuery(
                        keyword, blank(status), f, t, new PageQuery(page, size)))
                .map(PayOrderRow::of);
    }

    @Operation(operationId = "paymentOpsGetPayOrder", summary = "支付单详情（支付尝试、资金流水、退款单）")
    @RequirePermission(Permissions.PAYMENT_READ)
    @GetMapping("/orders/{payNo}")
    PayOrderDetail getPayOrder(@PathVariable String payNo) {
        return PayOrderDetail.of(ops.getPayOrder(payNo));
    }

    @Operation(operationId = "paymentOpsSearchRefunds", summary = "退款单搜索（keyword：退款单号 / 支付单号 / 业务单号 / 交易流水号 / 渠道退款 ID）")
    @RequirePermission(Permissions.PAYMENT_READ)
    @GetMapping("/refunds")
    PageResult<PayRefundRow> searchRefunds(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String bizType,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        checkStatus(status, REFUND_STATUSES);
        return ops.searchRefunds(new PaymentOpsAdminApi.RefundSearchQuery(
                        keyword, blank(status), blank(bizType), new PageQuery(page, size)))
                .map(PayRefundRow::of);
    }

    @Operation(operationId = "paymentOpsGetRefund", summary = "退款单详情（每次渠道尝试、线下退款登记、可执行操作）")
    @RequirePermission(Permissions.PAYMENT_READ)
    @GetMapping("/refunds/{refundNo}")
    PayRefundDetail getRefund(@PathVariable String refundNo) {
        return PayRefundDetail.of(ops.getRefund(refundNo));
    }

    @Operation(operationId = "paymentOpsCounts", summary = "待办计数：失败待处理的退款、待复核的线下退款")
    @RequirePermission(Permissions.PAYMENT_READ)
    @GetMapping("/ops-counts")
    PaymentOpsCounts counts() {
        var c = ops.counts();
        return new PaymentOpsCounts(c.failedRefunds(), c.offlinePending());
    }

    // ---------------------------------------------------------------- 操作

    @Operation(operationId = "paymentOpsRetryRefund", summary = "退款失败重试（新建渠道尝试）")
    @RequirePermission(Permissions.PAYMENT_REFUND_MANAGE)
    @PostMapping("/refunds/{refundNo}/retry")
    PayRefundDetail retryRefund(@PathVariable String refundNo, HttpServletRequest http) {
        long op = Auth.admin(http).accountId();
        return audited(http, op, "payment:refund:retry", refundNo, Map.of(), null, () -> ops.retryRefund(refundNo, op));
    }

    @Operation(
            operationId = "paymentOpsRequestOfflineRefund",
            summary = "登记线下退款（支票 CHECK / 银行转账 BANK_TRANSFER，填支票号或转账流水号），待另一人复核")
    @RequirePermission(Permissions.PAYMENT_REFUND_MANAGE)
    @PostMapping("/refunds/{refundNo}/offline")
    PayRefundDetail requestOfflineRefund(
            @PathVariable String refundNo, @RequestBody OfflineRefundRequest req, HttpServletRequest http) {
        long op = Auth.admin(http).accountId();
        if (req == null) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webAdmin.actionIsRequired"));
        }
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("channel", req.channel());
        return audited(
                http,
                op,
                "payment:refund:offline-request",
                refundNo,
                d,
                req.remark(),
                () -> ops.requestOfflineRefund(
                        new OfflineRefundCommand(refundNo, req.channel(), req.offlineRef(), req.remark(), op)));
    }

    @Operation(operationId = "paymentOpsReviewOfflineRefund", summary = "复核线下退款（复核人不能是登记人）：通过 → 线下已退款并通知售后；驳回 → 回到退款失败")
    @RequirePermission(Permissions.PAYMENT_REFUND_MANAGE)
    @PostMapping("/refunds/{refundNo}/offline/review")
    PayRefundDetail reviewOfflineRefund(
            @PathVariable String refundNo, @RequestBody OfflineRefundReviewRequest req, HttpServletRequest http) {
        long op = Auth.admin(http).accountId();
        if (req == null || req.approved() == null) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webAdmin.approvedIsRequired"));
        }
        boolean approved = req.approved();
        return audited(
                http,
                op,
                "payment:refund:offline-review",
                refundNo,
                Map.of("approved", approved),
                req.remark(),
                () -> ops.reviewOfflineRefund(refundNo, approved, op));
    }

    private PayRefundDetail audited(
            HttpServletRequest http,
            long op,
            String action,
            String refundNo,
            Map<String, Object> detail,
            String reason,
            java.util.function.Supplier<RefundDetailView> call) {
        RefundDetailView v;
        try {
            v = call.get();
        } catch (BizException e) {
            Map<String, Object> d = new LinkedHashMap<>(detail);
            d.put("result", e.code());
            tx.executeWithoutResult(s -> record(http, op, action, refundNo, d, reason));
            throw e;
        }
        Map<String, Object> d = new LinkedHashMap<>(detail);
        d.put("status", v.refund().status());
        tx.executeWithoutResult(s -> record(http, op, action, refundNo, d, reason));
        return PayRefundDetail.of(v);
    }

    private void record(
            HttpServletRequest http,
            long operator,
            String action,
            String refundNo,
            Map<String, Object> detail,
            String reason) {
        audit.record(new AuditApi.AuditRecordCommand(
                null,
                "ADMIN",
                operator,
                MerchantApi.SELF_SELLER_ID,
                action,
                "REFUND",
                refundNo,
                detail,
                reason,
                http.getRemoteAddr()));
    }

    // ---------------------------------------------------------------- 工具

    static void checkStatus(String status, Set<String> allowed) {
        if (status != null && !status.isBlank() && !allowed.contains(status)) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webAdmin.unknownStatus"));
        }
    }

    /** 业务日（站点业务日时区）的开始；end = true 时取次日开始（不含）。 */
    static Instant day(String v, boolean end) {
        if (v == null || v.isBlank()) {
            return null;
        }
        try {
            LocalDate d = LocalDate.parse(v.trim());
            return (end ? d.plusDays(1) : d).atStartOfDay(BUSINESS_ZONE).toInstant();
        } catch (DateTimeParseException e) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webAdmin.dateMustBeYyyyMM"));
        }
    }

    private static String blank(String v) {
        return v == null || v.isBlank() ? null : v.trim();
    }
}
