package com.yuanyuan.web.seller;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.common.storage.ObjectStorage;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.inventory.api.WarehouseAdminApi;
import com.yuanyuan.inventory.api.WarehouseAdminApi.WarehouseView;
import com.yuanyuan.merchant.api.MerchantError;
import com.yuanyuan.merchant.api.SellerAccountApi.StaffSession;
import com.yuanyuan.merchant.api.SellerPermissions;
import com.yuanyuan.product.api.AttrValue;
import com.yuanyuan.product.api.AttributeType;
import com.yuanyuan.product.api.CatalogAdminApi;
import com.yuanyuan.product.api.CatalogAdminApi.SaveProductCommand;
import com.yuanyuan.product.api.CatalogAdminApi.SubmissionView;
import com.yuanyuan.product.api.DataSource;
import com.yuanyuan.product.api.InputType;
import com.yuanyuan.product.api.MediaInput;
import com.yuanyuan.product.api.OfferSellerApi;
import com.yuanyuan.product.api.ProductMediaApi;
import com.yuanyuan.product.api.ProductStatus;
import com.yuanyuan.product.api.ProductSubmissionApi;
import com.yuanyuan.product.api.ProductSubmissionApi.ProductMatchQuery;
import com.yuanyuan.product.api.ProductSubmissionApi.SubmitProductCommand;
import com.yuanyuan.product.api.ProductSubmissionApi.SuggestEditCommand;
import com.yuanyuan.product.api.ProductType;
import com.yuanyuan.product.api.SubmissionStatus;
import com.yuanyuan.product.api.VariantAttr;
import com.yuanyuan.web.seller.SellerCategories.SellerCategoryJson;
import com.yuanyuan.web.seller.SellerOffers.SellerOfferTermsJson;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.util.HtmlUtils;

/**
 * 铺品（变更 iteration-5 #1066）：先按条码、关键词在共享产品库里找，找到就直接建自己的报价；没有才提交新产品，由平台审核。提交时同时建好草稿报价，
 * 审核通过后自动绑定，商家再填价格和库存上架。
 */
@Tag(name = "seller-product")
@RestController
@RequestMapping("/api/seller/v1/products")
@RequirePermission(SellerPermissions.PRODUCT)
class SellerProductController {

    static final int MAX_VARIANTS = 50;
    static final int MAX_IMAGES = 9;
    static final int MAX_DESCRIPTION = 5000;
    private static final BigDecimal LB_PER_KG = new BigDecimal("2.20462262");

    private final CatalogAdminApi catalog;
    private final SellerCategories categories;
    private final ProductSubmissionApi submissions;
    private final OfferSellerApi offers;
    private final ProductMediaApi media;
    private final ObjectStorage storage;
    private final WarehouseAdminApi warehouses;
    private final SellerOffers terms;
    private final SellerAudit audit;
    private final TransactionTemplate tx;

    SellerProductController(
            CatalogAdminApi catalog,
            SellerCategories categories,
            ProductSubmissionApi submissions,
            OfferSellerApi offers,
            ProductMediaApi media,
            ObjectStorage storage,
            WarehouseAdminApi warehouses,
            SellerOffers terms,
            SellerAudit audit,
            TransactionTemplate tx) {
        this.catalog = catalog;
        this.categories = categories;
        this.submissions = submissions;
        this.offers = offers;
        this.media = media;
        this.storage = storage;
        this.warehouses = warehouses;
        this.terms = terms;
        this.audit = audit;
        this.tx = tx;
    }

    // ---------------------------------------------------------------- 类目与品牌

    record SellerAttrValueJson(String valueId, String value) {}

    record SellerAttrJson(
            String attributeId,
            String name,
            AttributeType type,
            InputType inputType,
            String unit,
            boolean required,
            List<SellerAttrValueJson> values) {}

    record SellerBrandJson(String brandId, String name) {}

    @Operation(operationId = "sellerCategories", summary = "可发布的类目树；需要额外资质的类目不返回")
    @GetMapping("/categories")
    List<SellerCategoryJson> categories() {
        return categories.tree();
    }

    @Operation(operationId = "sellerCategoryAttributes", summary = "类目要填的属性；type = VARIANT 的可作规格")
    @GetMapping("/categories/{categoryId}/attributes")
    List<SellerAttrJson> attributes(@PathVariable String categoryId) {
        long id = categories.require(SellerArguments.id(categoryId)).categoryId();
        return offers.getCategoryTemplate(id).attributes().stream()
                .map(a -> new SellerAttrJson(
                        String.valueOf(a.attributeId()),
                        a.name(),
                        a.type(),
                        a.inputType(),
                        a.unit(),
                        a.required(),
                        a.values() == null
                                ? List.of()
                                : a.values().stream()
                                        .map(v -> new SellerAttrValueJson(String.valueOf(v.valueId()), v.value()))
                                        .toList()))
                .toList();
    }

    @Operation(operationId = "sellerBrands", summary = "平台品牌库")
    @GetMapping("/brands")
    List<SellerBrandJson> brands() {
        return catalog.listBrands().stream()
                .filter(b -> "ENABLED".equals(b.status()))
                .map(b -> new SellerBrandJson(String.valueOf(b.brandId()), b.name()))
                .toList();
    }

    // ---------------------------------------------------------------- 匹配

    record SellerProductMatchJson(
            String productId, String title, String gtin, String mainImage, List<String> variants, boolean listed) {}

    @Operation(operationId = "sellerProductMatch", summary = "在产品库里找同款；listed = 已经有自己的报价")
    @GetMapping("/match")
    List<SellerProductMatchJson> match(
            @RequestParam(required = false) String gtin,
            @RequestParam(required = false) String keyword,
            HttpServletRequest http) {
        boolean none = (gtin == null || gtin.isBlank()) && (keyword == null || keyword.isBlank());
        if (none || (keyword != null && keyword.length() > 100)) {
            throw SellerArguments.invalid();
        }
        return submissions
                .matchProducts(
                        SellerSessions.current(http).sellerId(),
                        new ProductMatchQuery(gtin, null, null, null, List.of(), keyword))
                .stream()
                .filter(m -> m.status() == ProductStatus.ACTIVE)
                .map(m -> new SellerProductMatchJson(
                        String.valueOf(m.productId()),
                        m.title(),
                        m.gtin(),
                        m.mainImage(),
                        m.variantAttrs() == null
                                ? List.of()
                                : m.variantAttrs().stream()
                                        .map(VariantAttr::value)
                                        .toList(),
                        m.alreadyHasMyOffer()))
                .toList();
    }

    // ---------------------------------------------------------------- 图片

    record SellerImageUploadRequest(String fileName, String contentType, long sizeBytes) {}

    record SellerImageUploadJson(String putUrl, String publicUrl, String contentType, Instant expiresAt) {}

    @Operation(operationId = "sellerImageUpload", summary = "取图片上传地址；上传后把 publicUrl 填进商品")
    @PostMapping("/images")
    SellerImageUploadJson image(@RequestBody SellerImageUploadRequest req) {
        ProductMediaApi.UploadTicket t = media.createImageUpload(req.fileName(), req.contentType(), req.sizeBytes());
        return new SellerImageUploadJson(t.putUrl(), t.publicUrl(), t.contentType(), t.expiresAt());
    }

    /** 只收本站上传的图，不引用外部地址（会失效，也能被对方随时换掉）。 */
    private String image(String url) {
        String base = storage.publicUrl("product/");
        if (url == null || !url.startsWith(base) || url.contains("..")) {
            throw new BizException(MerchantError.MERCHANT_IMAGE_INVALID);
        }
        return url;
    }

    // ---------------------------------------------------------------- 新产品提交

    record SellerProductAttrJson(String attributeId, List<String> valueIds, String text, String number) {}

    record SellerVariantOptionJson(String attributeId, String valueId, String value) {}

    /**
     * @param options 规格取值；没有规格的商品只有一个变体、options 为空
     * @param weight 含包装重量：中国站千克，美国站磅
     */
    record SellerProductVariantJson(
            String sellerSku, String gtin, List<SellerVariantOptionJson> options, String mainImage, String weight) {}

    /**
     * @param attributes 类目属性（不含规格）
     * @param description 纯文本
     */
    record SellerProductSubmitRequest(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
            String categoryId,

            String brandId,
            String modelNumber,

            @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
            String title,

            List<String> images,
            String description,
            List<String> bulletPoints,
            List<SellerProductAttrJson> attributes,
            List<SellerProductVariantJson> variants,
            SellerOfferTermsJson terms) {}

    record SellerSubmissionResultJson(String submissionId, List<String> offerIds) {}

    @Operation(operationId = "sellerProductSubmit", summary = "提交新产品，同时按每个规格建草稿报价；平台审核通过后可上架")
    @PostMapping("/submissions")
    SellerSubmissionResultJson submit(
            @RequestBody SellerProductSubmitRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            HttpServletRequest http) {
        StaffSession me = SellerSessions.current(http);
        CatalogAdminApi.CategoryNode category = categories.require(SellerArguments.id(req.categoryId()));
        WarehouseView warehouse = SellerShippingController.requireWarehouse(warehouses, me.sellerId());
        List<SellerProductVariantJson> variants = req.variants() == null ? List.of() : req.variants();
        if (variants.isEmpty() || variants.size() > MAX_VARIANTS) {
            throw SellerArguments.invalid();
        }
        String requestId = SellerArguments.requestId(me.sellerId(), key);
        Long brandId = SellerArguments.optionalId(req.brandId());
        List<Long> variantAttrIds =
                options(variants.getFirst()).stream().map(VariantAttr::attrId).toList();
        List<SaveProductCommand> products = new ArrayList<>();
        List<String> skus = new ArrayList<>();
        for (SellerProductVariantJson v : variants) {
            // 每个变体的规格维度要一致，否则买家没法选
            if (!options(v).stream().map(VariantAttr::attrId).toList().equals(variantAttrIds)) {
                throw SellerArguments.invalid();
            }
            products.add(product(req, v, brandId, me.staffId()));
            skus.add(v.sellerSku() == null ? null : v.sellerSku().strip());
        }
        return tx.execute(st -> {
            long id = submissions.submitNewProduct(
                    me.sellerId(),
                    new SubmitProductCommand(
                            requestId,
                            category.categoryId(),
                            brandId,
                            req.title(),
                            variantAttrIds,
                            products,
                            List.of(),
                            null,
                            null,
                            skus,
                            me.staffId()));
            List<String> offerIds = new ArrayList<>();
            for (int i = 0; i < skus.size(); i++) {
                offerIds.add(String.valueOf(offers.saveOffer(
                                me.sellerId(),
                                terms.command(
                                        requestId + "-" + i,
                                        null,
                                        null,
                                        null,
                                        id,
                                        skus.get(i),
                                        req.terms(),
                                        warehouse,
                                        category.defaultReturnPolicy()))
                        .offerId()));
            }
            audit.record(http, "merchant:product:submit", "PRODUCT_SUBMISSION", String.valueOf(id), Map.of());
            return new SellerSubmissionResultJson(String.valueOf(id), offerIds);
        });
    }

    private SaveProductCommand product(
            SellerProductSubmitRequest req, SellerProductVariantJson v, Long brandId, long staffId) {
        List<String> images = req.images() == null ? List.of() : req.images();
        if (images.isEmpty() || images.size() > MAX_IMAGES) {
            throw new BizException(MerchantError.MERCHANT_IMAGE_INVALID);
        }
        images.forEach(this::image);
        String main = v.mainImage() == null || v.mainImage().isBlank() ? images.getFirst() : image(v.mainImage());
        return new SaveProductCommand(
                null,
                null,
                null,
                0L,
                ProductType.GOODS,
                v.gtin(),
                brandId,
                req.modelNumber(),
                req.title(),
                options(v),
                attributes(req.attributes()),
                main,
                images.stream()
                        .map(u -> new MediaInput("IMAGE", u, req.title()))
                        .toList(),
                html(req.description()),
                null,
                weightLb(v.weight()),
                null,
                null,
                null,
                DataSource.SELLER,
                texts(req.bulletPoints()),
                List.of(),
                null,
                staffId);
    }

    private static List<VariantAttr> options(SellerProductVariantJson v) {
        return v.options() == null
                ? List.of()
                : v.options().stream()
                        .map(o -> new VariantAttr(
                                SellerArguments.id(o.attributeId()), SellerArguments.id(o.valueId()), o.value()))
                        .toList();
    }

    private static List<AttrValue> attributes(List<SellerProductAttrJson> in) {
        return in == null
                ? List.of()
                : in.stream()
                        .map(a -> new AttrValue(
                                SellerArguments.id(a.attributeId()),
                                a.valueIds() == null
                                        ? null
                                        : a.valueIds().stream()
                                                .map(SellerArguments::id)
                                                .toList(),
                                a.text(),
                                a.number() == null || a.number().isBlank()
                                        ? null
                                        : SellerArguments.decimal(a.number())))
                        .toList();
    }

    private static List<String> texts(List<String> in) {
        return in == null
                ? List.of()
                : in.stream()
                        .filter(s -> s != null && !s.isBlank())
                        .map(String::strip)
                        .limit(10)
                        .toList();
    }

    /** 商家只能写纯文本：转义后按段落包起来。 */
    static String html(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        if (text.length() > MAX_DESCRIPTION) {
            throw SellerArguments.invalid();
        }
        StringBuilder out = new StringBuilder();
        for (String line : text.strip().split("\\R")) {
            if (!line.isBlank()) {
                out.append("<p>").append(HtmlUtils.htmlEscape(line.strip())).append("</p>");
            }
        }
        return out.toString();
    }

    static BigDecimal weightLb(String weight) {
        BigDecimal w = SellerArguments.decimal(weight);
        if (w.signum() <= 0) {
            throw SellerArguments.invalid();
        }
        return (SiteContext.chinaSite() ? w.multiply(LB_PER_KG) : w).setScale(3, RoundingMode.HALF_UP);
    }

    // ---------------------------------------------------------------- 已提交

    /** @param reviewNote 驳回原因 */
    record SellerSubmissionJson(
            String submissionId,
            String type,
            SubmissionStatus status,
            String reviewNote,
            String productId,
            List<String> offerIds,
            Instant createdAt,
            Instant updatedAt) {}

    @Operation(operationId = "sellerSubmissions", summary = "自己提交的新产品与修改建议")
    @GetMapping("/submissions")
    PageResult<SellerSubmissionJson> submissions(
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size,
            HttpServletRequest http) {
        return submissions
                .mySubmissions(
                        SellerSessions.current(http).sellerId(),
                        SellerArguments.optionalEnum(SubmissionStatus.class, status),
                        new PageQuery(page, size))
                .map(SellerProductController::json);
    }

    private static SellerSubmissionJson json(SubmissionView s) {
        return new SellerSubmissionJson(
                String.valueOf(s.submissionId()),
                s.type().name(),
                s.status(),
                s.reviewNote(),
                s.resultProductId() == null ? null : String.valueOf(s.resultProductId()),
                s.offerIds() == null
                        ? List.of()
                        : s.offerIds().stream().map(String::valueOf).toList(),
                s.createdAt(),
                s.updatedAt());
    }

    @Operation(operationId = "sellerSubmissionWithdraw", summary = "撤回待审核的提交；对应的草稿报价一并删除")
    @PostMapping("/submissions/{submissionId}/withdraw")
    void withdraw(@PathVariable String submissionId, HttpServletRequest http) {
        StaffSession me = SellerSessions.current(http);
        long id = SellerArguments.id(submissionId);
        tx.executeWithoutResult(st -> {
            submissions.withdraw(me.sellerId(), id);
            List<Long> drafts = catalog.getSubmission(id).offerIds();
            if (drafts != null && !drafts.isEmpty()) {
                offers.deleteOffers(me.sellerId(), drafts, me.staffId());
            }
            audit.record(http, "merchant:product:withdraw", "PRODUCT_SUBMISSION", submissionId, Map.of());
        });
    }

    // ---------------------------------------------------------------- 修改建议

    /** 为空的字段不改。 */
    record SellerProductEditRequest(
            String title, String mainImage, String description, List<String> bulletPoints, String weight) {}

    @Operation(operationId = "sellerProductSuggest", summary = "修改产品资料：产品库是共享的，改动由平台审核后生效")
    @PostMapping("/{productId}/suggestions")
    SellerSubmissionResultJson suggest(
            @PathVariable String productId,
            @RequestBody SellerProductEditRequest req,
            @RequestHeader(value = "Idempotency-Key", required = false) String key,
            HttpServletRequest http) {
        StaffSession me = SellerSessions.current(http);
        long id = SellerArguments.id(productId);
        terms.requireListed(me.sellerId(), id);
        Map<String, Object> fields = new LinkedHashMap<>();
        if (req.title() != null && !req.title().isBlank()) {
            fields.put("title", req.title().strip());
        }
        if (req.mainImage() != null && !req.mainImage().isBlank()) {
            fields.put("mainImage", image(req.mainImage()));
        }
        if (req.description() != null && !req.description().isBlank()) {
            fields.put("detailHtml", html(req.description()));
        }
        if (req.bulletPoints() != null && !req.bulletPoints().isEmpty()) {
            fields.put("bulletPoints", texts(req.bulletPoints()));
        }
        if (req.weight() != null && !req.weight().isBlank()) {
            fields.put("weightLb", weightLb(req.weight()));
        }
        return tx.execute(st -> {
            long s = submissions.suggestEdit(
                    me.sellerId(),
                    new SuggestEditCommand(
                            SellerArguments.requestId(me.sellerId(), key), id, fields, List.of(), me.staffId()));
            audit.record(http, "merchant:product:suggest", "PRODUCT", productId, Map.of());
            return new SellerSubmissionResultJson(String.valueOf(s), List.of());
        });
    }
}
