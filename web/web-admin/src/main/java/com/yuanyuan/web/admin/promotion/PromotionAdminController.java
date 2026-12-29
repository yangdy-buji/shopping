package com.yuanyuan.web.admin.promotion;

import static com.yuanyuan.web.admin.promotion.PromotionAdminDtos.decimal;
import static com.yuanyuan.web.admin.promotion.PromotionAdminDtos.enumOf;
import static com.yuanyuan.web.admin.promotion.PromotionAdminDtos.id;
import static com.yuanyuan.web.admin.promotion.PromotionAdminDtos.money;
import static com.yuanyuan.web.admin.promotion.PromotionAdminDtos.optionalId;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.promotion.api.Bearer;
import com.yuanyuan.promotion.api.CodeKind;
import com.yuanyuan.promotion.api.CouponPurpose;
import com.yuanyuan.promotion.api.CouponType;
import com.yuanyuan.promotion.api.Distribution;
import com.yuanyuan.promotion.api.FreeShippingRule;
import com.yuanyuan.promotion.api.PromotionAdminApi;
import com.yuanyuan.promotion.api.PromotionStatus;
import com.yuanyuan.promotion.api.PromotionType;
import com.yuanyuan.promotion.api.TemplateStatus;
import com.yuanyuan.promotion.api.ThresholdRules;
import com.yuanyuan.promotion.api.Tier;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.Permissions;
import com.yuanyuan.web.admin.promotion.PromotionAdminDtos.PromoCodeBatchItem;
import com.yuanyuan.web.admin.promotion.PromotionAdminDtos.PromoCodeItem;
import com.yuanyuan.web.admin.promotion.PromotionAdminDtos.PromoCouponItem;
import com.yuanyuan.web.admin.promotion.PromotionAdminDtos.PromoGenerateCodesRequest;
import com.yuanyuan.web.admin.promotion.PromotionAdminDtos.PromoIdResponse;
import com.yuanyuan.web.admin.promotion.PromotionAdminDtos.PromoIssueBatchItem;
import com.yuanyuan.web.admin.promotion.PromotionAdminDtos.PromoIssueRequest;
import com.yuanyuan.web.admin.promotion.PromotionAdminDtos.PromoStatsItem;
import com.yuanyuan.web.admin.promotion.PromotionAdminDtos.PromoStatusRequest;
import com.yuanyuan.web.admin.promotion.PromotionAdminDtos.PromoTemplateItem;
import com.yuanyuan.web.admin.promotion.PromotionAdminDtos.PromoTemplateRequest;
import com.yuanyuan.web.admin.promotion.PromotionAdminDtos.PromoVoidRequest;
import com.yuanyuan.web.admin.promotion.PromotionAdminDtos.PromotionItem;
import com.yuanyuan.web.admin.promotion.PromotionAdminDtos.PromotionRequest;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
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
 * 营销中心（管理后台“营销中心”：满减活动、包邮规则、券模板、发券、优惠码、数据；权限 promotion:manage，发券与作废为敏感权限 promotion:issue）。
 * 商家视角 sellerId = 1；写操作与 AuditApi.record 在同一事务（TransactionTemplate），审计 action 形如 promotion:promotion:save。
 */
@Tag(name = "admin-promotion")
@RestController
@RequestMapping("/api/admin/v1/promotion")
class PromotionAdminController {

    static final long SELLER = MerchantApi.SELF_SELLER_ID;

    private final PromotionAdminApi promotions;
    private final AuditApi audit;
    private final TransactionTemplate tx;

    PromotionAdminController(PromotionAdminApi promotions, AuditApi audit, TransactionTemplate tx) {
        this.promotions = promotions;
        this.audit = audit;
        this.tx = tx;
    }

    // ---------------------------------------------------------------- 活动

    @Operation(summary = "活动列表（满减 ORDER_THRESHOLD / 包邮 FREE_SHIPPING；status 按起止时间展示 SCHEDULED / ENDED）")
    @RequirePermission(Permissions.PROMOTION_MANAGE)
    @GetMapping("/promotions")
    PageResult<PromotionItem> listPromotions(
            @RequestParam(required = false) String type,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return promotions
                .listPromotions(
                        new PromotionAdminApi.PromotionQuery(
                                SELLER,
                                enumOf(PromotionType.class, type, "type"),
                                enumOf(PromotionStatus.class, status, "status"),
                                keyword),
                        new PageQuery(page, size))
                .map(PromotionItem::of);
    }

    @Operation(summary = "活动详情")
    @RequirePermission(Permissions.PROMOTION_MANAGE)
    @GetMapping("/promotions/{id}")
    PromotionItem getPromotion(@PathVariable String id) {
        return PromotionItem.of(promotions.getPromotion(SELLER, id(id)));
    }

    @Operation(summary = "新建活动（草稿；带资 PLATFORM 必须设预算；幂等键 requestId 或 Idempotency-Key）")
    @RequirePermission(Permissions.PROMOTION_MANAGE)
    @PostMapping("/promotions")
    PromoIdResponse createPromotion(
            @RequestBody PromotionRequest req,
            @RequestHeader(name = "Idempotency-Key", required = false) String key,
            HttpServletRequest http) {
        return savePromotion(null, req, key, http);
    }

    @Operation(summary = "修改活动（草稿或已暂停）")
    @RequirePermission(Permissions.PROMOTION_MANAGE)
    @PutMapping("/promotions/{id}")
    PromoIdResponse updatePromotion(
            @PathVariable String id,
            @RequestBody PromotionRequest req,
            @RequestHeader(name = "Idempotency-Key", required = false) String key,
            HttpServletRequest http) {
        return savePromotion(id(id), req, key, http);
    }

    private PromoIdResponse savePromotion(Long id, PromotionRequest req, String key, HttpServletRequest http) {
        long operator = Auth.admin(http).accountId();
        PromotionType type = enumOf(PromotionType.class, req.type(), "type");
        ThresholdRules tiers = req.tiers() == null
                ? null
                : new ThresholdRules(req.tiers().stream()
                        .map(t -> new Tier(money(t.threshold()), money(t.discount())))
                        .toList());
        FreeShippingRule fs = type == PromotionType.FREE_SHIPPING
                ? new FreeShippingRule(
                        money(req.freeShippingThreshold()),
                        req.shippingMethods() == null ? Set.of() : Set.copyOf(req.shippingMethods()))
                : null;
        PromotionAdminApi.PromotionUpsertCommand cmd = new PromotionAdminApi.PromotionUpsertCommand(
                req.requestId() != null ? req.requestId() : key,
                id,
                SELLER,
                type,
                req.name(),
                req.scope() == null ? null : req.scope().toRule(),
                type == PromotionType.ORDER_THRESHOLD ? tiers : null,
                fs,
                null,
                req.includeSalePrice() == null || req.includeSalePrice(),
                false,
                null,
                req.termsVersion(),
                req.startAt(),
                req.endAt(),
                money(req.budget()),
                enumOf(Bearer.class, req.bearer(), "bearer"),
                operator);
        Long saved = audited(
                http,
                "promotion:promotion:save",
                "PROMOTION",
                id,
                Map.of("type", String.valueOf(type)),
                () -> promotions.savePromotion(cmd));
        return new PromoIdResponse(String.valueOf(saved));
    }

    @Operation(summary = "上线（ACTIVE；开始时间在未来时展示为 SCHEDULED）/ 暂停（PAUSED）/ 结束（ENDED）")
    @RequirePermission(Permissions.PROMOTION_MANAGE)
    @PostMapping("/promotions/{id}/status")
    void changePromotionStatus(@PathVariable String id, @RequestBody PromoStatusRequest req, HttpServletRequest http) {
        long pid = id(id);
        PromotionStatus target = enumOf(PromotionStatus.class, req.status(), "status");
        if (target == null) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webAdmin.statusIsRequired"));
        }
        long operator = Auth.admin(http).accountId();
        audited(http, "promotion:promotion:status", "PROMOTION", pid, Map.of("status", target.name()), () -> {
            promotions.changePromotionStatus(SELLER, pid, target, operator);
            return pid;
        });
    }

    // ---------------------------------------------------------------- 券模板

    @Operation(summary = "券模板列表（含运费券 SHIPPING_OFF 与赔付券模板）")
    @RequirePermission(Permissions.PROMOTION_MANAGE)
    @GetMapping("/templates")
    PageResult<PromoTemplateItem> listTemplates(
            @RequestParam(required = false) String type,
            @RequestParam(required = false) String distribution,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return promotions
                .listTemplates(
                        new PromotionAdminApi.TemplateQuery(
                                SELLER,
                                enumOf(CouponType.class, type, "type"),
                                enumOf(Distribution.class, distribution, "distribution"),
                                enumOf(TemplateStatus.class, status, "status"),
                                keyword),
                        new PageQuery(page, size))
                .map(PromoTemplateItem::of);
    }

    @Operation(summary = "券模板详情")
    @RequirePermission(Permissions.PROMOTION_MANAGE)
    @GetMapping("/templates/{id}")
    PromoTemplateItem getTemplate(@PathVariable String id) {
        return PromoTemplateItem.of(promotions.getTemplate(SELLER, id(id)));
    }

    @Operation(summary = "新建券模板（草稿）")
    @RequirePermission(Permissions.PROMOTION_MANAGE)
    @PostMapping("/templates")
    PromoIdResponse createTemplate(
            @RequestBody PromoTemplateRequest req,
            @RequestHeader(name = "Idempotency-Key", required = false) String key,
            HttpServletRequest http) {
        return saveTemplate(null, req, key, http);
    }

    @Operation(summary = "修改券模板（草稿或已暂停）")
    @RequirePermission(Permissions.PROMOTION_MANAGE)
    @PutMapping("/templates/{id}")
    PromoIdResponse updateTemplate(
            @PathVariable String id,
            @RequestBody PromoTemplateRequest req,
            @RequestHeader(name = "Idempotency-Key", required = false) String key,
            HttpServletRequest http) {
        return saveTemplate(id(id), req, key, http);
    }

    private PromoIdResponse saveTemplate(Long id, PromoTemplateRequest req, String key, HttpServletRequest http) {
        long operator = Auth.admin(http).accountId();
        CouponType type = enumOf(CouponType.class, req.type(), "type");
        PromotionAdminApi.CouponTemplateUpsertCommand cmd = new PromotionAdminApi.CouponTemplateUpsertCommand(
                req.requestId() != null ? req.requestId() : key,
                id,
                SELLER,
                req.name(),
                type,
                enumOf(CouponPurpose.class, req.purpose(), "purpose"),
                money(req.faceValue()),
                decimal(req.percentOff()),
                money(req.maxDiscount()),
                money(req.threshold()),
                req.scope() == null ? null : req.scope().toRule(),
                req.validity(),
                req.totalQuantity(),
                req.perUserLimit() == null ? 1 : req.perUserLimit(),
                enumOf(Distribution.class, req.distribution(), "distribution"),
                req.audience(),
                req.stackWithThreshold() == null || req.stackWithThreshold(),
                req.returnOnRefund() == null || req.returnOnRefund(),
                money(req.budget()),
                req.termsVersion(),
                enumOf(Bearer.class, req.bearer(), "bearer"),
                operator,
                Boolean.TRUE.equals(req.crossSeller()));
        Long saved = audited(
                http,
                "promotion:template:save",
                "COUPON_TEMPLATE",
                id,
                Map.of("type", String.valueOf(type)),
                () -> promotions.saveTemplate(cmd));
        return new PromoIdResponse(String.valueOf(saved));
    }

    @Operation(summary = "券模板上线 / 暂停 / 结束")
    @RequirePermission(Permissions.PROMOTION_MANAGE)
    @PostMapping("/templates/{id}/status")
    void changeTemplateStatus(@PathVariable String id, @RequestBody PromoStatusRequest req, HttpServletRequest http) {
        long tid = id(id);
        TemplateStatus target = enumOf(TemplateStatus.class, req.status(), "status");
        if (target == null) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "webAdmin.statusIsRequired"));
        }
        long operator = Auth.admin(http).accountId();
        audited(http, "promotion:template:status", "COUPON_TEMPLATE", tid, Map.of("status", target.name()), () -> {
            promotions.changeTemplateStatus(SELLER, tid, target, operator);
            return tid;
        });
    }

    // ---------------------------------------------------------------- 发券与券

    @Operation(summary = "发券：名单批量（异步，返回批次状态）或客服单张补发（同步）；幂等键 batchNo")
    @RequirePermission(Permissions.PROMOTION_ISSUE)
    @PostMapping("/issues")
    PromoIssueBatchItem issue(@RequestBody PromoIssueRequest req, HttpServletRequest http) {
        long operator = Auth.admin(http).accountId();
        PromotionAdminApi.IssueTarget target;
        if (req.buyerId() != null && !req.buyerId().isBlank()) {
            target = new PromotionAdminApi.IssueTarget.Single(id(req.buyerId()), req.caseNo());
        } else if (req.fileKey() != null && !req.fileKey().isBlank()) {
            target =
                    new PromotionAdminApi.IssueTarget.UploadedFile(req.fileKey().trim());
        } else {
            target = new PromotionAdminApi.IssueTarget.BuyerList(
                    req.buyerIds() == null
                            ? List.of()
                            : req.buyerIds().stream()
                                    .map(PromotionAdminDtos::id)
                                    .toList());
        }
        PromotionAdminApi.IssueCommand cmd = new PromotionAdminApi.IssueCommand(
                req.batchNo(),
                SELLER,
                id(req.templateId()),
                target,
                Boolean.TRUE.equals(req.notifyByEmail()),
                operator);
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("templateId", req.templateId());
        detail.put("caseNo", req.caseNo());
        detail.put("fileKey", req.fileKey());
        return PromoIssueBatchItem.of(audited(
                http, "promotion:coupon:issue", "ISSUE_BATCH", req.batchNo(), detail, () -> promotions.issue(cmd)));
    }

    @Operation(summary = "发券批次状态")
    @RequirePermission(Permissions.PROMOTION_ISSUE)
    @GetMapping("/issues/{batchNo}")
    PromoIssueBatchItem getIssue(@PathVariable String batchNo) {
        return PromoIssueBatchItem.of(promotions.getIssueBatch(SELLER, batchNo));
    }

    @Operation(summary = "按买家或模板查券")
    @RequirePermission(Permissions.PROMOTION_MANAGE)
    @GetMapping("/coupons")
    PageResult<PromoCouponItem> coupons(
            @RequestParam(required = false) String buyerId,
            @RequestParam(required = false) String templateId,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return promotions
                .listCoupons(SELLER, optionalId(buyerId), optionalId(templateId), new PageQuery(page, size))
                .map(PromoCouponItem::of);
    }

    @Operation(summary = "作废券（已使用或锁定中 PROMO_COUPON_STATE）")
    @RequirePermission(Permissions.PROMOTION_ISSUE)
    @PostMapping("/coupons/{couponId}/void")
    void voidCoupon(
            @PathVariable String couponId,
            @RequestBody(required = false) PromoVoidRequest req,
            HttpServletRequest http) {
        long cid = id(couponId);
        long operator = Auth.admin(http).accountId();
        String reason = req == null ? null : req.reason();
        audited(http, "promotion:coupon:void", "COUPON", cid, Map.of("reason", reason == null ? "" : reason), () -> {
            promotions.voidCoupon(SELLER, cid, reason, operator);
            return cid;
        });
    }

    // ---------------------------------------------------------------- 优惠码

    @Operation(summary = "生成一次性码（ONE_TIME，批量）或创建通用码（PUBLIC）；幂等键 batchNo")
    @RequirePermission(Permissions.PROMOTION_MANAGE)
    @PostMapping("/codes")
    PromoCodeBatchItem generateCodes(@RequestBody PromoGenerateCodesRequest req, HttpServletRequest http) {
        long operator = Auth.admin(http).accountId();
        PromotionAdminApi.GenerateCodesCommand cmd = new PromotionAdminApi.GenerateCodesCommand(
                req.batchNo(),
                SELLER,
                id(req.templateId()),
                enumOf(CodeKind.class, req.kind(), "kind"),
                req.publicCode(),
                req.count(),
                req.maxRedemptions(),
                money(req.budget()),
                operator);
        PromotionAdminApi.CodeBatchView v = audited(
                http,
                "promotion:code:generate",
                "CODE_BATCH",
                req.batchNo(),
                Map.of("kind", String.valueOf(req.kind())),
                () -> promotions.generateCodes(cmd));
        return new PromoCodeBatchItem(v.batchNo(), v.count(), v.downloadUrl());
    }

    @Operation(summary = "模板下的优惠码")
    @RequirePermission(Permissions.PROMOTION_MANAGE)
    @GetMapping("/codes")
    PageResult<PromoCodeItem> listCodes(
            @RequestParam(required = false) String templateId,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return promotions
                .listCodes(SELLER, optionalId(templateId), new PageQuery(page, size))
                .map(PromoCodeItem::of);
    }

    @Operation(summary = "一次性码批次下载（CSV）")
    @RequirePermission(Permissions.PROMOTION_MANAGE)
    @GetMapping("/code-batches/{batchNo}/codes.csv")
    ResponseEntity<String> downloadCodes(@PathVariable String batchNo, HttpServletRequest http) {
        List<String> codes = promotions.listBatchCodes(SELLER, batchNo);
        audited(http, "promotion:code:download", "CODE_BATCH", batchNo, Map.of("count", codes.size()), () -> batchNo);
        StringBuilder sb = new StringBuilder("code\n");
        codes.forEach(c -> sb.append(c).append('\n'));
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType("text/csv"))
                .header(
                        HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"codes-" + batchNo.replaceAll("[^A-Za-z0-9_-]", "") + ".csv\"")
                .body(sb.toString());
    }

    @Operation(summary = "停用优惠码")
    @RequirePermission(Permissions.PROMOTION_MANAGE)
    @PostMapping("/codes/{codeId}/disable")
    void disableCode(@PathVariable String codeId, HttpServletRequest http) {
        long cid = id(codeId);
        long operator = Auth.admin(http).accountId();
        audited(http, "promotion:code:disable", "PROMO_CODE", cid, Map.of(), () -> {
            promotions.disableCode(SELLER, cid, operator);
            return cid;
        });
    }

    // ---------------------------------------------------------------- 数据

    @Operation(summary = "营销数据：refType = PROMOTION / COUPON_TEMPLATE / PROMO_CODE，日期按站点业务日")
    @RequirePermission(Permissions.PROMOTION_MANAGE)
    @GetMapping("/stats")
    PromoStatsItem stats(
            @RequestParam String refType,
            @RequestParam(required = false) String refId,
            @RequestParam(required = false) LocalDate from,
            @RequestParam(required = false) LocalDate to) {
        return PromoStatsItem.of(
                promotions.stats(new PromotionAdminApi.StatsQuery(SELLER, refType, optionalId(refId), from, to)));
    }

    private <T> T audited(
            HttpServletRequest http,
            String action,
            String targetType,
            Object targetId,
            Map<String, Object> detail,
            Supplier<T> work) {
        long operator = Auth.admin(http).accountId();
        return tx.execute(status -> {
            T result = work.get();
            Object target = targetId != null ? targetId : result;
            audit.record(new AuditApi.AuditRecordCommand(
                    null,
                    "ADMIN",
                    operator,
                    SELLER,
                    action,
                    targetType,
                    String.valueOf(target),
                    detail,
                    null,
                    http.getRemoteAddr()));
            return result;
        });
    }
}
