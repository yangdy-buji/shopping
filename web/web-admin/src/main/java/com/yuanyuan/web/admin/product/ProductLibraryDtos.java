package com.yuanyuan.web.admin.product;

import static com.yuanyuan.web.admin.product.ProductAdminSupport.id;
import static com.yuanyuan.web.admin.product.ProductAdminSupport.ids;
import static com.yuanyuan.web.admin.product.ProductAdminSupport.optId;
import static com.yuanyuan.web.admin.product.ProductAdminSupport.str;
import static com.yuanyuan.web.admin.product.ProductAdminSupport.strs;

import com.yuanyuan.product.api.AttrValue;
import com.yuanyuan.product.api.CatalogAdminApi;
import com.yuanyuan.product.api.Compliance;
import com.yuanyuan.product.api.DataSource;
import com.yuanyuan.product.api.FamilyStatus;
import com.yuanyuan.product.api.MediaInput;
import com.yuanyuan.product.api.NetContent;
import com.yuanyuan.product.api.ProductStatus;
import com.yuanyuan.product.api.ProductType;
import com.yuanyuan.product.api.ShipRestriction;
import com.yuanyuan.product.api.SubmissionStatus;
import com.yuanyuan.product.api.ValidationIssue;
import com.yuanyuan.product.api.VariantAttr;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/** 产品库接口（{@link ProductLibraryController}）的请求与响应 record 及命令 / 视图转换；id 一律字符串。 */
final class ProductLibraryDtos {

    private ProductLibraryDtos() {}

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

    static CatalogAdminApi.SaveFamilyCommand familyCommand(Long id, SaveFamilyRequest r, long op) {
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

    static FamilyItem family(CatalogAdminApi.FamilyView f) {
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

    /** 产品表单；serviceSpec 只用于 type = SERVICE（服务类型、含与不含、所需资质，迭代 6 切片 6A）。 */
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
            NetContent netContent,
            com.yuanyuan.product.api.ServiceSpec serviceSpec) {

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
                    serviceSpec,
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

    record SubmissionItem(
            String submissionId,
            String sellerId,
            String sellerName,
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
        static SubmissionItem of(CatalogAdminApi.SubmissionView s, String sellerName) {
            return new SubmissionItem(
                    String.valueOf(s.submissionId()),
                    String.valueOf(s.sellerId()),
                    sellerName,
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

    record UploadRequest(String fileName, @NotBlank String contentType, long sizeBytes) {}
}
