package com.yuanyuan.search.domain;

import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.common.model.FulfillmentType;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * 商品索引文档（别名 item）：一个有可搜索在售 offer 的产品一个文档（搜索与导购“索引文档”）。
 * offers 摘要按设计展开为顶层字段 min_price / max_price / min_strike_price / offer_count / seller_ids / lowest_offer_id / in_stock。
 *
 * @param frontendCategoryIds 由前台类目映射推导（命中节点及其祖先），用于类目分面
 * @param ratingSort 评分排序值：评价少于 5 条按 0 处理
 */
public record ItemDocument(
        long productId,
        long familyId,
        String title,
        String gtin,
        String modelNumber,
        Long brandId,
        String brandName,
        List<Long> categoryIds,
        List<Long> frontendCategoryIds,
        List<Attr> attrs,
        BigDecimal minPrice,
        BigDecimal maxPrice,
        BigDecimal minStrikePrice,
        int offerCount,
        List<Long> sellerIds,
        long lowestOfferId,
        boolean inStock,
        List<FulfillmentType> fulfillmentTypes,
        boolean hasInstallService,
        List<DeliveryBy> deliveryModes,
        long sales,
        BigDecimal ratingAvg,
        int reviewCount,
        BigDecimal ratingSort,
        List<String> tags,
        List<String> extTags,
        boolean priceHidden,
        String slug,
        List<String> bulletPoints,
        String mainImage,
        Instant firstOnShelfTime,
        List<String> suggestInputs) {

    public record Attr(long attrId, String attrName, Long valueId, String value, BigDecimal numValue) {}
}
