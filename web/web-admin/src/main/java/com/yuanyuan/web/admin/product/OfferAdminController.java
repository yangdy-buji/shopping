package com.yuanyuan.web.admin.product;

import static com.yuanyuan.web.admin.product.ProductAdminSupport.SELLER;
import static com.yuanyuan.web.admin.product.ProductAdminSupport.id;
import static com.yuanyuan.web.admin.product.ProductAdminSupport.ids;
import static com.yuanyuan.web.admin.product.ProductAdminSupport.optId;
import static com.yuanyuan.web.admin.product.ProductAdminSupport.str;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.inventory.api.StockQueryApi;
import com.yuanyuan.product.api.CatalogAdminApi;
import com.yuanyuan.product.api.ContentReviewStatus;
import com.yuanyuan.product.api.CreatedVia;
import com.yuanyuan.product.api.ItemCondition;
import com.yuanyuan.product.api.OfferSellerApi;
import com.yuanyuan.product.api.OfferStatus;
import com.yuanyuan.product.api.PriceQueryApi;
import com.yuanyuan.product.api.ProductError;
import com.yuanyuan.product.api.ReturnPolicy;
import com.yuanyuan.product.api.SaleMode;
import com.yuanyuan.product.api.ShelfBlocker;
import com.yuanyuan.product.api.ValidationIssue;
import com.yuanyuan.product.api.WarrantyView;
import com.yuanyuan.user.api.Permissions;
import com.yuanyuan.web.admin.price.PriceMoney;
import com.yuanyuan.web.admin.product.ProductAdminSupport.BatchResponse;
import com.yuanyuan.web.admin.product.ProductAdminSupport.IdResponse;
import com.yuanyuan.web.admin.product.ProductAdminSupport.OfferIdsRequest;
import com.yuanyuan.web.admin.product.ProductLibraryDtos.ProductItem;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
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
 * 商品管理（管理后台 #28 商品列表、#29 商品编辑）：商家视角（sellerId = 1）的 offer、上下架、保修条款、品牌授权提交。
 * 编辑页展示的“上架前置条件未满足的原因”与上架执行共用商品模块的同一判定（OfferShelfPolicy）。价格在“价格管理”页（/prices）。
 */
@Tag(name = "admin-offer")
@RestController
@RequestMapping("/api/admin/v1/offers")
class OfferAdminController {

    private final OfferSellerApi offers;
    private final ProductAdminSupport support;
    private final AdminTexts texts;
    private final PriceQueryApi priceQuery;
    private final StockQueryApi stocks;

    OfferAdminController(
            OfferSellerApi offers,
            ProductAdminSupport support,
            AdminTexts texts,
            PriceQueryApi priceQuery,
            StockQueryApi stocks) {
        this.priceQuery = priceQuery;
        this.stocks = stocks;
        this.offers = offers;
        this.support = support;
        this.texts = texts;
    }

    record OfferItem(
            String offerId,
            String productId,
            String submissionId,
            String sellerSku,
            String title,
            String mainImage,
            OfferStatus status,
            ContentReviewStatus contentReviewStatus,
            String contentReviewNote,
            boolean publishIntent,
            boolean giftOnly,
            FulfillmentType fulfillmentType,
            String banReason,
            Instant onShelfAt,
            Instant updatedAt,
            int version,
            PriceMoney unitPrice,
            BigDecimal available,
            String familyId,
            String familyName) {
        /**
         * 列表行；unitPrice 为当前有效单价（没有价格为空），available 为各仓可售合计（没有库存行为空）。后台验收 2026-12-18 D4：
         * 列表直接看价格与库存，不用分别去价格页、库存页；familyId / familyName 为所属款，列表按款合并同款的各个规格。
         */
        static OfferItem of(CatalogAdminApi.OfferListItemView o) {
            return of(o, null, null);
        }

        static OfferItem of(CatalogAdminApi.OfferListItemView o, PriceMoney unitPrice, BigDecimal available) {
            return new OfferItem(
                    String.valueOf(o.offerId()),
                    str(o.productId()),
                    str(o.submissionId()),
                    o.sellerSku(),
                    o.title(),
                    o.mainImage(),
                    o.status(),
                    o.contentReviewStatus(),
                    o.contentReviewNote(),
                    o.publishIntent(),
                    o.giftOnly(),
                    o.fulfillmentType(),
                    o.banReason(),
                    o.onShelfAt(),
                    o.updatedAt(),
                    o.version(),
                    unitPrice,
                    available,
                    str(o.familyId()),
                    o.familyName());
        }
    }

    record OfferDetail(
            String offerId,
            String productId,
            String familyId,
            String submissionId,
            String sellerSku,
            ItemCondition condition,
            SaleMode saleMode,
            FulfillmentType fulfillmentType,
            Map<String, Object> fulfillmentConfig,
            List<DeliveryBy> deliveryModes,
            String freightTemplateId,
            Integer handlingDays,
            String warrantyTermsId,
            ReturnPolicy returnPolicy,
            boolean giftOnly,
            String titleSuffix,
            OfferStatus status,
            String banReason,
            ContentReviewStatus contentReviewStatus,
            String contentReviewNote,
            boolean publishIntent,
            CreatedVia createdVia,
            Instant onShelfAt,
            int version,
            ProductItem product,
            List<ShelfBlocker> blockers,
            boolean notSearchable,
            boolean priceHidden) {}

    record SaveOfferRequest(
            String requestId,
            Integer version,
            String productId,
            String submissionId,
            @NotBlank String sellerSku,
            ItemCondition condition,
            SaleMode saleMode,
            @NotBlank String fulfillmentType,
            Map<String, Object> fulfillmentConfig,
            List<String> deliveryModes,
            String freightTemplateId,
            Integer handlingDays,
            String warrantyTermsId,
            ReturnPolicy returnPolicy,
            Boolean giftOnly,
            String titleSuffix,
            Boolean publishNow,
            Boolean publishIntent) {

        OfferSellerApi.SaveOfferCommand toApi(Long offerId) {
            return new OfferSellerApi.SaveOfferCommand(
                    requestId,
                    offerId,
                    version,
                    optId(productId),
                    optId(submissionId),
                    sellerSku,
                    condition,
                    saleMode,
                    fulfillmentType(fulfillmentType),
                    fulfillmentConfig,
                    deliveryModes(deliveryModes),
                    optId(freightTemplateId),
                    handlingDays,
                    optId(warrantyTermsId),
                    returnPolicy,
                    Boolean.TRUE.equals(giftOnly),
                    titleSuffix,
                    CreatedVia.FORM,
                    Boolean.TRUE.equals(publishNow),
                    Boolean.TRUE.equals(publishIntent));
        }

        private static FulfillmentType fulfillmentType(String value) {
            return FulfillmentType.parse(value)
                    .orElseThrow(() -> new BizException(
                            ProductError.PRODUCT_NOT_SUPPORTED_YET,
                            MessageText.variant(
                                    ProductError.PRODUCT_NOT_SUPPORTED_YET,
                                    "webAdmin.thisFulfillmentTypeIsntAvailable")));
        }

        private static List<DeliveryBy> deliveryModes(List<String> values) {
            if (values == null) {
                return null;
            }
            return values.stream()
                    .map(v -> DeliveryBy.parse(v)
                            .orElseThrow(() -> new BizException(
                                    CommonError.COMMON_INVALID_ARGUMENT,
                                    MessageText.variant(
                                            CommonError.COMMON_INVALID_ARGUMENT,
                                            "webAdmin.deliveryModesMustBePLATFORM"))))
                    .toList();
        }
    }

    record SaveOfferResponse(String offerId, int version, List<ValidationIssue> issues, boolean onShelf) {
        static SaveOfferResponse of(AdminTexts texts, OfferSellerApi.SaveOfferResult r) {
            return new SaveOfferResponse(
                    String.valueOf(r.offerId()), r.version(), texts.issues(r.issues()), r.onShelf());
        }
    }

    @Operation(summary = "商品列表（状态、审核状态、类目、关键词：SKU / 标题）")
    @RequirePermission(Permissions.PRODUCT_OFFER)
    @GetMapping
    PageResult<OfferItem> list(
            @RequestParam(required = false) OfferStatus status,
            @RequestParam(required = false) ContentReviewStatus contentReviewStatus,
            @RequestParam(required = false) String productId,
            @RequestParam(required = false) String categoryId,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String tag,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        PageResult<CatalogAdminApi.OfferListItemView> rows = offers.listOffers(
                SELLER,
                new CatalogAdminApi.OfferQuery(
                        status, contentReviewStatus, optId(productId), optId(categoryId), keyword, SELLER, tag),
                new PageQuery(page, size));
        List<Long> ids = rows.items().stream()
                .map(CatalogAdminApi.OfferListItemView::offerId)
                .toList();
        Map<Long, PriceMoney> prices = new HashMap<>();
        Map<Long, BigDecimal> stock = new HashMap<>();
        if (!ids.isEmpty()) {
            prices.putAll(prices(ids));
            stocks.batchGetStock(ids).forEach(s -> stock.put(s.offerId(), s.totalAvailable()));
        }
        return rows.map(o -> OfferItem.of(o, prices.get(o.offerId()), stock.get(o.offerId())));
    }

    /** 当前有效单价；价格模块单次最多 200 个 offer，列表每页不超过它。 */
    private Map<Long, PriceMoney> prices(List<Long> ids) {
        Map<Long, PriceMoney> out = new HashMap<>();
        priceQuery
                .getEffectivePrices(new PriceQueryApi.EffectivePriceQuery(
                        ids.stream()
                                .map(id -> new PriceQueryApi.OfferQty(id, Quantity.of(1)))
                                .toList(),
                        null,
                        null,
                        null,
                        false))
                .forEach(p -> out.put(p.offerId(), PriceMoney.of(p.unitPrice())));
        return out;
    }

    @Operation(summary = "商品编辑页数据（含上架前置条件未满足的原因）")
    @RequirePermission(Permissions.PRODUCT_OFFER)
    @GetMapping("/{offerId}")
    OfferDetail get(@PathVariable String offerId) {
        OfferSellerApi.OfferEditView o = offers.getOfferForEdit(SELLER, id(offerId));
        return new OfferDetail(
                String.valueOf(o.offerId()),
                str(o.productId()),
                str(o.familyId()),
                str(o.submissionId()),
                o.sellerSku(),
                o.condition(),
                o.saleMode(),
                o.fulfillmentType(),
                o.fulfillmentConfig(),
                o.deliveryModes(),
                str(o.freightTemplateId()),
                o.handlingDays(),
                str(o.warrantyTermsId()),
                o.returnPolicy(),
                o.giftOnly(),
                o.titleSuffix(),
                o.status(),
                o.banReason(),
                o.contentReviewStatus(),
                o.contentReviewNote(),
                o.publishIntent(),
                o.createdVia(),
                o.onShelfAt(),
                o.version(),
                o.product() == null ? null : ProductItem.of(o.product()),
                texts.blockers(o.blockers()),
                o.notSearchable(),
                o.priceHidden());
    }

    @Operation(summary = "新建 offer（productId 为匹配到的产品，或 submissionId 关联待审核产品）；requestId 幂等")
    @RequirePermission(Permissions.PRODUCT_OFFER)
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    SaveOfferResponse create(@Valid @RequestBody SaveOfferRequest req, HttpServletRequest http) {
        return SaveOfferResponse.of(
                texts,
                support.audited(
                        http,
                        "product:offer:save",
                        "OFFER",
                        OfferSellerApi.SaveOfferResult::offerId,
                        Map.of("sellerSku", req.sellerSku()),
                        () -> offers.saveOffer(SELLER, req.toApi(null))));
    }

    @Operation(summary = "编辑 offer（version 乐观锁；交易配置即时生效，只影响之后的订单）")
    @RequirePermission(Permissions.PRODUCT_OFFER)
    @PutMapping("/{offerId}")
    SaveOfferResponse update(
            @PathVariable String offerId, @Valid @RequestBody SaveOfferRequest req, HttpServletRequest http) {
        return SaveOfferResponse.of(
                texts,
                support.audited(
                        http,
                        "product:offer:save",
                        "OFFER",
                        r -> offerId,
                        Map.of("sellerSku", req.sellerSku()),
                        () -> offers.saveOffer(SELLER, req.toApi(id(offerId)))));
    }

    @Operation(summary = "上架（逐个判定前置条件，不满足的进 failed）")
    @RequirePermission(Permissions.PRODUCT_OFFER)
    @PostMapping("/on-shelf")
    BatchResponse onShelf(@RequestBody OfferIdsRequest req, HttpServletRequest http) {
        return texts.batch(support.audited(
                http,
                "product:offer:on-shelf",
                "OFFER",
                r -> String.join(",", req.offerIds()),
                Map.of(),
                () -> offers.onShelf(SELLER, ids(req.offerIds()))));
    }

    @Operation(summary = "下架")
    @RequirePermission(Permissions.PRODUCT_OFFER)
    @PostMapping("/off-shelf")
    BatchResponse offShelf(@RequestBody OfferIdsRequest req, HttpServletRequest http) {
        return texts.batch(support.audited(
                http,
                "product:offer:off-shelf",
                "OFFER",
                r -> String.join(",", req.offerIds()),
                req.reason() == null ? Map.of() : Map.of("reason", req.reason()),
                () -> offers.offShelf(SELLER, ids(req.offerIds()), req.reason())));
    }

    @Operation(operationId = "deleteOffers", summary = "删除商品（在售、封禁、待审核的进 failed；产品没有其他商品时一并删除）")
    @RequirePermission(Permissions.PRODUCT_OFFER)
    @PostMapping("/delete")
    BatchResponse delete(@RequestBody OfferIdsRequest req, HttpServletRequest http) {
        long op = support.operator(http);
        return texts.batch(support.audited(
                http,
                "product:offer:delete",
                "OFFER",
                r -> String.join(",", req.offerIds()),
                Map.of(),
                () -> offers.deleteOffers(SELLER, ids(req.offerIds()), op)));
    }

    record UpdateCapabilitiesRequest(boolean notSearchable, boolean priceHidden, int expectedVersion) {}

    record UpdateCapabilitiesResponse(int version) {}

    @Operation(operationId = "updateOfferCapabilities", summary = "设置不可搜索 / 隐藏价格（按 version 条件更新，记审计）")
    @RequirePermission(Permissions.PRODUCT_OFFER_CAPABILITY)
    @PutMapping("/{offerId}/capabilities")
    UpdateCapabilitiesResponse updateCapabilities(
            @PathVariable String offerId, @RequestBody UpdateCapabilitiesRequest req, HttpServletRequest http) {
        int version = support.audited(
                http,
                "product:offer:capabilities",
                "OFFER",
                r -> offerId,
                Map.of("notSearchable", req.notSearchable(), "priceHidden", req.priceHidden()),
                () -> offers.updateCapabilities(
                        SELLER,
                        new OfferSellerApi.UpdateCapabilitiesCommand(
                                id(offerId), req.notSearchable(), req.priceHidden(), req.expectedVersion())));
        return new UpdateCapabilitiesResponse(version);
    }

    // ---------- 保修条款 ----------

    record WarrantyItem(String termsId, String name, int durationDays, String coverage, int version) {
        static WarrantyItem of(WarrantyView w) {
            return new WarrantyItem(String.valueOf(w.termsId()), w.name(), w.durationDays(), w.coverage(), w.version());
        }
    }

    record SaveWarrantyRequest(
            @NotBlank String name,
            int durationDays,
            @NotBlank String coverage,
            Boolean enabled) {}

    @Operation(summary = "店铺保修条款")
    @RequirePermission(Permissions.PRODUCT_OFFER)
    @GetMapping("/warranty-terms")
    List<WarrantyItem> warranties() {
        return offers.listWarrantyTerms(SELLER).stream().map(WarrantyItem::of).toList();
    }

    @Operation(summary = "新建保修条款（购买前可见）")
    @RequirePermission(Permissions.PRODUCT_OFFER)
    @PostMapping("/warranty-terms")
    @ResponseStatus(HttpStatus.CREATED)
    IdResponse createWarranty(@Valid @RequestBody SaveWarrantyRequest req, HttpServletRequest http) {
        long id = support.audited(
                http,
                "product:warranty:save",
                "WARRANTY_TERMS",
                r -> r,
                Map.of("name", req.name()),
                () -> offers.saveWarrantyTerms(
                        SELLER,
                        new OfferSellerApi.SaveWarrantyTermsCommand(
                                null,
                                req.name(),
                                req.durationDays(),
                                req.coverage(),
                                !Boolean.FALSE.equals(req.enabled()))));
        return new IdResponse(String.valueOf(id));
    }

    @Operation(summary = "修改保修条款（文本变化即新版本）")
    @RequirePermission(Permissions.PRODUCT_OFFER)
    @PutMapping("/warranty-terms/{termsId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void updateWarranty(
            @PathVariable String termsId, @Valid @RequestBody SaveWarrantyRequest req, HttpServletRequest http) {
        support.audited(
                http,
                "product:warranty:save",
                "WARRANTY_TERMS",
                termsId,
                Map.of("name", req.name()),
                () -> offers.saveWarrantyTerms(
                        SELLER,
                        new OfferSellerApi.SaveWarrantyTermsCommand(
                                id(termsId),
                                req.name(),
                                req.durationDays(),
                                req.coverage(),
                                !Boolean.FALSE.equals(req.enabled()))));
    }

    // ---------- 品牌授权提交 ----------

    record BrandAuthorizationRequest(
            @NotNull String brandId, @NotBlank String authType, List<String> evidence, LocalDate validTo) {}

    @Operation(summary = "提交品牌授权材料（运营在商品审核中审核；通过后命中产品库的发品走快速通道）")
    @RequirePermission(Permissions.PRODUCT_OFFER)
    @PostMapping("/brand-authorizations")
    @ResponseStatus(HttpStatus.CREATED)
    IdResponse submitBrandAuthorization(@Valid @RequestBody BrandAuthorizationRequest req, HttpServletRequest http) {
        long id = support.audited(
                http,
                "product:brand-auth:submit",
                "BRAND_AUTHORIZATION",
                r -> r,
                Map.of("brandId", req.brandId()),
                () -> offers.submitBrandAuthorization(
                        SELLER,
                        new OfferSellerApi.SubmitBrandAuthorizationCommand(
                                id(req.brandId()), req.authType(), req.evidence(), req.validTo())));
        return new IdResponse(String.valueOf(id));
    }
}
