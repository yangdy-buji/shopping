package com.yuanyuan.product.application.offer;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.product.api.CatalogAdminApi.OfferListItemView;
import com.yuanyuan.product.api.CatalogAdminApi.OfferQuery;
import com.yuanyuan.product.api.CatalogAdminApi.ProductSummaryView;
import com.yuanyuan.product.api.ContentReviewStatus;
import com.yuanyuan.product.api.CreatedVia;
import com.yuanyuan.product.api.ItemCondition;
import com.yuanyuan.product.api.OfferSellerApi.OfferEditView;
import com.yuanyuan.product.api.OfferStatus;
import com.yuanyuan.product.api.ProductStatus;
import com.yuanyuan.product.api.ProductType;
import com.yuanyuan.product.api.ReturnPolicy;
import com.yuanyuan.product.api.SaleMode;
import com.yuanyuan.product.api.VariantAttr;
import com.yuanyuan.product.application.ProductSupport;
import com.yuanyuan.product.infrastructure.catalog.ProductFamilyMapper;
import com.yuanyuan.product.infrastructure.catalog.ProductFamilyRow;
import com.yuanyuan.product.infrastructure.catalog.ProductMapper;
import com.yuanyuan.product.infrastructure.catalog.ProductRow;
import com.yuanyuan.product.infrastructure.catalog.ProductSubmissionMapper;
import com.yuanyuan.product.infrastructure.catalog.ProductSubmissionRow;
import com.yuanyuan.product.infrastructure.offer.OfferMapper;
import com.yuanyuan.product.infrastructure.offer.OfferRow;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;

/** 报价查询：列表检索、列表卡片、待审核标题与编辑视图（从 {@link OfferService} 拆出，iteration-5 #895）。 */
@Component
class OfferReads {

    private static final TypeReference<List<VariantAttr>> VARIANTS = new TypeReference<>() {};
    private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {};

    private final OfferMapper offers;
    private final ProductMapper products;
    private final ProductSubmissionMapper submissions;
    private final OfferShelfService shelf;
    private final ProductSupport support;
    private final ProductFamilyMapper families;

    OfferReads(
            OfferMapper offers,
            ProductMapper products,
            ProductSubmissionMapper submissions,
            OfferShelfService shelf,
            ProductSupport support,
            ProductFamilyMapper families) {
        this.offers = offers;
        this.products = products;
        this.families = families;
        this.submissions = submissions;
        this.shelf = shelf;
        this.support = support;
    }

    PageResult<OfferListItemView> search(OfferQuery q, PageQuery page) {
        QueryWrapper<OfferRow> w = new QueryWrapper<OfferRow>()
                .eq("deleted_id", 0)
                .eq(q.sellerId() != null, "seller_id", q.sellerId())
                .eq(
                        q.status() != null,
                        "status",
                        q.status() == null ? null : q.status().name())
                .eq(
                        q.contentReviewStatus() != null,
                        "content_review_status",
                        q.contentReviewStatus() == null
                                ? null
                                : q.contentReviewStatus().name())
                .eq(q.productId() != null, "product_id", q.productId());
        if (q.categoryId() != null) {
            w.inSql(
                    "product_id",
                    "SELECT id FROM product WHERE category_id = "
                            + q.categoryId().longValue());
        }
        if (!ProductSupport.blank(q.tagCode())) {
            // 按标签筛选（变更 iteration-5 #483）：offer 标或产品标命中；被 no_search 的商品不进索引，所以查实例表不走搜索
            w.apply(
                    "(id IN (SELECT entity_id FROM entity_tag WHERE entity_type = 'OFFER' AND tag_code = {0})"
                            + " OR product_id IN (SELECT entity_id FROM entity_tag WHERE entity_type = 'PRODUCT' AND tag_code = {0}))",
                    q.tagCode().trim());
        }
        if (!ProductSupport.blank(q.keyword())) {
            String k = q.keyword().trim();
            List<Long> byTitle =
                    products
                            .selectList(new QueryWrapper<ProductRow>()
                                    .select("id")
                                    .like("title", k)
                                    .last("LIMIT 500"))
                            .stream()
                            .map(p -> p.id)
                            .toList();
            w.and(x -> {
                x.like("seller_sku", k);
                if (!byTitle.isEmpty()) {
                    x.or().in("product_id", byTitle);
                }
            });
        }
        long total = offers.selectCount(w);
        List<OfferRow> rows = offers.selectList(
                w.orderByDesc("updated_at").last("LIMIT " + page.size() + " OFFSET " + page.offset()));
        return PageResult.of(items(rows), total, page);
    }

    private List<OfferListItemView> items(List<OfferRow> rows) {
        Map<Long, ProductRow> ps = productsOf(rows);
        Map<Long, String> pendingTitles = pendingTitles(rows);
        Map<Long, String> familyNames = familyNames(ps.values());
        return rows.stream()
                .map(o -> {
                    ProductRow p = o.productId == null ? null : ps.get(o.productId);
                    Long familyId = p == null ? null : p.familyId;
                    return new OfferListItemView(
                            o.id,
                            o.sellerId,
                            o.productId,
                            o.submissionId,
                            o.sellerSku,
                            p == null ? pendingTitles.get(o.id) : p.title,
                            p == null ? null : p.mainImage,
                            OfferStatus.valueOf(o.status),
                            ContentReviewStatus.valueOf(o.contentReviewStatus),
                            o.contentReviewNote,
                            Boolean.TRUE.equals(o.publishIntent),
                            Boolean.TRUE.equals(o.giftOnly),
                            o.fulfillmentType,
                            o.banReason,
                            ProductSupport.instant(o.onShelfAt),
                            ProductSupport.instant(o.updatedAt),
                            o.version,
                            familyId,
                            familyId == null ? null : familyNames.get(familyId));
                })
                .toList();
    }

    /** 列表按款分组用（后台验收 D4）：一页里出现的款名，一次查询。 */
    private Map<Long, String> familyNames(java.util.Collection<ProductRow> ps) {
        List<Long> ids = ps.stream()
                .map(p -> p.familyId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        return ids.isEmpty()
                ? Map.of()
                : families.selectByIds(ids).stream()
                        .filter(f -> f.name != null)
                        .collect(Collectors.toMap(f -> f.id, (ProductFamilyRow f) -> f.name));
    }

    private Map<Long, ProductRow> productsOf(List<OfferRow> rows) {
        List<Long> ids = rows.stream()
                .map(o -> o.productId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        return ids.isEmpty()
                ? Map.of()
                : products.selectByIds(ids).stream().collect(Collectors.toMap(p -> p.id, Function.identity()));
    }

    /** 待审核 offer 的标题取提交草稿的款名。 */
    private Map<Long, String> pendingTitles(List<OfferRow> rows) {
        Map<Long, String> out = new java.util.HashMap<>();
        for (OfferRow o : rows) {
            if (o.productId == null && o.submissionId != null) {
                ProductSubmissionRow s = submissions.selectById(o.submissionId);
                Map<String, Object> payload = s == null ? null : support.read(s.payload, MAP);
                if (payload != null && payload.get("familyName") != null) {
                    out.put(o.id, String.valueOf(payload.get("familyName")));
                }
            }
        }
        return out;
    }

    OfferEditView editView(OfferRow o) {
        ProductRow p = o.productId == null ? null : products.selectById(o.productId);
        ProductSummaryView summary = p == null
                ? null
                : new ProductSummaryView(
                        p.id,
                        p.familyId,
                        p.categoryId,
                        p.title,
                        p.gtin,
                        p.brandId,
                        p.modelNumber,
                        p.mainImage,
                        support.readList(p.variantAttrs, VARIANTS),
                        ProductType.valueOf(p.productType),
                        ProductStatus.valueOf(p.status),
                        p.version);
        return new OfferEditView(
                o.id,
                o.sellerId,
                o.shopId,
                o.productId,
                o.familyId,
                o.submissionId,
                o.sellerSku,
                ItemCondition.valueOf(o.itemCondition),
                SaleMode.valueOf(o.saleMode),
                o.fulfillmentType,
                support.read(o.fulfillmentConfig, MAP),
                o.deliveryModes == null ? List.of() : support.readDeliveryModes(o.deliveryModes),
                o.freightTemplateId,
                o.handlingDays,
                o.warrantyTermsId,
                support.read(o.returnPolicy, ReturnPolicy.class),
                Boolean.TRUE.equals(o.giftOnly),
                o.titleSuffix,
                OfferStatus.valueOf(o.status),
                o.banReason,
                ContentReviewStatus.valueOf(o.contentReviewStatus),
                o.contentReviewNote,
                Boolean.TRUE.equals(o.publishIntent),
                CreatedVia.valueOf(o.createdVia),
                ProductSupport.instant(o.onShelfAt),
                o.version,
                summary,
                shelf.blockers(o),
                com.yuanyuan.product.domain.offer.CapFlags.has(
                        o.capFlags == null ? 0L : o.capFlags,
                        com.yuanyuan.product.domain.offer.CapFlags.NOT_SEARCHABLE),
                com.yuanyuan.product.domain.offer.CapFlags.priceHidden(o.capFlags == null ? 0L : o.capFlags));
    }
}
