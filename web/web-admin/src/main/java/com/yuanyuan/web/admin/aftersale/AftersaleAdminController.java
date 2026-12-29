package com.yuanyuan.web.admin.aftersale;

import static com.yuanyuan.web.admin.aftersale.AftersaleAdminDtos.amountList;
import static com.yuanyuan.web.admin.aftersale.AftersaleAdminDtos.enumOf;
import static com.yuanyuan.web.admin.aftersale.AftersaleAdminDtos.id;
import static com.yuanyuan.web.admin.aftersale.AftersaleAdminDtos.items;
import static com.yuanyuan.web.admin.aftersale.AftersaleAdminDtos.qty;
import static com.yuanyuan.web.admin.aftersale.AftersaleAdminDtos.requestId;

import com.yuanyuan.aftersale.api.AftersaleAdminApi;
import com.yuanyuan.aftersale.api.AftersaleError;
import com.yuanyuan.aftersale.api.AftersaleListQuery;
import com.yuanyuan.aftersale.api.AftersaleQueryApi;
import com.yuanyuan.aftersale.api.AftersaleQueue;
import com.yuanyuan.aftersale.api.AftersaleSellerApi;
import com.yuanyuan.aftersale.api.AftersaleStatus;
import com.yuanyuan.aftersale.api.AftersaleSummaryView;
import com.yuanyuan.aftersale.api.AftersaleType;
import com.yuanyuan.aftersale.api.AftersaleView;
import com.yuanyuan.aftersale.api.InspectResult;
import com.yuanyuan.aftersale.api.ReturnMethod;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.trade.api.OpsOrderApi;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.Permissions;
import com.yuanyuan.user.api.RiskAdminApi;
import com.yuanyuan.web.admin.aftersale.AftersaleAdminDtos.AfsApproveRequest;
import com.yuanyuan.web.admin.aftersale.AftersaleAdminDtos.AfsDetail;
import com.yuanyuan.web.admin.aftersale.AftersaleAdminDtos.AfsForceRefundReview;
import com.yuanyuan.web.admin.aftersale.AftersaleAdminDtos.AfsForceRefundReviewRequest;
import com.yuanyuan.web.admin.aftersale.AftersaleAdminDtos.AfsInspectRequest;
import com.yuanyuan.web.admin.aftersale.AftersaleAdminDtos.AfsMoney;
import com.yuanyuan.web.admin.aftersale.AftersaleAdminDtos.AfsNegotiateRequest;
import com.yuanyuan.web.admin.aftersale.AftersaleAdminDtos.AfsOnBehalfRequest;
import com.yuanyuan.web.admin.aftersale.AftersaleAdminDtos.AfsPage;
import com.yuanyuan.web.admin.aftersale.AftersaleAdminDtos.AfsPreview;
import com.yuanyuan.web.admin.aftersale.AftersaleAdminDtos.AfsPreviewLine;
import com.yuanyuan.web.admin.aftersale.AftersaleAdminDtos.AfsPreviewRequest;
import com.yuanyuan.web.admin.aftersale.AftersaleAdminDtos.AfsRefundAbuseRequest;
import com.yuanyuan.web.admin.aftersale.AftersaleAdminDtos.AfsRefundRisk;
import com.yuanyuan.web.admin.aftersale.AftersaleAdminDtos.AfsRejectRequest;
import com.yuanyuan.web.admin.aftersale.AftersaleAdminDtos.AfsResult;
import com.yuanyuan.web.admin.aftersale.AftersaleAdminDtos.AfsSellerRefundRequest;
import com.yuanyuan.web.admin.aftersale.AftersaleAdminDtos.AfsSplit;
import com.yuanyuan.web.admin.aftersale.AftersaleAdminDtos.AfsSummary;
import com.yuanyuan.web.admin.aftersale.AftersaleAdminDtos.AfsTimeoutConfig;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
 * 第三方商家的售后也在这里处理（变更 iteration-5 #1067）：商家 id 由售后单或订单解析，时间线记为平台操作，审计记所属商家。响应 record 以 Afs 前缀命名，id 与金额以字符串收发。
 */
@Tag(name = "admin-aftersale")
@RestController
@RequestMapping("/api/admin/v1/aftersales")
class AftersaleAdminController {

    private static final long SELF = MerchantApi.SELF_SELLER_ID;

    private final AftersaleSellerApi seller;
    private final AftersaleAdminApi admin;
    private final AftersaleQueryApi query;
    private final OpsOrderApi orders;
    private final RiskAdminApi risk;
    private final AuditApi audit;
    private final TransactionTemplate tx;

    AftersaleAdminController(
            AftersaleSellerApi seller,
            AftersaleAdminApi admin,
            AftersaleQueryApi query,
            OpsOrderApi orders,
            RiskAdminApi risk,
            AuditApi audit,
            TransactionTemplate tx) {
        this.seller = seller;
        this.admin = admin;
        this.query = query;
        this.orders = orders;
        this.risk = risk;
        this.audit = audit;
        this.tx = tx;
    }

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
            @RequestParam(required = false) String sellerId,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        PageResult<AftersaleSummaryView> r = admin.list(
                sellerId == null || sellerId.isBlank() ? null : id(sellerId),
                new AftersaleListQuery(
                        status == null || status.isBlank() ? List.of() : List.of(enumOf(AftersaleStatus.class, status)),
                        type == null || type.isBlank() ? null : enumOf(AftersaleType.class, type),
                        queue == null || queue.isBlank() ? null : enumOf(AftersaleQueue.class, queue),
                        orderNo,
                        null,
                        null,
                        keyword,
                        new PageQuery(page, size)));
        return new AfsPage(r.items().stream().map(AfsSummary::of).toList(), r.total(), r.page(), r.size());
    }

    @Operation(summary = "售后详情（含内部备注、风控标记与退款拆分）")
    @GetMapping("/{aftersaleNo}")
    @RequirePermission({Permissions.AFTERSALE_HANDLE, Permissions.AFTERSALE_INSPECT})
    AfsDetail detail(@PathVariable String aftersaleNo) {
        return AfsDetail.of(seller.detail(sellerOf(aftersaleNo), aftersaleNo));
    }

    @Operation(summary = "退款试算（只读）：按件上限、行可退余额、运费余额、支付单可退与组件拆分；超限在 violation 中说明")
    @PostMapping("/{aftersaleNo}/refund-preview")
    @RequirePermission({Permissions.AFTERSALE_HANDLE, Permissions.AFTERSALE_INSPECT})
    AfsPreview preview(@PathVariable String aftersaleNo, @RequestBody(required = false) AfsPreviewRequest req) {
        AftersaleSellerApi.RefundPreviewView v = seller.previewRefund(new AftersaleSellerApi.RefundPreviewQuery(
                sellerOf(aftersaleNo),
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
        long owner = sellerOf(aftersaleNo);
        AfsApproveRequest r = req == null ? new AfsApproveRequest(null, null, null, null, null) : req;
        return audited(
                http,
                p,
                "aftersale:approve",
                aftersaleNo,
                Map.of(),
                () -> seller.approve(new AftersaleSellerApi.ApproveAftersaleCommand(
                        requestId(key),
                        owner,
                        p.accountId(),
                        aftersaleNo,
                        amountList(r.approvedItems()),
                        r.refundFreight() == null ? null : r.refundFreight().toMoney(),
                        r.returnMethod() == null ? null : enumOf(ReturnMethod.class, r.returnMethod()),
                        r.returnWarehouseId() == null ? null : id(r.returnWarehouseId()),
                        Boolean.TRUE.equals(r.reshipWithReturn()),
                        owner != SELF)));
    }

    @Operation(operationId = "adminAftersaleRedoService", summary = "已完成服务的质量问题：安排免费重新上门，售后单关闭（SERVICE_REDONE）")
    @PostMapping("/{aftersaleNo}/redo-service")
    @RequirePermission(Permissions.AFTERSALE_HANDLE)
    AfsResult redoService(
            @PathVariable String aftersaleNo,
            @RequestBody AfsRejectRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        long owner = sellerOf(aftersaleNo);
        return audited(
                http,
                p,
                "aftersale:redo-service",
                aftersaleNo,
                Map.of(),
                () -> seller.redoService(new AftersaleSellerApi.RedoServiceCommand(
                        requestId(key), owner, p.accountId(), aftersaleNo, req.reason(), owner != SELF)));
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
        long owner = sellerOf(aftersaleNo);
        return audited(
                http,
                p,
                "aftersale:reject",
                aftersaleNo,
                Map.of(),
                () -> seller.reject(new AftersaleSellerApi.RejectAftersaleCommand(
                        requestId(key),
                        owner,
                        p.accountId(),
                        aftersaleNo,
                        req.reason(),
                        req.evidenceFileKeys(),
                        owner != SELF)));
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
        long owner = sellerOf(aftersaleNo);
        return audited(
                http,
                p,
                "aftersale:negotiate",
                aftersaleNo,
                Map.of(),
                () -> seller.negotiate(new AftersaleSellerApi.NegotiateCommand(
                        requestId(key),
                        owner,
                        p.accountId(),
                        aftersaleNo,
                        req.message(),
                        req.proposedAmount() == null
                                ? null
                                : req.proposedAmount().toMoney(),
                        Boolean.TRUE.equals(req.internalNote()),
                        owner != SELF)));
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
        long owner = sellerOf(aftersaleNo);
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
                        owner,
                        p.accountId(),
                        aftersaleNo,
                        enumOf(InspectResult.class, req.result()),
                        req.remark(),
                        req.evidenceFileKeys(),
                        req.restockItemIds() == null
                                ? null
                                : req.restockItemIds().stream()
                                        .map(AftersaleAdminDtos::id)
                                        .toList(),
                        gifts,
                        lowered.isEmpty() ? null : lowered,
                        owner != SELF)));
    }

    @Operation(summary = "卖家主动退款（缺货、无法发货）：只适用未发出的行，先拦截后退款")
    @PostMapping("/seller-refunds")
    @RequirePermission(Permissions.AFTERSALE_HANDLE)
    AfsResult sellerRefund(
            @RequestBody AfsSellerRefundRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            HttpServletRequest http) {
        SessionPrincipal p = Auth.admin(http);
        long owner = orders.detail(req.orderNo()).sellerId();
        return audited(
                http,
                p,
                "aftersale:seller-refund",
                req.orderNo(),
                Map.of(),
                () -> seller.initiateRefund(new AftersaleSellerApi.SellerInitiateRefundCommand(
                        requestId(key),
                        owner,
                        p.accountId(),
                        req.orderNo(),
                        items(req.items()),
                        req.reasonCode(),
                        req.description(),
                        owner != SELF)));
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
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webAdmin.approvedIsRequired"));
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

    /** 售后单所属商家：平台可以处理任何商家的单（变更 iteration-5 #1067）。 */
    private long sellerOf(String aftersaleNo) {
        return query.find(aftersaleNo)
                .orElseThrow(() -> new BizException(AftersaleError.AFTERSALE_NOT_FOUND))
                .sellerId();
    }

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
                query.find(targetId).map(AftersaleSummaryView::sellerId).orElse(SELF),
                action,
                "AFTERSALE",
                targetId,
                detail,
                null,
                http.getRemoteAddr()));
    }
}
