package com.yuanyuan.web.admin.aftersale;

import com.yuanyuan.aftersale.api.AftersaleAdminApi;
import com.yuanyuan.aftersale.api.AftersaleDetailView;
import com.yuanyuan.aftersale.api.AftersaleError;
import com.yuanyuan.aftersale.api.AftersaleListQuery;
import com.yuanyuan.aftersale.api.AftersaleQueue;
import com.yuanyuan.aftersale.api.AftersaleSellerApi;
import com.yuanyuan.aftersale.api.AftersaleStatus;
import com.yuanyuan.aftersale.api.AftersaleSummaryView;
import com.yuanyuan.aftersale.api.AftersaleType;
import com.yuanyuan.aftersale.api.AftersaleView;
import com.yuanyuan.aftersale.api.InspectResult;
import com.yuanyuan.aftersale.api.ItemAmount;
import com.yuanyuan.aftersale.api.ItemApply;
import com.yuanyuan.aftersale.api.LogView;
import com.yuanyuan.aftersale.api.RefundSplit;
import com.yuanyuan.aftersale.api.ReturnMethod;
import com.yuanyuan.aftersale.api.ReturnShipmentView;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.Permissions;
import com.yuanyuan.user.api.RiskAdminApi;
import com.yuanyuan.user.api.RiskApi;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 管理后台“售后处理（异常队列）”（管理后台 #11）：政策外与未收到货待审核、到仓验收、补发、拦截失败、退款失败；审核前退款试算（四层上限与拆分）、
 * 同意 / 拒绝 / 协商 / 验收 / 卖家主动退款 / 代客创建（强制退款需 aftersale:force_refund）/ 退款失败重试；售后超时配置与按单号重放；
 * 买家退款风险与滥用名单解除。权限：aftersale:handle（验收另开放 aftersale:inspect）；写操作与 AuditApi 同一事务（TransactionTemplate）。
 * 一期自营 sellerId = 1。响应 record 以 Afs 前缀命名，id 与金额以字符串收发。
 */
@Tag(name = "admin-aftersale")
@RestController
@RequestMapping("/api/admin/v1/aftersales")
class AftersaleAdminController {

    private static final long SELLER = MerchantApi.SELF_SELLER_ID;

    private final AftersaleSellerApi seller;
    private final AftersaleAdminApi admin;
    private final RiskAdminApi risk;
    private final AuditApi audit;
    private final TransactionTemplate tx;

    AftersaleAdminController(
            AftersaleSellerApi seller,
            AftersaleAdminApi admin,
            RiskAdminApi risk,
            AuditApi audit,
            TransactionTemplate tx) {
        this.seller = seller;
        this.admin = admin;
        this.risk = risk;
        this.audit = audit;
        this.tx = tx;
    }

    // ---------------------------------------------------------------- DTO

    record AfsMoney(String amount, String currency) {
        static AfsMoney of(Money m) {
            return m == null
                    ? null
                    : new AfsMoney(m.toPlainString(), m.currency().getCurrencyCode());
        }

        Money toMoney() {
            if (amount == null || amount.isBlank()) {
                return null;
            }
            if (currency != null && !currency.isBlank() && !"USD".equals(currency)) {
                throw new BizException(CommonError.COMMON_INVALID_ARGUMENT, "Only USD is supported.");
            }
            try {
                return Money.usd(amount.trim());
            } catch (RuntimeException e) {
                throw new BizException(CommonError.COMMON_INVALID_ARGUMENT, "Invalid amount.");
            }
        }
    }

    /**
     * 写操作结果。强制退款（迭代 4 #123）追加 reviewNo / reviewStatus：超过复核阈值时只登记待复核（reviewStatus = PENDING），
     * 此时 aftersaleNo、status 为空；复核通过后才生成售后单。
     */
    record AfsResult(
            String aftersaleNo,
            String status,
            Instant nodeDeadlineAt,
            List<String> actions,
            String reviewNo,
            String reviewStatus) {
        static AfsResult of(AftersaleView v) {
            return new AfsResult(v.aftersaleNo(), v.status().name(), v.nodeDeadlineAt(), v.actions(), null, null);
        }

        static AfsResult of(AftersaleAdminApi.ForceRefundResult r) {
            AftersaleView v = r.aftersale();
            return new AfsResult(
                    v == null ? null : v.aftersaleNo(),
                    v == null ? null : v.status().name(),
                    v == null ? null : v.nodeDeadlineAt(),
                    v == null ? List.of() : v.actions(),
                    r.review().reviewNo(),
                    r.review().status());
        }
    }

    /** 强制退款复核记录（迭代 4 #123）。reviewable = 当前员工可复核（待复核且不是发起人）。 */
    record AfsForceRefundReview(
            String reviewNo,
            String orderNo,
            String type,
            List<AfsItemInput> items,
            String reasonCode,
            String description,
            String caseNo,
            AfsMoney amount,
            AfsMoney orderForcedTotal,
            AfsMoney threshold,
            String status,
            String requestedBy,
            Instant requestedAt,
            String reviewedBy,
            Instant reviewedAt,
            String reviewRemark,
            String aftersaleNo,
            boolean reviewable) {
        static AfsForceRefundReview of(AftersaleAdminApi.ForceRefundReviewView v, long viewer) {
            return new AfsForceRefundReview(
                    v.reviewNo(),
                    v.orderNo(),
                    v.type().name(),
                    v.items().stream()
                            .map(i -> new AfsItemInput(
                                    String.valueOf(i.itemId()), qty(i.quantity()), AfsMoney.of(i.amount())))
                            .toList(),
                    v.reasonCode(),
                    v.description(),
                    v.caseNo(),
                    AfsMoney.of(v.amount()),
                    AfsMoney.of(v.orderForcedTotal()),
                    AfsMoney.of(v.threshold()),
                    v.status(),
                    String.valueOf(v.requestedBy()),
                    v.requestedAt(),
                    v.reviewedBy() == null ? null : String.valueOf(v.reviewedBy()),
                    v.reviewedAt(),
                    v.reviewRemark(),
                    v.aftersaleNo(),
                    "PENDING".equals(v.status()) && v.requestedBy() != viewer);
        }
    }

    record AfsForceRefundReviewRequest(Boolean approved, String remark) {}

    record AfsSummary(
            String aftersaleNo,
            String orderNo,
            String type,
            String status,
            String initiator,
            String reasonCode,
            AfsMoney applyAmount,
            AfsMoney refundTotal,
            String refundStatus,
            String firstItemTitle,
            Instant createdAt,
            Instant nodeDeadlineAt,
            boolean policyIn,
            String riskFlag) {
        static AfsSummary of(AftersaleSummaryView v) {
            return new AfsSummary(
                    v.aftersaleNo(),
                    v.orderNo(),
                    v.type().name(),
                    v.status().name(),
                    v.initiator().name(),
                    v.reasonCode(),
                    AfsMoney.of(v.applyAmount()),
                    AfsMoney.of(v.refundTotal()),
                    v.refundStatus() == null ? null : v.refundStatus().name(),
                    v.firstItemTitle(),
                    v.createdAt(),
                    v.nodeDeadlineAt(),
                    v.policyIn(),
                    v.riskFlag());
        }
    }

    record AfsPage(List<AfsSummary> items, long total, int page, int size) {}

    record AfsSplit(String itemId, String component, String sourceId, String bearer, AfsMoney amount) {
        static AfsSplit of(RefundSplit s) {
            return new AfsSplit(
                    String.valueOf(s.itemId()),
                    s.component().name(),
                    s.sourceId(),
                    s.bearer(),
                    AfsMoney.of(s.amount()));
        }
    }

    record AfsItem(
            String itemId,
            String offerId,
            String title,
            String itemType,
            String quantity,
            AfsMoney maxRefundable,
            AfsMoney applyAmount,
            AfsMoney approvedAmount,
            AfsMoney inspectedAmount,
            List<AfsSplit> splits) {}

    record AfsGift(
            String giftItemId, String title, String quantity, AfsMoney deductValue, String handling, String result) {}

    record AfsShipment(
            String method,
            String carrierCode,
            String trackingNo,
            String labelUrl,
            AfsMoney labelFee,
            Instant shipBy,
            Instant shippedAt,
            Instant signedAt,
            String inspectResult,
            String inspectRemark) {
        static AfsShipment of(ReturnShipmentView v) {
            return v == null
                    ? null
                    : new AfsShipment(
                            v.method().name(),
                            v.carrierCode(),
                            v.trackingNo(),
                            v.labelUrl(),
                            AfsMoney.of(v.labelFee()),
                            v.shipBy(),
                            v.shippedAt(),
                            v.signedAt(),
                            v.inspectResult() == null ? null : v.inspectResult().name(),
                            v.inspectRemark());
        }
    }

    record AfsLog(
            String actorType,
            String action,
            String content,
            AfsMoney proposedAmount,
            List<String> evidenceUrls,
            Instant at) {
        static AfsLog of(LogView l) {
            return new AfsLog(
                    l.actorType().name(),
                    l.action().name(),
                    l.content(),
                    AfsMoney.of(l.proposedAmount()),
                    l.evidenceUrls(),
                    l.at());
        }
    }

    record AfsDetail(
            AfsSummary summary,
            String systemTrigger,
            String responsibility,
            String description,
            List<AfsItem> items,
            List<AfsGift> gifts,
            AfsMoney refundFreight,
            AfsMoney sellerBorneFreight,
            AfsMoney returnLabelFee,
            AfsMoney giftDeduction,
            String refundNo,
            String caseNo,
            AfsShipment returnShipment,
            List<AfsLog> timeline,
            List<String> actions) {
        static AfsDetail of(AftersaleDetailView d) {
            return new AfsDetail(
                    AfsSummary.of(d.summary()),
                    d.systemTrigger() == null ? null : d.systemTrigger().name(),
                    d.responsibility().name(),
                    d.description(),
                    d.items().stream()
                            .map(i -> new AfsItem(
                                    String.valueOf(i.itemId()),
                                    String.valueOf(i.offerId()),
                                    i.title(),
                                    i.itemType().name(),
                                    qty(i.quantity()),
                                    AfsMoney.of(i.maxRefundable()),
                                    AfsMoney.of(i.applyAmount()),
                                    AfsMoney.of(i.approvedAmount()),
                                    AfsMoney.of(i.inspectedAmount()),
                                    i.splits().stream().map(AfsSplit::of).toList()))
                            .toList(),
                    d.gifts().stream()
                            .map(g -> new AfsGift(
                                    String.valueOf(g.giftItemId()),
                                    g.title(),
                                    qty(g.quantity()),
                                    AfsMoney.of(g.deductValue()),
                                    g.handling().name(),
                                    g.result().name()))
                            .toList(),
                    AfsMoney.of(d.refundFreight()),
                    AfsMoney.of(d.sellerBorneFreight()),
                    AfsMoney.of(d.returnLabelFee()),
                    AfsMoney.of(d.giftDeduction()),
                    d.refundNo(),
                    d.caseNo(),
                    AfsShipment.of(d.returnShipment()),
                    d.timeline().stream().map(AfsLog::of).toList(),
                    d.actions());
        }
    }

    record AfsItemAmount(String itemId, AfsMoney amount) {}

    record AfsPreviewRequest(List<AfsItemAmount> approvedItems, AfsMoney refundFreight) {}

    record AfsPreviewLine(
            String itemId,
            String quantity,
            AfsMoney maxByQuantity,
            AfsMoney lineBalance,
            AfsMoney approved,
            List<AfsSplit> splits,
            String violation) {}

    record AfsPreview(
            String aftersaleNo,
            List<AfsPreviewLine> lines,
            AfsMoney refundFreight,
            AfsMoney freightBalance,
            List<AfsSplit> freightSplits,
            AfsMoney returnLabelFee,
            AfsMoney giftDeduction,
            AfsMoney refundTotal,
            boolean valid) {}

    record AfsApproveRequest(
            List<AfsItemAmount> approvedItems,
            AfsMoney refundFreight,
            String returnMethod,
            String returnWarehouseId,
            Boolean reshipWithReturn) {}

    record AfsRejectRequest(String reason, List<String> evidenceFileKeys) {}

    record AfsNegotiateRequest(String message, AfsMoney proposedAmount, Boolean internalNote) {}

    record AfsInspectRequest(
            String result,
            String remark,
            List<String> evidenceFileKeys,
            List<String> restockItemIds,
            Map<String, Boolean> giftReturned,
            Map<String, AfsMoney> inspectedAmounts) {}

    record AfsItemInput(String itemId, String quantity, AfsMoney amount) {}

    record AfsSellerRefundRequest(String orderNo, List<AfsItemInput> items, String reasonCode, String description) {}

    record AfsOnBehalfRequest(
            String orderNo,
            String type,
            List<AfsItemInput> items,
            String reasonCode,
            String description,
            String caseNo,
            Boolean force) {}

    record AfsTimeoutConfig(String type, String node, int timeoutMinutes, String timeoutAction) {}

    record AfsRefundRisk(String buyerId, String level, boolean abuseListed, int inrCount90d, String refundRate) {
        static AfsRefundRisk of(RiskApi.RefundRiskView v) {
            return new AfsRefundRisk(
                    String.valueOf(v.buyerId()),
                    v.level(),
                    v.abuseListed(),
                    v.inrCount90d(),
                    v.refundRate() == null ? "0" : v.refundRate().toPlainString());
        }
    }

    record AfsRefundAbuseRequest(String status, String reason) {}

    // ---------------------------------------------------------------- 查询

    @Operation(
            summary =
                    "售后队列与列表（queue：POLICY_REVIEW / NOT_RECEIVED_REVIEW / WAIT_INSPECT / RESHIP / INTERCEPT_FAILED / REFUND_FAILED / ALL）")
    @GetMapping
    @RequirePermission({Permissions.AFTERSALE_HANDLE, Permissions.AFTERSALE_INSPECT})
    AfsPage list(
            @RequestParam(required = false) String queue,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String type,
            @RequestParam(required = false) String orderNo,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        PageResult<AftersaleSummaryView> r = seller.list(
                SELLER,
                new AftersaleListQuery(
                        status == null || status.isBlank() ? List.of() : List.of(enumOf(AftersaleStatus.class, status)),
                        type == null || type.isBlank() ? null : enumOf(AftersaleType.class, type),
                        queue == null || queue.isBlank() ? null : enumOf(AftersaleQueue.class, queue),
                        orderNo,
                        null,
                        null,
                        keyword,
                        new PageQuery(page, Math.min(size, 100))));
        return new AfsPage(r.items().stream().map(AfsSummary::of).toList(), r.total(), r.page(), r.size());
    }

    @Operation(summary = "售后详情（含内部备注、风控标记与退款拆分）")
    @GetMapping("/{aftersaleNo}")
    @RequirePermission({Permissions.AFTERSALE_HANDLE, Permissions.AFTERSALE_INSPECT})
    AfsDetail detail(@PathVariable String aftersaleNo) {
        return AfsDetail.of(seller.detail(SELLER, aftersaleNo));
    }

    @Operation(summary = "退款试算（只读）：按件上限、行可退余额、运费余额、支付单可退与组件拆分；超限在 violation 中说明")
    @PostMapping("/{aftersaleNo}/refund-preview")
    @RequirePermission({Permissions.AFTERSALE_HANDLE, Permissions.AFTERSALE_INSPECT})
    AfsPreview preview(@PathVariable String aftersaleNo, @RequestBody(required = false) AfsPreviewRequest req) {
        AftersaleSellerApi.RefundPreviewView v = seller.previewRefund(new AftersaleSellerApi.RefundPreviewQuery(
                SELLER,
                aftersaleNo,
                req == null ? null : amountList(req.approvedItems()),
                req == null || req.refundFreight() == null
                        ? null
                        : req.refundFreight().toMoney()));
        return new AfsPreview(
                v.aftersaleNo(),
                v.lines().stream()
                        .map(l -> new AfsPreviewLine(
                                String.valueOf(l.itemId()),
                                qty(l.quantity()),
                                AfsMoney.of(l.maxByQuantity()),
                                AfsMoney.of(l.lineBalance()),
                                AfsMoney.of(l.approved()),
                                l.splits().stream().map(AfsSplit::of).toList(),
                                l.violation()))
                        .toList(),
                AfsMoney.of(v.refundFreight()),
                AfsMoney.of(v.freightBalance()),
                v.freightSplits().stream().map(AfsSplit::of).toList(),
                AfsMoney.of(v.returnLabelFee()),
                AfsMoney.of(v.giftDeduction()),
                AfsMoney.of(v.refundTotal()),
                v.valid());
    }

    // ---------------------------------------------------------------- 审核与验收

    @Operation(summary = "同意（可按行改金额、追加退运费；退货时定退货方式与退货仓；补发时决定是否须寄回）")
    @PostMapping("/{aftersaleNo}/approve")
    @RequirePermission(Permissions.AFTERSALE_HANDLE)
    AfsResult approve(
            @PathVariable String aftersaleNo,
            @RequestBody(required = false) AfsApproveRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        AfsApproveRequest r = req == null ? new AfsApproveRequest(null, null, null, null, null) : req;
        return audited(
                http,
                p,
                "aftersale:approve",
                aftersaleNo,
                Map.of(),
                () -> seller.approve(new AftersaleSellerApi.ApproveAftersaleCommand(
                        requestId(key),
                        SELLER,
                        p.accountId(),
                        aftersaleNo,
                        amountList(r.approvedItems()),
                        r.refundFreight() == null ? null : r.refundFreight().toMoney(),
                        r.returnMethod() == null ? null : enumOf(ReturnMethod.class, r.returnMethod()),
                        r.returnWarehouseId() == null ? null : id(r.returnWarehouseId()),
                        Boolean.TRUE.equals(r.reshipWithReturn()))));
    }

    @Operation(summary = "拒绝（须填理由；买家可修改重提或联系客服）")
    @PostMapping("/{aftersaleNo}/reject")
    @RequirePermission(Permissions.AFTERSALE_HANDLE)
    AfsResult reject(
            @PathVariable String aftersaleNo,
            @RequestBody AfsRejectRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        return audited(
                http,
                p,
                "aftersale:reject",
                aftersaleNo,
                Map.of(),
                () -> seller.reject(new AftersaleSellerApi.RejectAftersaleCommand(
                        requestId(key), SELLER, p.accountId(), aftersaleNo, req.reason(), req.evidenceFileKeys())));
    }

    @Operation(summary = "协商留言或提出新金额（不改变状态；internalNote 只内部可见）")
    @PostMapping("/{aftersaleNo}/negotiate")
    @RequirePermission({Permissions.AFTERSALE_HANDLE, Permissions.AFTERSALE_INSPECT})
    AfsResult negotiate(
            @PathVariable String aftersaleNo,
            @RequestBody AfsNegotiateRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        return audited(
                http,
                p,
                "aftersale:negotiate",
                aftersaleNo,
                Map.of(),
                () -> seller.negotiate(new AftersaleSellerApi.NegotiateCommand(
                        requestId(key),
                        SELLER,
                        p.accountId(),
                        aftersaleNo,
                        req.message(),
                        req.proposedAmount() == null
                                ? null
                                : req.proposedAmount().toMoney(),
                        Boolean.TRUE.equals(req.internalNote()))));
    }

    @Operation(summary = "到仓验收（分级、按行调低金额、赠品是否退回、回补可售的行）；MISMATCH 视为拒绝并转客服")
    @PostMapping("/{aftersaleNo}/inspect")
    @RequirePermission({Permissions.AFTERSALE_INSPECT, Permissions.AFTERSALE_HANDLE})
    AfsResult inspect(
            @PathVariable String aftersaleNo,
            @RequestBody AfsInspectRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        Map<Long, Boolean> gifts = new HashMap<>();
        if (req.giftReturned() != null) {
            req.giftReturned().forEach((k, v) -> gifts.put(id(k), v));
        }
        Map<Long, Money> lowered = new HashMap<>();
        if (req.inspectedAmounts() != null) {
            req.inspectedAmounts().forEach((k, v) -> lowered.put(id(k), v.toMoney()));
        }
        return audited(
                http,
                p,
                "aftersale:inspect",
                aftersaleNo,
                Map.of("result", String.valueOf(req.result())),
                () -> seller.inspect(new AftersaleSellerApi.InspectCommand(
                        requestId(key),
                        SELLER,
                        p.accountId(),
                        aftersaleNo,
                        enumOf(InspectResult.class, req.result()),
                        req.remark(),
                        req.evidenceFileKeys(),
                        req.restockItemIds() == null
                                ? null
                                : req.restockItemIds().stream()
                                        .map(AftersaleAdminController::id)
                                        .toList(),
                        gifts,
                        lowered.isEmpty() ? null : lowered)));
    }

    @Operation(summary = "卖家主动退款（缺货、无法发货）：只适用未发出的行，先拦截后退款")
    @PostMapping("/seller-refunds")
    @RequirePermission(Permissions.AFTERSALE_HANDLE)
    AfsResult sellerRefund(
            @RequestBody AfsSellerRefundRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        return audited(
                http,
                p,
                "aftersale:seller-refund",
                req.orderNo(),
                Map.of(),
                () -> seller.initiateRefund(new AftersaleSellerApi.SellerInitiateRefundCommand(
                        requestId(key),
                        SELLER,
                        p.accountId(),
                        req.orderNo(),
                        items(req.items()),
                        req.reasonCode(),
                        req.description())));
    }

    @Operation(
            summary = "客服代客创建；force = 强制退款（跳过审核，需 aftersale:force_refund）：同一订单强制退款累计超过复核阈值（默认 $500）时只登记待复核，"
                    + "返回 reviewNo 与 reviewStatus = PENDING，另一名员工复核通过后才执行")
    @PostMapping("/on-behalf")
    @RequirePermission(Permissions.AFTERSALE_HANDLE)
    AfsResult onBehalf(
            @RequestBody AfsOnBehalfRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        boolean force = Boolean.TRUE.equals(req.force());
        if (force && !p.hasPermission(Permissions.AFTERSALE_FORCE_REFUND)) {
            throw new BizException(AftersaleError.AFTERSALE_REVIEW_REQUIRED);
        }
        AftersaleAdminApi.PlatformAftersaleCommand cmd = new AftersaleAdminApi.PlatformAftersaleCommand(
                requestId(key),
                p.accountId(),
                req.orderNo(),
                enumOf(AftersaleType.class, req.type()),
                items(req.items()),
                req.reasonCode(),
                req.description(),
                req.caseNo(),
                force);
        if (!force) {
            return audited(
                    http,
                    p,
                    "aftersale:create-on-behalf",
                    req.orderNo(),
                    Map.of("type", String.valueOf(req.type())),
                    () -> admin.createOnBehalf(cmd));
        }
        return tx.execute(st -> {
            AftersaleAdminApi.ForceRefundResult r = admin.requestForceRefund(cmd);
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("type", String.valueOf(req.type()));
            d.put("orderNo", req.orderNo());
            d.put("reviewNo", r.review().reviewNo());
            d.put("reviewStatus", r.review().status());
            d.put("amount", r.review().amount().toPlainString());
            if (r.aftersale() != null) {
                d.put("status", r.aftersale().status().name());
            }
            record(
                    http,
                    p,
                    "PENDING".equals(r.review().status()) ? "aftersale:force-refund:request" : "aftersale:force-refund",
                    r.aftersale() == null
                            ? r.review().reviewNo()
                            : r.aftersale().aftersaleNo(),
                    d);
            return AfsResult.of(r);
        });
    }

    @Operation(summary = "强制退款复核记录（status：PENDING 默认 / APPROVED / REJECTED / AUTO_APPROVED）；reviewable = 当前员工可复核（非发起人）")
    @GetMapping("/force-refund-reviews")
    @RequirePermission(Permissions.AFTERSALE_FORCE_REFUND)
    List<AfsForceRefundReview> forceRefundReviews(
            @RequestParam(required = false) String status, HttpServletRequest http) {
        long viewer = Auth.admin(http).accountId();
        return admin.listForceRefundReviews(status).stream()
                .map(v -> AfsForceRefundReview.of(v, viewer))
                .toList();
    }

    @Operation(summary = "复核强制退款（双人复核：复核人须有 aftersale:force_refund 且不是发起人；approved = true 执行退款，false 驳回）")
    @PostMapping("/force-refund-reviews/{reviewNo}/review")
    @RequirePermission(Permissions.AFTERSALE_FORCE_REFUND)
    AfsResult reviewForceRefund(
            @PathVariable String reviewNo, @RequestBody AfsForceRefundReviewRequest req, HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        if (req == null || req.approved() == null) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT, "approved is required.");
        }
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("approved", req.approved());
        try {
            return tx.execute(st -> {
                AftersaleAdminApi.ForceRefundResult r =
                        admin.reviewForceRefund(new AftersaleAdminApi.ForceRefundReviewCommand(
                                reviewNo, p.accountId(), req.approved(), req.remark()));
                d.put("reviewStatus", r.review().status());
                d.put("amount", r.review().amount().toPlainString());
                d.put("requestedBy", String.valueOf(r.review().requestedBy()));
                if (r.aftersale() != null) {
                    d.put("aftersaleNo", r.aftersale().aftersaleNo());
                    d.put("status", r.aftersale().status().name());
                }
                record(http, p, "aftersale:force-refund:review", reviewNo, d);
                return AfsResult.of(r);
            });
        } catch (BizException e) {
            // 被拒的复核（本人复核、已处理、执行失败）同样留痕
            d.put("result", e.code());
            tx.executeWithoutResult(st -> record(http, p, "aftersale:force-refund:review", reviewNo, d));
            throw e;
        }
    }

    @Operation(summary = "退款失败重试（转调支付新建渠道尝试；未发出的重新发出）")
    @PostMapping("/{aftersaleNo}/retry-refund")
    @RequirePermission(Permissions.AFTERSALE_HANDLE)
    AfsResult retryRefund(@PathVariable String aftersaleNo, HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        return audited(
                http,
                p,
                "aftersale:retry-refund",
                aftersaleNo,
                Map.of(),
                () -> admin.retryRefund(aftersaleNo, p.accountId()));
    }

    @Operation(summary = "按单号重放超时处理（系统设置“定时任务大盘”）")
    @PostMapping("/{aftersaleNo}/replay-timeout")
    @RequirePermission({Permissions.AFTERSALE_HANDLE, Permissions.SYSTEM_CONFIG})
    AfsResult replayTimeout(@PathVariable String aftersaleNo, HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        return audited(
                http,
                p,
                "aftersale:replay-timeout",
                aftersaleNo,
                Map.of(),
                () -> admin.replayTimeout(aftersaleNo, p.accountId()));
    }

    // ---------------------------------------------------------------- 超时配置与滥用名单

    @Operation(summary = "售后超时配置（按类型、节点）")
    @GetMapping("/timeout-configs")
    @RequirePermission({Permissions.AFTERSALE_HANDLE, Permissions.SYSTEM_CONFIG})
    List<AfsTimeoutConfig> timeoutConfigs() {
        return admin.listTimeoutConfigs().stream()
                .map(c -> new AfsTimeoutConfig(
                        c.type() == null ? null : c.type().name(),
                        c.node().name(),
                        c.timeoutMinutes(),
                        c.timeoutAction()))
                .toList();
    }

    @Operation(summary = "修改售后超时配置（即时生效，记审计）")
    @PutMapping("/timeout-configs")
    @RequirePermission(Permissions.SYSTEM_CONFIG)
    List<AfsTimeoutConfig> updateTimeoutConfig(@RequestBody AfsTimeoutConfig req, HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        tx.executeWithoutResult(st -> {
            admin.updateTimeoutConfig(new AftersaleAdminApi.TimeoutConfigCommand(
                    p.accountId(),
                    req.type() == null || req.type().isBlank() ? null : enumOf(AftersaleType.class, req.type()),
                    enumOf(AftersaleStatus.class, req.node()),
                    req.timeoutMinutes(),
                    req.timeoutAction()));
            record(
                    http,
                    p,
                    "aftersale:timeout-config",
                    req.node(),
                    Map.of("minutes", req.timeoutMinutes(), "action", String.valueOf(req.timeoutAction())));
        });
        return timeoutConfigs();
    }

    @Operation(summary = "买家退款风险与滥用名单状态")
    @GetMapping("/buyers/{buyerId}/refund-risk")
    @RequirePermission({Permissions.AFTERSALE_HANDLE, Permissions.RISK_MANAGE})
    AfsRefundRisk refundRisk(@PathVariable String buyerId) {
        return AfsRefundRisk.of(risk.refundRisk(id(buyerId)));
    }

    @Operation(summary = "解除（CLEARED）或手工列入（LISTED）退款滥用名单，NONE 恢复自动判定；须填原因，记审计")
    @PostMapping("/buyers/{buyerId}/refund-abuse")
    @RequirePermission({Permissions.AFTERSALE_HANDLE, Permissions.RISK_MANAGE})
    AfsRefundRisk refundAbuse(
            @PathVariable String buyerId,
            @RequestBody AfsRefundAbuseRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        return AfsRefundRisk.of(risk.setRefundAbuse(new RiskAdminApi.SetRefundAbuseCommand(
                requestId(key), id(buyerId), req.status(), req.reason(), p.accountId())));
    }

    // ---------------------------------------------------------------- 工具

    private AfsResult audited(
            HttpServletRequest http,
            SessionPrincipal p,
            String action,
            String targetId,
            Map<String, Object> detail,
            Supplier<AftersaleView> call) {
        return tx.execute(st -> {
            AftersaleView v = call.get();
            Map<String, Object> d = new LinkedHashMap<>(detail);
            d.put("status", v.status().name());
            record(http, p, action, v.aftersaleNo() == null ? targetId : v.aftersaleNo(), d);
            return AfsResult.of(v);
        });
    }

    private void record(
            HttpServletRequest http, SessionPrincipal p, String action, String targetId, Map<String, Object> detail) {
        audit.record(new AuditApi.AuditRecordCommand(
                null,
                "ADMIN",
                p.accountId(),
                SELLER,
                action,
                "AFTERSALE",
                targetId,
                detail,
                null,
                http.getRemoteAddr()));
    }

    static String requestId(String key) {
        return key == null || key.isBlank() ? UUID.randomUUID().toString() : key;
    }

    static String qty(Quantity q) {
        return q == null ? null : q.value().stripTrailingZeros().toPlainString();
    }

    static Map<Long, Money> amounts(List<AfsItemAmount> in) {
        if (in == null || in.isEmpty()) {
            return null;
        }
        Map<Long, Money> m = new LinkedHashMap<>();
        for (AfsItemAmount a : in) {
            m.put(id(a.itemId()), a.amount() == null ? Money.zero() : a.amount().toMoney());
        }
        return m;
    }

    static List<ItemAmount> amountList(List<AfsItemAmount> in) {
        Map<Long, Money> m = amounts(in);
        return m == null
                ? null
                : m.entrySet().stream()
                        .map(e -> new ItemAmount(e.getKey(), e.getValue()))
                        .toList();
    }

    static List<ItemApply> items(List<AfsItemInput> in) {
        if (in == null) {
            return List.of();
        }
        return in.stream()
                .map(i -> new ItemApply(
                        id(i.itemId()),
                        i.quantity() == null || i.quantity().isBlank() ? null : Quantity.of(i.quantity()),
                        i.amount() == null ? null : i.amount().toMoney()))
                .toList();
    }

    static long id(String s) {
        try {
            return Long.parseLong(s.trim());
        } catch (RuntimeException e) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT, "Invalid id.");
        }
    }

    static <E extends Enum<E>> E enumOf(Class<E> type, String v) {
        try {
            return Enum.valueOf(type, v);
        } catch (RuntimeException e) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT, type.getSimpleName() + " is invalid.");
        }
    }
}
