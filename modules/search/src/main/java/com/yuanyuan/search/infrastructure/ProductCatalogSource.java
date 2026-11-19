package com.yuanyuan.search.infrastructure;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.CursorPage;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.model.ServiceType;
import com.yuanyuan.product.api.CustomerReviewApi;
import com.yuanyuan.product.api.OfferInternalApi;
import com.yuanyuan.product.api.OfferInternalApi.IndexAttrValue;
import com.yuanyuan.product.api.OfferInternalApi.OfferSnapshotView;
import com.yuanyuan.product.api.OfferInternalApi.ProductIndexView;
import com.yuanyuan.product.api.OfferServiceView;
import com.yuanyuan.product.api.OfferStatus;
import com.yuanyuan.product.api.ProductBuyerApi;
import com.yuanyuan.product.api.ProductBuyerApi.FrontendCategoryNode;
import com.yuanyuan.search.application.SearchCatalogSource;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * 数据源端口的实现：调用商品模块的读接口（product :: api）。放在 search 模块内，因为调用矩阵只允许 search → product。
 *
 * <ul>
 *   <li>产品：{@link OfferInternalApi#getProductsForIndex}（批量，不存在的不返回）；slug 取款式 slug（详情页
 *       /p/{familySlug}-{familyId}）；categoryPath 为后台类目路径（根到叶）
 *   <li>offer：只保留 ON_SHELF（商品已按在售过滤，这里再兜底一次）；gift_only 与不可搜索的原样返回，由 ItemDocumentFactory 排除
 *   <li>cap_flags：置位表示被拒绝（ext_capability_bit：0 不可搜索、3 隐藏价格），所以 searchable = 第 0 位未置位，
 *       priceHidden = 第 3 位置位
 *   <li>前台类目：{@link ProductBuyerApi#getFrontendCategoryTree}（只含启用节点，停用父节点的子树不出现）拍平，按 sort 先序
 * </ul>
 */
@Component
public class ProductCatalogSource implements SearchCatalogSource {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(ProductCatalogSource.class);

    static final long CAP_NOT_SEARCHABLE = 1L;
    static final long CAP_HIDE_PRICE = 1L << 3;
    static final long CAP_NOT_SELLABLE = 1L << 2;
    private static final int MAX_BATCH = 200;

    private final OfferInternalApi offers;
    private final ProductBuyerApi buyer;
    private final CustomerReviewApi reviews;

    public ProductCatalogSource(OfferInternalApi offers, ProductBuyerApi buyer) {
        this(offers, buyer, null);
    }

    /** reviews 为评价读接口（款级评分，迭代 5 切片 5B）；为空时不带评分。 */
    @Autowired
    public ProductCatalogSource(OfferInternalApi offers, ProductBuyerApi buyer, CustomerReviewApi reviews) {
        this.offers = offers;
        this.buyer = buyer;
        this.reviews = reviews;
    }

    private static final int RECENT_SALES_DAYS = 30;

    @Override
    public Map<Long, Long> recentSales(Collection<Long> offerIds) {
        try {
            return offers.recentUnitsSold(offerIds, RECENT_SALES_DAYS);
        } catch (RuntimeException e) {
            // 销量只是排序加权，取不到不能让建索引失败
            log.warn(
                    "recent sales unavailable, indexing with zero: cause={}",
                    e.getClass().getSimpleName());
            return Map.of();
        }
    }

    @Override
    public Map<Long, Rating> ratings(Collection<Long> familyIds) {
        if (reviews == null || familyIds.isEmpty()) {
            return Map.of();
        }
        Map<Long, Rating> out = new HashMap<>();
        reviews.summaries(familyIds).forEach((f, s) -> out.put(f, new Rating(s.average(), s.count())));
        return out;
    }

    @Override
    public List<Long> productIdsOfFamily(long familyId) {
        return reviews == null ? List.of() : reviews.productIdsOfFamily(familyId);
    }

    @Override
    public List<Long> searchCandidates(String keyword, Collection<Long> backendCategoryIds, int limit) {
        return offers.searchFallbackProductIds(keyword, backendCategoryIds, limit);
    }

    @Override
    public java.util.Optional<Long> productIdOfOffer(long offerId) {
        return offers.batchGetOfferSnapshot(List.of(offerId)).stream()
                .findFirst()
                .map(OfferSnapshotView::productId);
    }

    @Override
    public List<ProductForIndex> getProductsForIndex(Collection<Long> productIds) {
        if (productIds == null || productIds.isEmpty()) {
            return List.of();
        }
        List<Long> ids = productIds.stream().distinct().toList();
        if (ids.size() > MAX_BATCH) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "search.productBatchLimit"));
        }
        return offers.getProductsForIndex(ids).stream()
                .map(ProductCatalogSource::toProduct)
                .toList();
    }

    static ProductForIndex toProduct(ProductIndexView p) {
        return new ProductForIndex(
                p.productId(),
                p.familyId(),
                p.status() == null ? null : p.status().name(),
                p.productType() == null ? null : p.productType().name(),
                p.title(),
                p.familySlug(),
                p.gtin(),
                p.modelNumber(),
                p.brandId(),
                p.brandName(),
                p.categoryPathIds() == null ? List.of() : List.copyOf(p.categoryPathIds()),
                p.searchableAttrValues() == null
                        ? List.of()
                        : p.searchableAttrValues().stream()
                                .map(ProductCatalogSource::toAttr)
                                .toList(),
                p.bulletPoints() == null ? List.of() : List.copyOf(p.bulletPoints()),
                p.mainImage(),
                p.offers() == null
                        ? List.of()
                        : p.offers().stream()
                                .filter(o -> o.offerStatus() == OfferStatus.ON_SHELF)
                                .map(ProductCatalogSource::toOffer)
                                .toList());
    }

    static OfferForIndex toOffer(OfferSnapshotView o) {
        return new OfferForIndex(
                o.offerId(),
                o.sellerId(),
                // 服务 offer 不单独售卖，与赠品专用一样不进搜索（迭代 6 切片 6A）
                o.giftOnly() || o.fulfillmentType() == com.yuanyuan.common.model.FulfillmentType.SERVICE_APPOINTMENT,
                (o.capFlags() & CAP_NOT_SEARCHABLE) == 0,
                (o.capFlags() & CAP_HIDE_PRICE) != 0,
                o.fulfillmentType(),
                o.deliveryModes() == null ? List.of() : List.copyOf(o.deliveryModes()),
                hasInstallService(o.services()),
                o.firstOnShelfAt(),
                o.tags() == null
                        ? List.of()
                        : o.tags().keySet().stream().sorted().toList());
    }

    /** 挂了安装或送装服务（迭代 6 送装上线前商品返回空列表，恒为 false）。 */
    static boolean hasInstallService(List<OfferServiceView> services) {
        return services != null
                && services.stream()
                        .anyMatch(s -> s.kind() == ServiceType.INSTALL || s.kind() == ServiceType.DELIVERY_INSTALL);
    }

    static AttrValue toAttr(IndexAttrValue a) {
        return new AttrValue(a.attrId(), a.attrName(), a.valueId(), a.value(), a.number());
    }

    @Override
    public List<OfferForFeed> offersForFeed(Collection<Long> offerIds) {
        if (offerIds == null || offerIds.isEmpty()) {
            return List.of();
        }
        List<Long> ids = offerIds.stream().distinct().toList();
        if (ids.size() > MAX_BATCH) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "search.productBatchLimit"));
        }
        List<OfferSnapshotView> snapshots = offers.batchGetOfferSnapshot(ids);
        if (snapshots.isEmpty()) {
            return List.of();
        }
        Map<Long, ProductIndexView> products = new HashMap<>();
        offers.getProductsForIndex(snapshots.stream()
                        .map(OfferSnapshotView::productId)
                        .distinct()
                        .toList())
                .forEach(p -> products.put(p.productId(), p));
        List<OfferForFeed> out = new ArrayList<>();
        for (OfferSnapshotView o : snapshots) {
            ProductIndexView p = products.get(o.productId());
            if (p != null) {
                out.add(toFeed(o, p));
            }
        }
        return out;
    }

    static OfferForFeed toFeed(OfferSnapshotView o, ProductIndexView p) {
        String suffix = o.titleSuffix() == null || o.titleSuffix().isBlank()
                ? ""
                : " " + o.titleSuffix().strip();
        String description = p.bulletPoints() == null
                ? null
                : String.join(
                        "\n",
                        p.bulletPoints().stream()
                                .filter(b -> b != null && !b.isBlank())
                                .map(String::strip)
                                .toList());
        return new OfferForFeed(
                o.offerId(),
                o.productId(),
                o.familyId(),
                p.familySlug(),
                o.offerStatus() == null ? null : o.offerStatus().name(),
                p.status() == null ? null : p.status().name(),
                o.productType() == null ? null : o.productType().name(),
                o.fulfillmentType(),
                o.giftOnly(),
                (o.capFlags() & CAP_NOT_SEARCHABLE) == 0,
                (o.capFlags() & CAP_NOT_SELLABLE) == 0,
                (o.capFlags() & CAP_HIDE_PRICE) != 0,
                o.billingMode() == com.yuanyuan.product.api.BillingMode.RECURRING,
                (o.title() == null ? "" : o.title().strip()) + suffix,
                description == null || description.isBlank() ? null : description,
                o.image() != null && !o.image().isBlank() ? o.image() : p.mainImage(),
                o.gtin(),
                p.brandName(),
                p.modelNumber(),
                o.condition() == null ? null : o.condition().name(),
                o.compliance() != null && o.compliance().ageRestricted() != null,
                p.categoryPathNames() == null ? List.of() : List.copyOf(p.categoryPathNames()));
    }

    @Override
    public CursorPage<Long> listIndexableProductIds(String cursor, int limit) {
        Long after;
        try {
            after = cursor == null || cursor.isBlank() ? null : Long.valueOf(cursor);
        } catch (NumberFormatException e) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "search.invalidCursor"));
        }
        return offers.listIndexableProductIds(after, Math.max(1, Math.min(limit, 500)));
    }

    @Override
    public List<FrontendCategory> frontendCategories() {
        List<FrontendCategory> out = new ArrayList<>();
        flatten(buyer.getFrontendCategoryTree(), null, out);
        return out;
    }

    private static void flatten(List<FrontendCategoryNode> nodes, Long parentId, List<FrontendCategory> out) {
        if (nodes == null) {
            return;
        }
        for (FrontendCategoryNode n : nodes) {
            out.add(new FrontendCategory(
                    n.frontendCategoryId(),
                    parentId,
                    n.name(),
                    n.slug(),
                    n.icon(),
                    n.sort(),
                    n.categoryIds() == null ? List.of() : List.copyOf(n.categoryIds())));
            flatten(n.children(), n.frontendCategoryId(), out);
        }
    }
}
