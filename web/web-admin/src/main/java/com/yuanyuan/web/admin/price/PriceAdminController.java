package com.yuanyuan.web.admin.price;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.product.api.ChangeSource;
import com.yuanyuan.product.api.GuardrailScope;
import com.yuanyuan.product.api.PriceAdminApi;
import com.yuanyuan.product.api.PriceQueryApi;
import com.yuanyuan.product.api.PriceSellerApi;
import com.yuanyuan.product.api.PriceType;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.Permissions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 价格管理与价格治理（管理后台 30“价格管理”、21“价格治理”）：员工以自营商家视角（seller_id = 1）改价，
 * 写操作与审计（AuditApi）在同一事务内。权限点统一为 product:price（设计未单列审批权限点）；审批人不能是发起人。
 */
@Tag(name = "admin-price")
@RestController
@RequestMapping("/api/admin/v1/prices")
class PriceAdminController {

    private static final long SELLER = MerchantApi.SELF_SELLER_ID;

    private final PriceSellerApi seller;
    private final PriceAdminApi admin;
    private final PriceQueryApi query;
    private final AuditApi audit;
    private final TransactionTemplate tx;

    PriceAdminController(
            PriceSellerApi seller, PriceAdminApi admin, PriceQueryApi query, AuditApi audit, TransactionTemplate tx) {
        this.seller = seller;
        this.admin = admin;
        this.query = query;
        this.audit = audit;
        this.tx = tx;
    }

    // ---------- 请求与响应（id 以字符串返回，金额为 {amount, currency}） ----------

    record PriceItemRequest(String offerId, PriceType type, PriceMoney amount, Instant startAt, Instant endAt) {}

    record PriceChangeRequestBody(String requestId, String reason, List<PriceItemRequest> items) {}

    record PriceItemResultItem(
            String offerId, PriceType type, String status, List<String> hits, String message, String changeRequestId) {}

    record PriceChangeResultResponse(String requestId, List<PriceItemResultItem> items) {}

    record PricePreviewResponse(int affectedOffers, String avgChangePct, List<PriceItemResultItem> flagged) {}

    record PriceSaleRequest(String requestId, String offerId, PriceMoney amount, Instant startAt, Instant endAt) {}

    record PriceMsrpRequest(String offerId, PriceMoney amount, String evidenceRef) {}

    record PriceIdResponse(String priceId) {}

    record PriceDecisionRequest(Boolean approve, String reason) {}

    record PriceGuardrailRequest(
            GuardrailScope scope,
            String scopeId,
            PriceMoney minPrice,
            PriceMoney maxPrice,
            BigDecimal maxDropPct,
            BigDecimal maxRisePct,
            BigDecimal minMarginPct,
            Boolean requireApproval) {}

    record PriceLineItem(
            String priceId,
            PriceType type,
            PriceMoney amount,
            Instant startAt,
            Instant endAt,
            String status,
            String msrpVerifyStatus,
            String evidenceRef,
            String createdBy,
            String approvedBy,
            Instant createdAt) {}

    record PriceReferenceItem(
            PriceMoney wasPrice,
            int wasDays,
            int saleDays90,
            boolean wasEligible,
            PriceMoney msrp,
            Instant computedAt) {}

    /**
     * @param source LIST / SALE；没有有效价时 effective 为空
     * @param strikeType WAS_PRICE / MSRP / NONE
     */
    record PriceEffectiveItem(
            PriceMoney unitPrice,
            PriceMoney regularPrice,
            String source,
            String priceVersion,
            PriceMoney strikePrice,
            String strikeType,
            Instant saleEndsAt) {}

    record PriceOfferOverview(
            String offerId,
            String productId,
            String priceVersion,
            PriceEffectiveItem effective,
            List<PriceLineItem> lines,
            PriceReferenceItem reference) {}

    record PriceLogItem(
            String id,
            PriceType priceType,
            PriceMoney oldAmount,
            PriceMoney newAmount,
            Instant effectiveAt,
            ChangeSource source,
            String requestRef,
            String operatorId,
            String reason,
            String priceVersion,
            Instant createdAt) {}

    record PriceApprovalItem(
            String id,
            String requestId,
            String offerId,
            String productId,
            PriceType priceType,
            PriceMoney currentAmount,
            PriceMoney newAmount,
            Instant startAt,
            Instant endAt,
            ChangeSource source,
            List<String> hits,
            String status,
            String operatorId,
            String reason,
            Instant createdAt) {}

    record PriceGuardrailItem(
            String id,
            GuardrailScope scope,
            String scopeId,
            PriceMoney minPrice,
            PriceMoney maxPrice,
            BigDecimal maxDropPct,
            BigDecimal maxRisePct,
            BigDecimal minMarginPct,
            boolean requireApproval,
            String updatedBy,
            Instant updatedAt) {}

    record PriceDailyItem(
            LocalDate bizDate,
            PriceMoney effectivePrice,
            PriceMoney regularPrice,
            boolean onSale,
            boolean onShelf,
            String unitsSold) {}

    record PriceMsrpEvidenceItem(
            String priceId,
            PriceMoney amount,
            String evidenceRef,
            String verifyStatus,
            String verifiedBy,
            Instant verifiedAt,
            Instant validUntil,
            Instant submittedAt) {}

    record PriceStrikeEvidenceResponse(
            String offerId,
            PriceMoney strikePrice,
            String strikeType,
            PriceReferenceItem reference,
            List<PriceMsrpEvidenceItem> msrp,
            List<PriceDailyItem> daily) {}

    // ---------- 价格管理 ----------

    @Operation(summary = "offer 的当前有效价、划线价、全部价格行与参考价")
    @RequirePermission(Permissions.PRODUCT_PRICE)
    @GetMapping("/offers/{offerId}")
    PriceOfferOverview offer(@PathVariable String offerId) {
        long id = parse(offerId);
        PriceSellerApi.OfferPricesView v = seller.getOfferPrices(SELLER, id);
        PriceEffectiveItem effective = query
                .getEffectivePrices(new PriceQueryApi.EffectivePriceQuery(
                        List.of(new PriceQueryApi.OfferQty(id, Quantity.of(1))), null, null, null, true))
                .stream()
                .findFirst()
                .map(e -> new PriceEffectiveItem(
                        PriceMoney.of(e.unitPrice()),
                        PriceMoney.of(e.regularPrice()),
                        e.source(),
                        String.valueOf(e.priceVersion()),
                        PriceMoney.of(e.strikePrice()),
                        e.strikeType(),
                        e.saleEndsAt()))
                .orElse(null);
        return new PriceOfferOverview(
                String.valueOf(v.offerId()),
                String.valueOf(v.productId()),
                String.valueOf(v.priceVersion()),
                effective,
                v.lines().stream().map(PriceAdminController::line).toList(),
                reference(v.reference()));
    }

    @Operation(summary = "改价日志")
    @RequirePermission(Permissions.PRODUCT_PRICE)
    @GetMapping("/offers/{offerId}/logs")
    PageResult<PriceLogItem> logs(
            @PathVariable String offerId,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return seller.listChangeLog(SELLER, parse(offerId), new PageQuery(page, size))
                .map(l -> new PriceLogItem(
                        String.valueOf(l.id()),
                        l.priceType(),
                        PriceMoney.of(l.oldAmount()),
                        PriceMoney.of(l.newAmount()),
                        l.effectiveAt(),
                        l.source(),
                        l.requestRef() == null ? null : String.valueOf(l.requestRef()),
                        String.valueOf(l.operatorId()),
                        l.reason(),
                        String.valueOf(l.priceVersion()),
                        l.createdAt()));
    }

    @Operation(summary = "改价（经护栏；触发时返回 NEED_CONFIRM / PENDING_APPROVAL；requestId 为幂等键）")
    @RequirePermission(Permissions.PRODUCT_PRICE)
    @PostMapping("/changes")
    PriceChangeResultResponse change(@RequestBody PriceChangeRequestBody req, HttpServletRequest http) {
        long op = Auth.admin(http).accountId();
        PriceSellerApi.ChangePriceCommand cmd = command(req, op);
        return inTx(() -> {
            PriceSellerApi.PriceChangeResult r = seller.changePrices(SELLER, cmd);
            audit(
                    op,
                    "product:price:change",
                    "PRICE_REQUEST",
                    r.requestId(),
                    detail("items", items(r.items())),
                    cmd.reason(),
                    http);
            return result(r);
        });
    }

    @Operation(summary = "批量改价预览（不落库）")
    @RequirePermission(Permissions.PRODUCT_PRICE)
    @PostMapping("/changes/preview")
    PricePreviewResponse preview(@RequestBody PriceChangeRequestBody req, HttpServletRequest http) {
        PriceSellerApi.BatchPricePreview p =
                seller.previewBatch(SELLER, command(req, Auth.admin(http).accountId()));
        return new PricePreviewResponse(p.affectedOffers(), p.avgChangePct().toPlainString(), items(p.flagged()));
    }

    @Operation(summary = "二次确认触发护栏的改价")
    @RequirePermission(Permissions.PRODUCT_PRICE)
    @PostMapping("/changes/{requestId}/confirm")
    PriceChangeResultResponse confirm(@PathVariable String requestId, HttpServletRequest http) {
        long op = Auth.admin(http).accountId();
        return inTx(() -> {
            PriceSellerApi.PriceChangeResult r = seller.confirmChanges(SELLER, requestId, op);
            audit(
                    op,
                    "product:price:confirm",
                    "PRICE_REQUEST",
                    requestId,
                    detail("items", items(r.items())),
                    null,
                    http);
            return result(r);
        });
    }

    @Operation(summary = "限时价排期（经护栏；触发时返回 PRICE_GUARDRAIL_CONFIRM_REQUIRED，改价单已保留可确认）")
    @RequirePermission(Permissions.PRODUCT_PRICE)
    @PostMapping("/sales")
    @ResponseStatus(HttpStatus.CREATED)
    PriceIdResponse scheduleSale(@RequestBody PriceSaleRequest req, HttpServletRequest http) {
        long op = Auth.admin(http).accountId();
        // 不包外层事务：护栏触发时改价单须提交保留（scheduleSale 内部独立事务）
        long priceId = seller.scheduleSale(
                SELLER,
                new PriceSellerApi.ScheduleSaleCommand(
                        requestId(req.requestId()),
                        parse(req.offerId()),
                        PriceMoney.required(req.amount()),
                        req.startAt(),
                        req.endAt(),
                        op));
        inTx(() -> {
            audit(
                    op,
                    "product:price:sale:schedule",
                    "OFFER",
                    req.offerId(),
                    detail(
                            "priceId",
                            String.valueOf(priceId),
                            "amount",
                            req.amount().amount()),
                    null,
                    http);
            return null;
        });
        return new PriceIdResponse(String.valueOf(priceId));
    }

    @Operation(summary = "取消限时价")
    @RequirePermission(Permissions.PRODUCT_PRICE)
    @PostMapping("/sales/{priceId}/cancel")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void cancelSale(@PathVariable String priceId, HttpServletRequest http) {
        long op = Auth.admin(http).accountId();
        inTx(() -> {
            seller.cancelSale(SELLER, parse(priceId), op);
            audit(op, "product:price:sale:cancel", "OFFER_PRICE", priceId, Map.of(), null, http);
            return null;
        });
    }

    @Operation(summary = "提交 MSRP（须附依据），待核验")
    @RequirePermission(Permissions.PRODUCT_PRICE)
    @PostMapping("/msrp")
    @ResponseStatus(HttpStatus.CREATED)
    PriceIdResponse submitMsrp(@RequestBody PriceMsrpRequest req, HttpServletRequest http) {
        long op = Auth.admin(http).accountId();
        return inTx(() -> {
            long id = seller.submitMsrp(
                    SELLER, parse(req.offerId()), PriceMoney.required(req.amount()), req.evidenceRef(), op);
            audit(
                    op,
                    "product:price:msrp:submit",
                    "OFFER",
                    req.offerId(),
                    detail("priceId", String.valueOf(id), "amount", req.amount().amount()),
                    null,
                    http);
            return new PriceIdResponse(String.valueOf(id));
        });
    }

    // ---------- 价格治理 ----------

    @Operation(summary = "核验 MSRP（通过后 90 天内可作划线价；驳回须填原因）")
    @RequirePermission(Permissions.PRODUCT_PRICE)
    @PostMapping("/msrp/{priceId}/verify")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void verifyMsrp(@PathVariable String priceId, @RequestBody PriceDecisionRequest req, HttpServletRequest http) {
        long op = Auth.admin(http).accountId();
        boolean ok = Boolean.TRUE.equals(req.approve());
        inTx(() -> {
            admin.verifyMsrp(parse(priceId), op, ok, req.reason());
            audit(op, "product:price:msrp:verify", "OFFER_PRICE", priceId, detail("verified", ok), req.reason(), http);
            return null;
        });
    }

    @Operation(summary = "待审批改价")
    @RequirePermission(Permissions.PRODUCT_PRICE)
    @GetMapping("/approvals")
    PageResult<PriceApprovalItem> approvals(
            @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "20") int size) {
        return admin.listPendingApprovals(new PageQuery(page, size))
                .map(r -> new PriceApprovalItem(
                        String.valueOf(r.id()),
                        r.requestId(),
                        String.valueOf(r.offerId()),
                        String.valueOf(r.productId()),
                        r.priceType(),
                        PriceMoney.of(r.currentAmount()),
                        PriceMoney.of(r.newAmount()),
                        r.startAt(),
                        r.endAt(),
                        r.source(),
                        r.hits().stream().map(Enum::name).toList(),
                        r.status().name(),
                        String.valueOf(r.operatorId()),
                        r.reason(),
                        r.createdAt()));
    }

    @Operation(summary = "审批改价：通过即生效；驳回须填原因；不能审批自己发起的改价")
    @RequirePermission(Permissions.PRODUCT_PRICE)
    @PostMapping("/approvals/{changeRequestId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void approve(@PathVariable String changeRequestId, @RequestBody PriceDecisionRequest req, HttpServletRequest http) {
        long op = Auth.admin(http).accountId();
        boolean ok = Boolean.TRUE.equals(req.approve());
        inTx(() -> {
            admin.approveChange(parse(changeRequestId), op, ok, req.reason());
            audit(
                    op,
                    "product:price:approve",
                    "PRICE_CHANGE_REQUEST",
                    changeRequestId,
                    detail("approved", ok),
                    req.reason(),
                    http);
            return null;
        });
    }

    @Operation(summary = "价格护栏列表")
    @RequirePermission(Permissions.PRODUCT_PRICE)
    @GetMapping("/guardrails")
    List<PriceGuardrailItem> guardrails() {
        return admin.listGuardrails().stream()
                .map(g -> new PriceGuardrailItem(
                        String.valueOf(g.id()),
                        g.scope(),
                        String.valueOf(g.scopeId()),
                        PriceMoney.of(g.minPrice()),
                        PriceMoney.of(g.maxPrice()),
                        g.maxDropPct(),
                        g.maxRisePct(),
                        g.minMarginPct(),
                        g.requireApproval(),
                        String.valueOf(g.updatedBy()),
                        g.updatedAt()))
                .toList();
    }

    @Operation(summary = "保存价格护栏（按范围新建或覆盖，即时生效）")
    @RequirePermission(Permissions.PRODUCT_PRICE)
    @PutMapping("/guardrails")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void saveGuardrail(@RequestBody PriceGuardrailRequest req, HttpServletRequest http) {
        long op = Auth.admin(http).accountId();
        long scopeId = req.scopeId() == null || req.scopeId().isBlank() ? 0 : parse(req.scopeId());
        PriceAdminApi.SaveGuardrailCommand cmd = new PriceAdminApi.SaveGuardrailCommand(
                req.scope(),
                scopeId,
                PriceMoney.parse(req.minPrice()),
                PriceMoney.parse(req.maxPrice()),
                req.maxDropPct(),
                req.maxRisePct(),
                req.minMarginPct(),
                Boolean.TRUE.equals(req.requireApproval()),
                op);
        inTx(() -> {
            admin.saveGuardrail(cmd);
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("scope", String.valueOf(req.scope()));
            d.put("maxDropPct", String.valueOf(req.maxDropPct()));
            d.put("requireApproval", cmd.requireApproval());
            audit(op, "product:price:guardrail", "PRICE_GUARDRAIL", req.scope() + ":" + scopeId, d, null, http);
            return null;
        });
    }

    @Operation(summary = "划线价证据：区间内每日价、参考价与 MSRP 依据（默认近 90 天）")
    @RequirePermission(Permissions.PRODUCT_PRICE)
    @GetMapping("/offers/{offerId}/strike-evidence")
    PriceStrikeEvidenceResponse strikeEvidence(
            @PathVariable String offerId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        PriceAdminApi.StrikeEvidenceView v = admin.getStrikeEvidence(parse(offerId), from, to);
        return new PriceStrikeEvidenceResponse(
                String.valueOf(v.offerId()),
                PriceMoney.of(v.strikePrice()),
                v.strikeType(),
                reference(v.reference()),
                v.msrp().stream()
                        .map(m -> new PriceMsrpEvidenceItem(
                                String.valueOf(m.priceId()),
                                PriceMoney.of(m.amount()),
                                m.evidenceRef(),
                                m.verifyStatus(),
                                m.verifiedBy() == null ? null : String.valueOf(m.verifiedBy()),
                                m.verifiedAt(),
                                m.validUntil(),
                                m.submittedAt()))
                        .toList(),
                v.daily().stream()
                        .map(d -> new PriceDailyItem(
                                d.bizDate(),
                                PriceMoney.of(d.effectivePrice()),
                                PriceMoney.of(d.regularPrice()),
                                d.onSale(),
                                d.onShelf(),
                                d.unitsSold().toPlainString()))
                        .toList());
    }

    // ---------- 转换 ----------

    private <T> T inTx(Supplier<T> work) {
        return tx.execute(s -> work.get());
    }

    private void audit(
            long op,
            String action,
            String targetType,
            String targetId,
            Map<String, Object> detail,
            String reason,
            HttpServletRequest http) {
        // 改价单按 requestId 幂等：重放同一请求只记一条审计（审计幂等键 = 动作 + requestId 的哈希，适配 64 字符列）
        String key = "PRICE_REQUEST".equals(targetType) ? Hashes.sha256Hex(action + ":" + targetId) : null;
        audit.record(new AuditApi.AuditRecordCommand(
                key, "ADMIN", op, SELLER, action, targetType, targetId, detail, reason, http.getRemoteAddr()));
    }

    private static Map<String, Object> detail(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put(String.valueOf(kv[i]), kv[i + 1]);
        }
        return m;
    }

    private static PriceSellerApi.ChangePriceCommand command(PriceChangeRequestBody req, long op) {
        if (req.items() == null) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT, "items must not be empty.");
        }
        return new PriceSellerApi.ChangePriceCommand(
                requestId(req.requestId()),
                ChangeSource.FORM,
                req.reason(),
                req.items().stream()
                        .map(i -> new PriceSellerApi.PriceItem(
                                parse(i.offerId()), i.type(), PriceMoney.required(i.amount()), i.startAt(), i.endAt()))
                        .toList(),
                op);
    }

    private static String requestId(String id) {
        if (id == null || id.isBlank() || id.length() > 64) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT, "requestId is required (max 64 characters).");
        }
        return id;
    }

    private static List<PriceItemResultItem> items(List<PriceSellerApi.PriceItemResult> items) {
        return items.stream()
                .map(i -> new PriceItemResultItem(
                        String.valueOf(i.offerId()),
                        i.type(),
                        i.status().name(),
                        i.hits().stream().map(Enum::name).toList(),
                        i.message(),
                        i.changeRequestId() == 0 ? null : String.valueOf(i.changeRequestId())))
                .toList();
    }

    private static PriceChangeResultResponse result(PriceSellerApi.PriceChangeResult r) {
        return new PriceChangeResultResponse(r.requestId(), items(r.items()));
    }

    private static PriceLineItem line(PriceSellerApi.PriceLineView l) {
        return new PriceLineItem(
                String.valueOf(l.priceId()),
                l.type(),
                PriceMoney.of(l.amount()),
                l.startAt(),
                l.endAt(),
                l.status(),
                l.msrpVerifyStatus(),
                l.evidenceRef(),
                String.valueOf(l.createdBy()),
                l.approvedBy() == null ? null : String.valueOf(l.approvedBy()),
                l.createdAt());
    }

    private static PriceReferenceItem reference(PriceSellerApi.ReferencePriceView r) {
        return new PriceReferenceItem(
                PriceMoney.of(r.wasPrice()),
                r.wasDays(),
                r.saleDays90(),
                r.wasEligible(),
                PriceMoney.of(r.msrp()),
                r.computedAt());
    }

    private static long parse(String id) {
        try {
            return Long.parseLong(id);
        } catch (NumberFormatException | NullPointerException e) {
            throw new BizException(CommonError.COMMON_NOT_FOUND);
        }
    }
}
