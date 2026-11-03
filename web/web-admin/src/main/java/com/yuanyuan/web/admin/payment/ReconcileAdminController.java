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
import com.yuanyuan.payment.api.ReconcileAdminApi;
import com.yuanyuan.payment.api.ReconcileAdminApi.ReconcileBatchView;
import com.yuanyuan.payment.api.ReconcileAdminApi.ReconcileDiffView;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.Permissions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理后台“支付与退款 · 渠道对账”（切片 P A18，变更 iteration-4 #363–#365）：对账批次与差异（payment:read），手动重跑对账、差异手工处置与复核
 * （payment:reconcile，复核人 ≠ 发起人）。日期为渠道报表的 UTC 日。审计调用后单独事务记录（失败也记）。
 */
@Tag(name = "admin-payment-reconcile")
@RestController
@RequestMapping("/api/admin/v1/payment/reconcile")
class ReconcileAdminController {

    private static final Set<String> STATUSES =
            Set.of("PENDING_NEXT_DAY", "OPEN", "AUTO_FIXED", "RESOLVING", "RESOLVED", "IGNORED");

    private final ReconcileAdminApi reconcile;
    private final AuditApi audit;
    private final TransactionTemplate tx;

    ReconcileAdminController(ReconcileAdminApi reconcile, AuditApi audit, TransactionTemplate tx) {
        this.reconcile = reconcile;
        this.audit = audit;
        this.tx = tx;
    }

    record ReconcileMoney(String amount, String currency) {
        static ReconcileMoney of(Money m) {
            return m == null
                    ? null
                    : new ReconcileMoney(m.toPlainString(), m.currency().getCurrencyCode());
        }
    }

    record ReconcileBatch(
            String provider,
            LocalDate day,
            String status,
            int lineCount,
            int diffCount,
            int autoCount,
            String failCode,
            Instant fetchedAt,
            Instant reconciledAt) {
        static ReconcileBatch of(ReconcileBatchView v) {
            return new ReconcileBatch(
                    v.provider(),
                    v.day(),
                    v.status(),
                    v.lineCount(),
                    v.diffCount(),
                    v.autoCount(),
                    v.failCode(),
                    v.fetchedAt(),
                    v.reconciledAt());
        }
    }

    record ReconcileDiff(
            String id,
            String provider,
            LocalDate day,
            String diffType,
            String flowType,
            String channelRef,
            String balanceTxnId,
            String flowNo,
            ReconcileMoney channelAmount,
            ReconcileMoney localAmount,
            String status,
            String note,
            Instant dueAt,
            String proposedStatus,
            String resolution,
            String resolvedBy,
            String approvedBy,
            Instant resolvedAt,
            Instant createdAt) {
        static ReconcileDiff of(ReconcileDiffView v) {
            return new ReconcileDiff(
                    String.valueOf(v.id()),
                    v.provider(),
                    v.day(),
                    v.diffType(),
                    v.flowType(),
                    v.channelRef(),
                    v.balanceTxnId(),
                    v.flowNo(),
                    ReconcileMoney.of(v.channelAmount()),
                    ReconcileMoney.of(v.localAmount()),
                    v.status(),
                    v.note(),
                    v.dueAt(),
                    v.proposedStatus(),
                    v.resolution(),
                    v.resolvedBy() == null ? null : String.valueOf(v.resolvedBy()),
                    v.approvedBy() == null ? null : String.valueOf(v.approvedBy()),
                    v.resolvedAt(),
                    v.createdAt());
        }
    }

    record ReconcileCounts(long open, long resolving, long pendingNextDay) {}

    record ReconcileRunRequest(String provider, String day) {}

    /** @param ignore true = 提议忽略，false = 提议已处理 */
    record ReconcileResolveRequest(Boolean ignore, String resolution) {}

    record ReconcileReviewRequest(Boolean approved) {}

    @Operation(operationId = "paymentReconcileBatches", summary = "对账批次（按日期倒序）")
    @RequirePermission(Permissions.PAYMENT_READ)
    @GetMapping("/batches")
    PageResult<ReconcileBatch> batches(
            @RequestParam(required = false) String provider,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return reconcile.listBatches(provider, new PageQuery(page, size)).map(ReconcileBatch::of);
    }

    @Operation(
            operationId = "paymentReconcileDiffs",
            summary =
                    "对账差异（status：PENDING_NEXT_DAY / OPEN / AUTO_FIXED / RESOLVING / RESOLVED / IGNORED；day 为 UTC 日 yyyy-MM-dd）")
    @RequirePermission(Permissions.PAYMENT_READ)
    @GetMapping("/diffs")
    PageResult<ReconcileDiff> diffs(
            @RequestParam(required = false) String provider,
            @RequestParam(required = false) String day,
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        PaymentOpsAdminController.checkStatus(status, STATUSES);
        return reconcile
                .listDiffs(new ReconcileAdminApi.ReconcileDiffQuery(
                        provider, parseDay(day), status, new PageQuery(page, size)))
                .map(ReconcileDiff::of);
    }

    @Operation(operationId = "paymentReconcileCounts", summary = "对账待办计数（待处理、待复核、待次日复核）")
    @RequirePermission(Permissions.PAYMENT_READ)
    @GetMapping("/counts")
    ReconcileCounts counts() {
        var c = reconcile.counts();
        return new ReconcileCounts(c.open(), c.resolving(), c.pendingNextDay());
    }

    @Operation(operationId = "paymentReconcileRun", summary = "手动对账（某渠道某个已过去的 UTC 日；可重跑，已处置的差异保留）")
    @RequirePermission(Permissions.PAYMENT_RECONCILE)
    @PostMapping("/runs")
    ReconcileBatch run(@RequestBody ReconcileRunRequest req, HttpServletRequest http) {
        long op = Auth.admin(http).accountId();
        String provider =
                req == null || req.provider() == null || req.provider().isBlank() ? "stripe" : req.provider();
        LocalDate day = parseDay(req == null ? null : req.day());
        if (day == null) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webAdmin.dateMustBeYyyyMM"));
        }
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("provider", provider);
        d.put("day", day.toString());
        return ReconcileBatch.of(audited(
                http,
                op,
                "payment:reconcile:run",
                provider + ":" + day,
                d,
                null,
                () -> reconcile.runReconcile(provider, day)));
    }

    @Operation(operationId = "paymentReconcileResolve", summary = "发起差异手工处置（处置说明必填），等待另一人复核")
    @RequirePermission(Permissions.PAYMENT_RECONCILE)
    @PostMapping("/diffs/{id}/resolve")
    ReconcileDiff resolve(@PathVariable String id, @RequestBody ReconcileResolveRequest req, HttpServletRequest http) {
        long op = Auth.admin(http).accountId();
        long diffId = parseId(id);
        String text = req == null || req.resolution() == null
                ? null
                : req.resolution().strip();
        if (text == null || text.isEmpty()) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webAdmin.remarkIsRequired"));
        }
        boolean ignore = Boolean.TRUE.equals(req.ignore());
        return ReconcileDiff.of(audited(
                http,
                op,
                "payment:reconcile:resolve",
                id,
                Map.of("ignore", ignore),
                text,
                () -> reconcile.resolveDiff(diffId, ignore, text, op)));
    }

    @Operation(operationId = "paymentReconcileReview", summary = "复核差异手工处置（复核人不能是发起人）")
    @RequirePermission(Permissions.PAYMENT_RECONCILE)
    @PostMapping("/diffs/{id}/review")
    ReconcileDiff review(@PathVariable String id, @RequestBody ReconcileReviewRequest req, HttpServletRequest http) {
        long op = Auth.admin(http).accountId();
        long diffId = parseId(id);
        if (req == null || req.approved() == null) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webAdmin.approvedIsRequired"));
        }
        boolean approved = req.approved();
        return ReconcileDiff.of(audited(
                http,
                op,
                "payment:reconcile:review",
                id,
                Map.of("approved", approved),
                null,
                () -> reconcile.approveDiffResolution(diffId, approved, op)));
    }

    private <T> T audited(
            HttpServletRequest http,
            long op,
            String action,
            String target,
            Map<String, Object> detail,
            String reason,
            Supplier<T> call) {
        T v;
        try {
            v = call.get();
        } catch (BizException e) {
            Map<String, Object> d = new LinkedHashMap<>(detail);
            d.put("result", e.code());
            tx.executeWithoutResult(s -> record(http, op, action, target, d, reason));
            throw e;
        }
        tx.executeWithoutResult(s -> record(http, op, action, target, detail, reason));
        return v;
    }

    private void record(
            HttpServletRequest http, long op, String action, String target, Map<String, Object> d, String reason) {
        audit.record(new AuditApi.AuditRecordCommand(
                null,
                "ADMIN",
                op,
                MerchantApi.SELF_SELLER_ID,
                action,
                "RECONCILE",
                target,
                d,
                reason,
                http.getRemoteAddr()));
    }

    static LocalDate parseDay(String v) {
        if (v == null || v.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(v.trim());
        } catch (DateTimeParseException e) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webAdmin.dateMustBeYyyyMM"));
        }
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
}
