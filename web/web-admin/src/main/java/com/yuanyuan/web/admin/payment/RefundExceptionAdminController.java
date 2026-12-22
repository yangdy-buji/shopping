package com.yuanyuan.web.admin.payment;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.payment.api.RefundExceptionAdminApi;
import com.yuanyuan.payment.api.RefundExceptionAdminApi.Action;
import com.yuanyuan.payment.api.RefundExceptionAdminApi.RefundExceptionView;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.Permissions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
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
 * 管理后台“支付与退款 · 退款异常”待办（review 跟进 B，变更 iteration-4 #185；权限点 payment:refund:exception）：列表（默认待处理）与处理。
 * 处理可能调渠道（重发）或推进退款单（标记成功 / 失败），与拒付提交证据同一口径：支付侧先登记、事务外执行，审计在调用后单独事务记录（失败也记一条）。
 */
@Tag(name = "admin-payment-refund-exception")
@RestController
@RequestMapping("/api/admin/v1/payment/refund-exceptions")
class RefundExceptionAdminController {

    private static final Set<String> STATUSES = Set.of("OPEN", "RESOLVED");

    private final RefundExceptionAdminApi exceptions;
    private final AuditApi audit;
    private final TransactionTemplate tx;

    RefundExceptionAdminController(RefundExceptionAdminApi exceptions, AuditApi audit, TransactionTemplate tx) {
        this.exceptions = exceptions;
        this.audit = audit;
        this.tx = tx;
    }

    record RefundExceptionMoney(String amount, String currency) {
        static RefundExceptionMoney of(Money m) {
            return m == null
                    ? null
                    : new RefundExceptionMoney(m.toPlainString(), m.currency().getCurrencyCode());
        }
    }

    /**
     * @param type FAILED_AFTER_SUCCEEDED / RETRY_EXHAUSTED / CHANNEL_ALREADY_REFUNDED
     * @param allowedActions ACKNOWLEDGE / RESUBMIT / MARK_SUCCEEDED / MARK_FAILED（已处理为空；尝试超过 23 小时不含 RESUBMIT）
     * @param resubmitWindowExpired 尝试首次提交已超过 23 小时（渠道幂等窗口）：不能重新提交，须到渠道后台核对后标记成功 / 失败
     */
    record RefundExceptionRow(
            String id,
            String refundNo,
            String attemptNo,
            String type,
            String failCode,
            RefundExceptionMoney amount,
            String bizType,
            String bizNo,
            String payNo,
            String txnNo,
            String refundStatus,
            String status,
            String resolution,
            String remark,
            String resolvedBy,
            Instant resolvedAt,
            Instant createdAt,
            List<String> allowedActions,
            boolean resubmitWindowExpired) {
        static RefundExceptionRow of(RefundExceptionView v) {
            return new RefundExceptionRow(
                    String.valueOf(v.id()),
                    v.refundNo(),
                    v.attemptNo(),
                    v.type().name(),
                    v.failCode(),
                    RefundExceptionMoney.of(v.amount()),
                    v.bizType(),
                    v.bizNo(),
                    v.payNo(),
                    v.txnNo(),
                    v.refundStatus(),
                    v.status(),
                    v.resolution(),
                    v.remark(),
                    v.resolvedBy() == null ? null : String.valueOf(v.resolvedBy()),
                    v.resolvedAt(),
                    v.createdAt(),
                    v.allowedActions().stream().map(Enum::name).toList(),
                    v.resubmitWindowExpired());
        }
    }

    record RefundExceptionResolveRequest(String action, String remark) {}

    @Operation(summary = "退款异常待办（status：OPEN / RESOLVED，空 = 全部）")
    @RequirePermission(Permissions.PAYMENT_REFUND_EXCEPTION)
    @GetMapping
    PageResult<RefundExceptionRow> listRefundExceptions(
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        if (status != null && !status.isBlank() && !STATUSES.contains(status)) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webAdmin.unknownStatus"));
        }
        return exceptions
                .listRefundExceptions(status, new PageQuery(page, size))
                .map(RefundExceptionRow::of);
    }

    @Operation(summary = "处理退款异常（ACKNOWLEDGE 已知悉 / RESUBMIT 按原尝试号重发 / MARK_SUCCEEDED、MARK_FAILED 按渠道后台核对结果推进；备注必填）")
    @RequirePermission(Permissions.PAYMENT_REFUND_EXCEPTION)
    @PostMapping("/{id}/resolve")
    RefundExceptionRow resolveRefundException(
            @PathVariable String id, @RequestBody RefundExceptionResolveRequest req, HttpServletRequest http) {
        long op = Auth.admin(http).accountId();
        long exceptionId = parseId(id);
        if (req == null) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webAdmin.actionIsRequired"));
        }
        Action action = parseAction(req.action());
        String remark = req.remark() == null ? null : req.remark().strip();
        if (remark == null || remark.isEmpty()) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webAdmin.remarkIsRequired"));
        }
        RefundExceptionView v;
        try {
            v = exceptions.resolveRefundException(
                    new RefundExceptionAdminApi.ResolveCommand(exceptionId, action, remark, op));
        } catch (BizException e) {
            tx.executeWithoutResult(
                    s -> record(http, op, id, Map.of("action", action.name(), "result", e.code()), remark));
            throw e;
        }
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("action", action.name());
        d.put("refundNo", v.refundNo());
        d.put("type", v.type().name());
        tx.executeWithoutResult(s -> record(http, op, id, d, remark));
        return RefundExceptionRow.of(v);
    }

    private static long parseId(String s) {
        try {
            return Long.parseLong(s.trim());
        } catch (RuntimeException e) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webAdmin.invalidId"));
        }
    }

    private static Action parseAction(String s) {
        try {
            return Action.valueOf(s == null ? "" : s.trim());
        } catch (IllegalArgumentException e) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webAdmin.unknownAction"));
        }
    }

    private void record(HttpServletRequest http, long operator, String id, Map<String, Object> detail, String reason) {
        audit.record(new AuditApi.AuditRecordCommand(
                null,
                "ADMIN",
                operator,
                MerchantApi.SELF_SELLER_ID,
                "payment:refund-exception:resolve",
                "REFUND_EXCEPTION",
                id,
                detail,
                reason,
                http.getRemoteAddr()));
    }
}
