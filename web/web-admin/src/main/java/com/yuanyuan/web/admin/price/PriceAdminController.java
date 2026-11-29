package com.yuanyuan.web.admin.price;

import static com.yuanyuan.web.admin.price.PriceAdminDtos.command;
import static com.yuanyuan.web.admin.price.PriceAdminDtos.hintText;
import static com.yuanyuan.web.admin.price.PriceAdminDtos.items;
import static com.yuanyuan.web.admin.price.PriceAdminDtos.parse;
import static com.yuanyuan.web.admin.price.PriceAdminDtos.reference;
import static com.yuanyuan.web.admin.price.PriceAdminDtos.requestId;
import static com.yuanyuan.web.admin.price.PriceAdminDtos.result;

import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.common.i18n.ShopMessages;
import com.yuanyuan.common.storage.ObjectStorage;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.product.api.PriceAdminApi;
import com.yuanyuan.product.api.PriceQueryApi;
import com.yuanyuan.product.api.PriceSellerApi;
import com.yuanyuan.user.api.AdminAccountApi;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.Permissions;
import com.yuanyuan.web.admin.price.PriceAdminDtos.PriceApprovalItem;
import com.yuanyuan.web.admin.price.PriceAdminDtos.PriceChangeRequestBody;
import com.yuanyuan.web.admin.price.PriceAdminDtos.PriceChangeResultResponse;
import com.yuanyuan.web.admin.price.PriceAdminDtos.PriceDailyItem;
import com.yuanyuan.web.admin.price.PriceAdminDtos.PriceDecisionRequest;
import com.yuanyuan.web.admin.price.PriceAdminDtos.PriceEffectiveItem;
import com.yuanyuan.web.admin.price.PriceAdminDtos.PriceGuardrailItem;
import com.yuanyuan.web.admin.price.PriceAdminDtos.PriceGuardrailRequest;
import com.yuanyuan.web.admin.price.PriceAdminDtos.PriceIdResponse;
import com.yuanyuan.web.admin.price.PriceAdminDtos.PriceLogItem;
import com.yuanyuan.web.admin.price.PriceAdminDtos.PriceMsrpEvidenceItem;
import com.yuanyuan.web.admin.price.PriceAdminDtos.PriceMsrpEvidenceTicket;
import com.yuanyuan.web.admin.price.PriceAdminDtos.PriceMsrpEvidenceUploadRequest;
import com.yuanyuan.web.admin.price.PriceAdminDtos.PriceMsrpEvidenceUrl;
import com.yuanyuan.web.admin.price.PriceAdminDtos.PriceMsrpEvidenceUrlRequest;
import com.yuanyuan.web.admin.price.PriceAdminDtos.PriceMsrpPendingItem;
import com.yuanyuan.web.admin.price.PriceAdminDtos.PriceMsrpRequest;
import com.yuanyuan.web.admin.price.PriceAdminDtos.PriceOfferOverview;
import com.yuanyuan.web.admin.price.PriceAdminDtos.PricePreviewResponse;
import com.yuanyuan.web.admin.price.PriceAdminDtos.PriceSaleRequest;
import com.yuanyuan.web.admin.price.PriceAdminDtos.PriceStrikeEvidenceResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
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
    private final ObjectStorage storage;
    private final ShopMessages messages;
    private final AdminAccountApi accounts;

    PriceAdminController(
            PriceSellerApi seller,
            PriceAdminApi admin,
            PriceQueryApi query,
            AuditApi audit,
            TransactionTemplate tx,
            ObjectStorage storage,
            ShopMessages messages,
            AdminAccountApi accounts) {
        this.accounts = accounts;
        this.storage = storage;
        this.messages = messages;
        this.seller = seller;
        this.admin = admin;
        this.query = query;
        this.audit = audit;
        this.tx = tx;
    }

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
                v.lines().stream().map(PriceAdminDtos::line).toList(),
                reference(v.reference()));
    }

    @Operation(summary = "改价日志")
    @RequirePermission(Permissions.PRODUCT_PRICE)
    @GetMapping("/offers/{offerId}/logs")
    PageResult<PriceLogItem> logs(
            @PathVariable String offerId,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        OperatorNames names = new OperatorNames(accounts);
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
                        names.of(l.operatorId()),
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
            return result(r, hintText(messages));
        });
    }

    @Operation(summary = "批量改价预览（不落库）")
    @RequirePermission(Permissions.PRODUCT_PRICE)
    @PostMapping("/changes/preview")
    PricePreviewResponse preview(@RequestBody PriceChangeRequestBody req, HttpServletRequest http) {
        PriceSellerApi.BatchPricePreview p =
                seller.previewBatch(SELLER, command(req, Auth.admin(http).accountId()));
        return new PricePreviewResponse(
                p.affectedOffers(), p.avgChangePct().toPlainString(), items(p.flagged(), hintText(messages)));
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
            return result(r, hintText(messages));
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

    @Operation(operationId = "priceMsrpEvidenceUpload", summary = "MSRP 依据文件上传（预签名 PUT，私有；pdf / 图片 ≤ 10 MB）")
    @RequirePermission(Permissions.PRODUCT_PRICE)
    @PostMapping("/msrp/evidence-uploads")
    PriceMsrpEvidenceTicket msrpEvidenceUpload(@RequestBody PriceMsrpEvidenceUploadRequest req) {
        return MsrpEvidenceFiles.presignUpload(storage, parse(req.offerId()), req.contentType(), req.contentLength());
    }

    @Operation(operationId = "priceMsrpEvidenceUrl", summary = "查看 MSRP 依据文件（10 分钟签名地址；记审计）")
    @RequirePermission(Permissions.PRODUCT_PRICE)
    @PostMapping("/msrp/{priceId}/evidence-url")
    PriceMsrpEvidenceUrl msrpEvidenceUrl(
            @PathVariable String priceId, @RequestBody PriceMsrpEvidenceUrlRequest req, HttpServletRequest http) {
        long op = Auth.admin(http).accountId();
        String url = MsrpEvidenceFiles.presignGet(storage, req.fileKey());
        audit(
                op,
                "product:price:msrp:evidence-view",
                "OFFER_PRICE",
                priceId,
                detail("fileKey", req.fileKey()),
                null,
                http);
        return new PriceMsrpEvidenceUrl(url);
    }

    @Operation(summary = "提交 MSRP（须附依据），待核验")
    @RequirePermission(Permissions.PRODUCT_PRICE)
    @PostMapping("/msrp")
    @ResponseStatus(HttpStatus.CREATED)
    PriceIdResponse submitMsrp(@RequestBody PriceMsrpRequest req, HttpServletRequest http) {
        long op = Auth.admin(http).accountId();
        MsrpEvidenceFiles.checkRef(parse(req.offerId()), req.evidenceRef());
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

    @Operation(operationId = "priceListPendingMsrp", summary = "待核验的 MSRP（最早提交的在前）")
    @RequirePermission(Permissions.PRODUCT_PRICE)
    @GetMapping("/msrp/pending")
    PageResult<PriceMsrpPendingItem> pendingMsrp(
            @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "20") int size) {
        return admin.listPendingMsrp(new PageQuery(page, size))
                .map(r -> new PriceMsrpPendingItem(
                        String.valueOf(r.priceId()),
                        String.valueOf(r.offerId()),
                        String.valueOf(r.productId()),
                        PriceMoney.of(r.amount()),
                        r.evidenceRef(),
                        String.valueOf(r.createdBy()),
                        r.createdAt()));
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
}
