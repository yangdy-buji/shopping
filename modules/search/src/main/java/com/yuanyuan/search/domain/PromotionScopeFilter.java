package com.yuanyuan.search.domain;

import com.yuanyuan.common.model.FulfillmentType;
import java.util.Collection;
import java.util.List;
import java.util.Set;

/**
 * 活动商品筛选（买家搜索 {@code promotion} 参数，变更 iteration-5 #760）：营销活动的适用范围换算成产品文档上的条件，
 * 口径与营销 ScopeMatcher 一致——卖家相同；履约类型限定时须含其一；排除优先（产品、标签）；包含条件之间取并集（后台类目路径任一层、品牌、产品、标签），
 * 没有任何包含条件时为该卖家全店。OpenSearch 查询（ItemSearcher）与降级查询（DegradedSearch）共用本判定。
 *
 * <p>与计价的差异（只影响列表，凑单金额以购物车计价为准）：索引按产品，offer 级范围已由营销换算成所属产品；索引不区分特价，
 * 不参与特价的活动列表里仍可能出现特价商品。
 *
 * @param label 买家可见的活动说明（结果页标题）
 * @param restricted 原范围有包含条件（含 offer 级）；有包含条件但换算后都为空时没有商品匹配，而不是退化为全店
 */
public record PromotionScopeFilter(
        long promotionId,
        String label,
        long sellerId,
        Set<String> fulfillmentTypes,
        boolean restricted,
        Set<Long> categoryIds,
        Set<Long> brandIds,
        Set<Long> productIds,
        Set<String> tagCodes,
        Set<Long> excludeProductIds,
        Set<String> excludeTagCodes) {

    public PromotionScopeFilter {
        fulfillmentTypes = copy(fulfillmentTypes);
        categoryIds = copy(categoryIds);
        brandIds = copy(brandIds);
        productIds = copy(productIds);
        tagCodes = copy(tagCodes);
        excludeProductIds = copy(excludeProductIds);
        excludeTagCodes = copy(excludeTagCodes);
    }

    /** 降级查询（内存过滤）用的同一判定。 */
    public boolean matches(ItemDocument d) {
        // 0 = 所有商家（跨商家平台券，变更 iteration-5 #1067）
        if (sellerId != 0 && (d.sellerIds() == null || !d.sellerIds().contains(sellerId))) {
            return false;
        }
        if (!fulfillmentTypes.isEmpty()
                && (d.fulfillmentTypes() == null
                        || d.fulfillmentTypes().stream()
                                .map(FulfillmentType::name)
                                .noneMatch(fulfillmentTypes::contains))) {
            return false;
        }
        List<String> tags = d.extTags() == null ? List.of() : d.extTags();
        if (excludeProductIds.contains(d.productId()) || tags.stream().anyMatch(excludeTagCodes::contains)) {
            return false;
        }
        if (!restricted) {
            return true;
        }
        return intersects(categoryIds, d.categoryIds())
                || (d.brandId() != null && brandIds.contains(d.brandId()))
                || productIds.contains(d.productId())
                || tags.stream().anyMatch(tagCodes::contains);
    }

    private static boolean intersects(Set<Long> set, Collection<Long> values) {
        return values != null && values.stream().anyMatch(set::contains);
    }

    private static <T> Set<T> copy(Set<T> s) {
        return s == null ? Set.of() : Set.copyOf(s);
    }
}
