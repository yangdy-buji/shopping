package com.yuanyuan.web.admin.product;

import static com.yuanyuan.web.admin.product.ProductAdminSupport.SELLER;
import static com.yuanyuan.web.admin.product.ProductAdminSupport.id;
import static com.yuanyuan.web.admin.product.ProductAdminSupport.ids;
import static com.yuanyuan.web.admin.product.ProductAdminSupport.optId;
import static com.yuanyuan.web.admin.product.ProductAdminSupport.str;
import static com.yuanyuan.web.admin.product.ProductAdminSupport.strs;

import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.product.api.AttrValue;
import com.yuanyuan.product.api.CatalogAdminApi;
import com.yuanyuan.product.api.Compliance;
import com.yuanyuan.product.api.DataSource;
import com.yuanyuan.product.api.FamilyStatus;
import com.yuanyuan.product.api.MediaInput;
import com.yuanyuan.product.api.NetContent;
import com.yuanyuan.product.api.ProductMediaApi;
import com.yuanyuan.product.api.ProductStatus;
import com.yuanyuan.product.api.ProductSubmissionApi;
import com.yuanyuan.product.api.ProductType;
import com.yuanyuan.product.api.ShipRestriction;
import com.yuanyuan.product.api.SubmissionStatus;
import com.yuanyuan.product.api.ValidationIssue;
import com.yuanyuan.product.api.VariantAttr;
import com.yuanyuan.user.api.Permissions;
import com.yuanyuan.web.admin.product.ProductAdminSupport.IdResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.time.Instant;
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

/** 产品库（管理后台 #18 款与变体维护、#27 发品的先匹配后建品）与商品图片上传。 */
@Tag(name = "admin-product-library")
@RestController
@RequestMapping("/api/admin/v1/product-library")
class ProductLibraryController {

    private final CatalogAdminApi catalog;
    private final ProductSubmissionApi submissions;
    private final ProductMediaApi media;
    private final ProductAdminSupport support;

    ProductLibraryController(
            CatalogAdminApi catalog,
            ProductSubmissionApi submissions,
            ProductMediaApi media,
            ProductAdminSupport support) {
        this.catalog = catalog;
        this.submissions = submissions;
        this.media = media;
        this.support = support;
    }

    // ---------- 共用 DTO ----------

    record VariantAttrDto(@NotNull String attrId, @NotNull String valueId, String value) {
        static VariantAttrDto of(VariantAttr v) {
            return new VariantAttrDto(String.valueOf(v.attrId()), String.valueOf(v.valueId()), v.value());
        }

        VariantAttr toApi() {
            return new VariantAttr(id(attrId), id(valueId), value);
        }
    }

    record AttrValueDto(@NotNull String attrId, List<String> valueIds, String text, BigDecimal number) {
        static AttrValueDto of(AttrValue a) {
            return new AttrValueDto(String.valueOf(a.attrId()), strs(a.valueIds()), a.text(), a.number());
        }

        AttrValue toApi() {
            return new AttrValue(id(attrId), ids(valueIds), text, number);
        }
    }

    record MediaItem(String mediaId, String mediaType, String url, String altText, int sort) {}

    // ---------- 款 ----------

    record FamilyItem(
            String familyId,
            String categoryId,
            String brandId,
            String brandName,
            String name,
            String modelSeries,
            String slug,
            List<String> variantAttrIds,
            List<AttrValueDto> commonAttrs,
            FamilyStatus status,
            int version,
            int productCount) {}

    record SaveFamilyRequest(
            Integer version,
            @NotNull String categoryId,
            String brandId,
            @NotBlank String name,
            String modelSeries,
            List<String> variantAttrIds,
            List<AttrValueDto> commonAttrs) {}

    @Operation(summary = "款列表")
    @RequirePermission({Permissions.PRODUCT_OFFER, Permissions.PRODUCT_REVIEW})
    @GetMapping("/families")
    PageResult<FamilyItem> families(
            @RequestParam(required = false) String categoryId,
            @RequestParam(required = false) String brandId,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return catalog.searchFamilies(
                        new CatalogAdminApi.FamilyQuery(optId(categoryId), optId(brandId), keyword),
                        new PageQuery(page, size))
                .map(ProductLibraryController::family);
    }

    @Operation(summary = "款详情")
    @RequirePermission({Permissions.PRODUCT_OFFER, Permissions.PRODUCT_REVIEW})
    @GetMapping("/families/{familyId}")
    FamilyItem family(@PathVariable String familyId) {
        return family(catalog.getFamily(id(familyId)));
    }

    @Operation(summary = "新建款（变体维度只能是 VARIANT 属性）")
    @RequirePermission(Permissions.PRODUCT_OFFER)
    @PostMapping("/families")
    @ResponseStatus(HttpStatus.CREATED)
    IdResponse createFamily(@Valid @RequestBody SaveFamilyRequest req, HttpServletRequest http) {
        long op = support.operator(http);
        long id = support.audited(
                http,
                "product:family:save",
                "FAMILY",
                r -> r,
                Map.of("name", req.name()),
                () -> catalog.saveFamily(familyCommand(null, req, op)));
        return new IdResponse(String.valueOf(id));
    }

    @Operation(summary = "修改款（version 乐观锁）")
    @RequirePermission(Permissions.PRODUCT_OFFER)
    @PutMapping("/families/{familyId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void updateFamily(
            @PathVariable String familyId, @Valid @RequestBody SaveFamilyRequest req, HttpServletRequest http) {
        long op = support.operator(http);
        support.audited(
                http,
                "product:family:save",
                "FAMILY",
                familyId,
                Map.of("name", req.name()),
                () -> catalog.saveFamily(familyCommand(id(familyId), req, op)));
    }

    private static CatalogAdminApi.SaveFamilyCommand familyCommand(Long id, SaveFamilyRequest r, long op) {
        return new CatalogAdminApi.SaveFamilyCommand(
                id,
                r.version(),
                id(r.categoryId()),
                optId(r.brandId()),
                r.name(),
                r.modelSeries(),
                ids(r.variantAttrIds()),
                r.commonAttrs() == null
                        ? null
                        : r.commonAttrs().stream().map(AttrValueDto::toApi).toList(),
                op);
    }

    private static FamilyItem family(CatalogAdminApi.FamilyView f) {
        return new FamilyItem(
                String.valueOf(f.familyId()),
                String.valueOf(f.categoryId()),
                str(f.brandId()),
                f.brandName(),
                f.name(),
                f.modelSeries(),
                f.slug(),
                strs(f.variantAttrIds()),
                f.commonAttrs().stream().map(AttrValueDto::of).toList(),
                f.status(),
                f.version(),
                f.productCount());
    }

    // ---------- 产品 ----------

    record ProductItem(
            String productId,
            String familyId,
            String categoryId,
            String title,
            String gtin,
            String brandId,
            String modelNumber,
            String mainImage,
            List<VariantAttrDto> variantAttrs,
            ProductType type,
            ProductStatus status,
            int version) {
        static ProductItem of(CatalogAdminApi.ProductSummaryView p) {
            return new ProductItem(
                    String.valueOf(p.productId()),
                    String.valueOf(p.familyId()),
                    String.valueOf(p.categoryId()),
                    p.title(),
                    p.gtin(),
                    str(p.brandId()),
                    p.modelNumber(),
                    p.mainImage(),
                    p.variantAttrs().stream().map(VariantAttrDto::of).toList(),
                    p.type(),
                    p.status(),
                    p.version());
        }
    }

    record ProductDetail(
            String productId,
            String familyId,
            String categoryId,
            ProductType type,
            String gtin,
            String brandId,
            String modelNumber,
            String title,
            List<VariantAttrDto> variantAttrs,
            List<AttrValueDto> attrs,
            String mainImage,
            List<MediaItem> media,
            String detailHtml,
            String taxCode,
            BigDecimal weightLb,
            Compliance compliance,
            ShipRestriction shipRestriction,
            List<String> bulletPoints,
            List<String> inTheBox,
            NetContent netContent,
            String slug,
            ProductStatus status,
            String statusReason,
            DataSource dataSource,
            int version) {}

    /** 产品表单；服务类产品的 serviceSpec 随迭代 6 送装开放，一期表单不提交。 */
    record SaveProductRequest(
            String requestId,
            Integer version,
            @NotNull String familyId,
            @NotNull ProductType type,
            String gtin,
            String brandId,
            String modelNumber,
            @NotBlank String title,
            List<VariantAttrDto> variantAttrs,
            List<AttrValueDto> attrs,
            String mainImage,
            List<MediaInput> media,
            String detailHtml,
            String taxCode,
            BigDecimal weightLb,
            Compliance compliance,
            ShipRestriction shipRestriction,
            List<String> bulletPoints,
            List<String> inTheBox,
            NetContent netContent) {

        CatalogAdminApi.SaveProductCommand toApi(Long productId, long operatorId, DataSource source) {
            return new CatalogAdminApi.SaveProductCommand(
                    requestId,
                    productId,
                    version,
                    id(familyId),
                    type,
                    gtin,
                    optId(brandId),
                    modelNumber,
                    title,
                    variantAttrs == null
                            ? List.of()
                            : variantAttrs.stream().map(VariantAttrDto::toApi).toList(),
                    attrs == null
                            ? List.of()
                            : attrs.stream().map(AttrValueDto::toApi).toList(),
                    mainImage,
                    media,
                    detailHtml,
                    taxCode,
                    weightLb,
                    null,
                    compliance,
                    shipRestriction,
                    source,
                    bulletPoints,
                    inTheBox,
                    netContent,
                    operatorId);
        }
    }

    record SaveProductResponse(String productId, int version, List<ValidationIssue> issues) {}

    record StatusRequest(@NotBlank String reason) {}

    @Operation(summary = "产品列表（按款、类目、品牌、状态、关键词：标题 / GTIN / 型号）")
    @RequirePermission({Permissions.PRODUCT_OFFER, Permissions.PRODUCT_REVIEW})
    @GetMapping("/products")
    PageResult<ProductItem> products(
            @RequestParam(required = false) String familyId,
            @RequestParam(required = false) String categoryId,
            @RequestParam(required = false) String brandId,
            @RequestParam(required = false) ProductStatus status,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return catalog.searchProducts(
                        new CatalogAdminApi.ProductQuery(
                                optId(familyId), optId(categoryId), optId(brandId), status, keyword),
                        new PageQuery(page, size))
                .map(ProductItem::of);
    }

    @Operation(summary = "产品详情")
    @RequirePermission({Permissions.PRODUCT_OFFER, Permissions.PRODUCT_REVIEW})
    @GetMapping("/products/{productId}")
    ProductDetail product(@PathVariable String productId) {
        CatalogAdminApi.ProductAdminView p = catalog.getProduct(id(productId));
        return new ProductDetail(
                String.valueOf(p.productId()),
                String.valueOf(p.familyId()),
                String.valueOf(p.categoryId()),
                p.type(),
                p.gtin(),
                str(p.brandId()),
                p.modelNumber(),
                p.title(),
                p.variantAttrs().stream().map(VariantAttrDto::of).toList(),
                p.attrs().stream().map(AttrValueDto::of).toList(),
                p.mainImage(),
                p.media().stream()
                        .map(m -> new MediaItem(
                                String.valueOf(m.mediaId()), m.mediaType(), m.url(), m.altText(), m.sort()))
                        .toList(),
                p.detailHtml(),
                p.taxCode(),
                p.weightLb(),
                p.compliance(),
                p.shipRestriction(),
                p.bulletPoints(),
                p.inTheBox(),
                p.netContent(),
                p.slug(),
                p.status(),
                p.statusReason(),
                p.dataSource(),
                p.version());
    }

    @Operation(summary = "运营直接建品（创建即 ACTIVE）；requestId 幂等")
    @RequirePermission(Permissions.PRODUCT_OFFER)
    @PostMapping("/products")
    @ResponseStatus(HttpStatus.CREATED)
    SaveProductResponse createProduct(@Valid @RequestBody SaveProductRequest req, HttpServletRequest http) {
        long op = support.operator(http);
        CatalogAdminApi.SaveProductResult r = support.audited(
                http,
                "product:product:save",
                "PRODUCT",
                CatalogAdminApi.SaveProductResult::productId,
                Map.of("title", req.title()),
                () -> catalog.saveProduct(req.toApi(null, op, DataSource.PLATFORM)));
        return new SaveProductResponse(String.valueOf(r.productId()), r.version(), r.issues());
    }

    @Operation(summary = "编辑产品（version 乐观锁；停产与封禁的不能编辑）")
    @RequirePermission(Permissions.PRODUCT_OFFER)
    @PutMapping("/products/{productId}")
    SaveProductResponse updateProduct(
            @PathVariable String productId, @Valid @RequestBody SaveProductRequest req, HttpServletRequest http) {
        long op = support.operator(http);
        CatalogAdminApi.SaveProductResult r = support.audited(
                http,
                "product:product:save",
                "PRODUCT",
                x -> productId,
                Map.of("title", req.title()),
                () -> catalog.saveProduct(req.toApi(id(productId), op, DataSource.PLATFORM)));
        return new SaveProductResponse(String.valueOf(r.productId()), r.version(), r.issues());
    }

    @Operation(summary = "停产：在售 offer 自动下架")
    @RequirePermission(Permissions.PRODUCT_REVIEW)
    @PostMapping("/products/{productId}/retire")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void retire(@PathVariable String productId, @Valid @RequestBody StatusRequest req, HttpServletRequest http) {
        long op = support.operator(http);
        support.audited(
                http,
                "product:product:retire",
                "PRODUCT",
                productId,
                Map.of(),
                () -> catalog.retireProduct(id(productId), req.reason(), op));
    }

    @Operation(summary = "封禁（召回或违规）：全部 offer 强制封禁")
    @RequirePermission(Permissions.PRODUCT_REVIEW)
    @PostMapping("/products/{productId}/block")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void block(@PathVariable String productId, @Valid @RequestBody StatusRequest req, HttpServletRequest http) {
        long op = support.operator(http);
        support.audited(
                http,
                "product:product:block",
                "PRODUCT",
                productId,
                Map.of(),
                () -> catalog.blockProduct(id(productId), req.reason(), op));
    }

    // ---------- 先匹配、后建品（商家视角，sellerId = 1） ----------

    record MatchRequest(
            String gtin,
            String brandId,
            String modelNumber,
            String categoryId,
            List<AttrValueDto> keyAttrs,
            String keyword) {}

    record MatchItem(
            String productId,
            String familyId,
            String title,
            String gtin,
            String mainImage,
            List<VariantAttrDto> variantAttrs,
            BigDecimal score,
            String matchedBy,
            boolean alreadyHasMyOffer,
            ProductStatus status) {}

    record SubmitVariantRequest(
            @NotNull ProductType type,
            String gtin,
            String modelNumber,
            @NotBlank String title,
            List<VariantAttrDto> variantAttrs,
            List<AttrValueDto> attrs,
            String mainImage,
            List<MediaInput> media,
            String detailHtml,
            BigDecimal weightLb,
            Compliance compliance,
            List<String> bulletPoints,
            List<String> inTheBox) {}

    record SubmitProductRequest(
            String requestId,
            @NotNull String categoryId,
            String brandId,
            @NotBlank String familyName,
            List<String> variantAttrIds,
            @NotNull List<@Valid SubmitVariantRequest> variants,
            List<String> evidenceUrls) {}

    record SuggestEditRequest(
            String requestId,
            @NotNull String productId,
            @NotNull Map<String, Object> fields,
            List<String> evidenceUrls) {}

    @Operation(summary = "先匹配：GTIN 精确，否则品牌 + 型号 + 关键属性，再否则关键词模糊")
    @RequirePermission(Permissions.PRODUCT_OFFER)
    @PostMapping("/match")
    List<MatchItem> match(@RequestBody MatchRequest req) {
        return submissions
                .matchProducts(
                        SELLER,
                        new ProductSubmissionApi.ProductMatchQuery(
                                req.gtin(),
                                optId(req.brandId()),
                                req.modelNumber(),
                                optId(req.categoryId()),
                                req.keyAttrs() == null
                                        ? List.of()
                                        : req.keyAttrs().stream()
                                                .map(AttrValueDto::toApi)
                                                .toList(),
                                req.keyword()))
                .stream()
                .map(m -> new MatchItem(
                        String.valueOf(m.productId()),
                        String.valueOf(m.familyId()),
                        m.title(),
                        m.gtin(),
                        m.mainImage(),
                        m.variantAttrs().stream().map(VariantAttrDto::of).toList(),
                        m.score(),
                        m.matchedBy(),
                        m.alreadyHasMyOffer(),
                        m.status()))
                .toList();
    }

    @Operation(summary = "未命中产品库：提交新产品（PENDING，进入商品审核）")
    @RequirePermission(Permissions.PRODUCT_OFFER)
    @PostMapping("/submissions")
    @ResponseStatus(HttpStatus.CREATED)
    IdResponse submit(@Valid @RequestBody SubmitProductRequest req, HttpServletRequest http) {
        long op = support.operator(http);
        long brand = req.brandId() == null || req.brandId().isBlank() ? 0 : id(req.brandId());
        long id = support.audited(
                http,
                "product:submission:create",
                "PRODUCT_SUBMISSION",
                r -> r,
                Map.of("familyName", req.familyName()),
                () -> submissions.submitNewProduct(
                        SELLER,
                        new ProductSubmissionApi.SubmitProductCommand(
                                req.requestId(),
                                id(req.categoryId()),
                                brand == 0 ? null : brand,
                                req.familyName(),
                                ids(req.variantAttrIds()),
                                req.variants().stream()
                                        .map(v -> new CatalogAdminApi.SaveProductCommand(
                                                null,
                                                null,
                                                null,
                                                0,
                                                v.type(),
                                                v.gtin(),
                                                brand == 0 ? null : brand,
                                                v.modelNumber(),
                                                v.title(),
                                                v.variantAttrs() == null
                                                        ? List.of()
                                                        : v.variantAttrs().stream()
                                                                .map(VariantAttrDto::toApi)
                                                                .toList(),
                                                v.attrs() == null
                                                        ? List.of()
                                                        : v.attrs().stream()
                                                                .map(AttrValueDto::toApi)
                                                                .toList(),
                                                v.mainImage(),
                                                v.media(),
                                                v.detailHtml(),
                                                null,
                                                v.weightLb(),
                                                null,
                                                v.compliance(),
                                                null,
                                                DataSource.SELLER,
                                                v.bulletPoints(),
                                                v.inTheBox(),
                                                null,
                                                op))
                                        .toList(),
                                req.evidenceUrls(),
                                null,
                                null,
                                null)));
        return new IdResponse(String.valueOf(id));
    }

    @Operation(summary = "对已有产品提交修改建议（审核通过后生效）")
    @RequirePermission(Permissions.PRODUCT_OFFER)
    @PostMapping("/edit-suggestions")
    @ResponseStatus(HttpStatus.CREATED)
    IdResponse suggest(@Valid @RequestBody SuggestEditRequest req, HttpServletRequest http) {
        long id = support.audited(
                http,
                "product:submission:suggest",
                "PRODUCT_SUBMISSION",
                r -> r,
                Map.of("productId", req.productId()),
                () -> submissions.suggestEdit(
                        SELLER,
                        new ProductSubmissionApi.SuggestEditCommand(
                                req.requestId(),
                                id(req.productId()),
                                new HashMap<>(req.fields()),
                                req.evidenceUrls())));
        return new IdResponse(String.valueOf(id));
    }

    @Operation(summary = "撤回提交")
    @RequirePermission(Permissions.PRODUCT_OFFER)
    @PostMapping("/submissions/{submissionId}/withdraw")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void withdraw(@PathVariable String submissionId, HttpServletRequest http) {
        support.audited(
                http,
                "product:submission:withdraw",
                "PRODUCT_SUBMISSION",
                submissionId,
                Map.of(),
                () -> submissions.withdraw(SELLER, id(submissionId)));
    }

    @Operation(summary = "我的提交")
    @RequirePermission(Permissions.PRODUCT_OFFER)
    @GetMapping("/submissions")
    PageResult<SubmissionItem> mySubmissions(
            @RequestParam(required = false) SubmissionStatus status,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return submissions
                .mySubmissions(SELLER, status, new PageQuery(page, size))
                .map(SubmissionItem::of);
    }

    record SubmissionItem(
            String submissionId,
            String sellerId,
            String type,
            String targetProductId,
            String payload,
            List<String> evidenceUrls,
            SubmissionStatus status,
            String reviewNote,
            String resultProductId,
            List<String> offerIds,
            Instant createdAt,
            Instant updatedAt) {
        static SubmissionItem of(CatalogAdminApi.SubmissionView s) {
            return new SubmissionItem(
                    String.valueOf(s.submissionId()),
                    String.valueOf(s.sellerId()),
                    s.type().name(),
                    str(s.targetProductId()),
                    s.payload(),
                    s.evidenceUrls(),
                    s.status(),
                    s.reviewNote(),
                    str(s.resultProductId()),
                    strs(s.offerIds()),
                    s.createdAt(),
                    s.updatedAt());
        }
    }

    // ---------- 图片上传 ----------

    record UploadRequest(String fileName, @NotBlank String contentType, long sizeBytes) {}

    @Operation(summary = "签发商品图片预签名上传地址（浏览器直传对象存储，PUT 时带相同 Content-Type）")
    @RequirePermission({Permissions.PRODUCT_OFFER, Permissions.PRODUCT_CATEGORY})
    @PostMapping("/media/uploads")
    ProductMediaApi.UploadTicket upload(@Valid @RequestBody UploadRequest req) {
        return media.createImageUpload(req.fileName(), req.contentType(), req.sizeBytes());
    }
}
