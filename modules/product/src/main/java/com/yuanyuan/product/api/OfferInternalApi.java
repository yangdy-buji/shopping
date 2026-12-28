package com.yuanyuan.product.api;

import com.yuanyuan.common.CursorPage;
import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.common.model.FulfillmentType;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/** 内部模块调用：下单快照、按产品取在售 offer、搜索索引回查（商品领域页“服务接口”OfferInternalApi）。 */
public interface OfferInternalApi {

    /** 交易、营销、售后、履约用：offer 与产品的下单快照（最多 200 个；未绑定产品与不存在的 offer 不在结果中）。 */
    List<OfferSnapshotView> batchGetOfferSnapshot(List<Long> offerIds);

    /** offer 最近 days 天的净销量（offer_daily_sales，搜索排序用，变更 iteration-5 #339）；没有销量的 offer 不在结果里。 */
    default java.util.Map<Long, Long> recentUnitsSold(java.util.Collection<Long> offerIds, int days) {
        return java.util.Map.of();
    }

    /** 产品下的在售 offer（含 gift_only，调用方按 giftOnly 过滤）。 */
    List<OfferSnapshotView> listOnShelfOffersByProduct(long productId);

    /** 搜索回查：产品、款、类目路径、品牌、属性、前台类目与在售 offers；不存在抛 PRODUCT_NOT_FOUND。 */
    ProductIndexView getProductForIndex(long productId);

    /**
     * 搜索回查的批量版本（全量重建与增量共用，最多 200 个）：不存在的 productId 不在结果中，顺序与入参一致。
     * 迭代 1 切片 4 新增（设计只有单个的 getProductForIndex，逐个回查 1 万个产品太慢）。
     */
    List<ProductIndexView> getProductsForIndex(List<Long> productIds);

    /**
     * 全量重建索引：按 id 升序返回 ACTIVE 产品 id。CursorPage 用 common 的实现，nextCursor 为最后一个 id 的十进制字符串，
     * 无下一页为 null（设计为 CursorPage&lt;Long&gt;(items, Long nextCursor)）。
     */
    CursorPage<Long> listIndexableProductIds(Long afterId, int size);

    /**
     * 搜索降级（非功能与安全基线 §4，切片 U2）：OpenSearch 不可用时的候选产品 id。ACTIVE、非服务类、有在售 offer；
     * keyword 按词做标题前缀匹配（全部词都要命中，最多取前 5 个词）；categoryIds 含其全部子类目。按 id 倒序，不超过 limit（上限 200）。
     * 只给候选：可售判定、价格与隐藏价格由搜索按建索引的同一套规则判定。
     */
    List<Long> searchFallbackProductIds(String keyword, java.util.Collection<Long> categoryIds, int limit);

    /**
     * 下单快照：交易写入订单行，售后、履约、营销复用。
     *
     * @param shipRestriction 已合并类目默认（产品为空时取类目）
     * @param tags 生效标签（一期不启用，恒为空）
     * @param propagatedAttrs 传播到购物车与订单行的商品参数（一期不启用，恒为空）
     * @param capFlags 能力位图，置位表示被拒绝：0 不可搜索 / 1 不可加购 / 2 不可售 / 3 隐藏价格（ext_capability_bit）
     * @param firstOnShelfAt 首次上架时间（offer.first_on_shelf_at，再次上架不变；从未上架为空），搜索新品排序用
     * @param pickupOnly 只能到店自提、不能走快递（类目是生鲜，cn-#147）
     */
    record OfferSnapshotView(
            long offerId,
            long productId,
            long familyId,
            long categoryId,
            long sellerId,
            long shopId,
            String sellerSku,
            String title,
            String titleSuffix,
            String image,
            List<VariantAttr> variantAttrs,
            ProductType productType,
            String gtin,
            ItemCondition condition,
            SaleMode saleMode,
            BillingMode billingMode,
            FulfillmentType fulfillmentType,
            Map<String, Object> fulfillmentConfig,
            List<DeliveryBy> deliveryModes,
            String taxCode,
            Long freightTemplateId,
            BigDecimal weightLb,
            Integer handlingDays,
            ReturnPolicy returnPolicy,
            WarrantyView warranty,
            boolean giftOnly,
            ServiceSpec serviceSpec,
            List<OfferServiceView> services,
            Compliance compliance,
            ShipRestriction shipRestriction,
            Map<String, Object> tags,
            List<ExtAttrOption> extAttrOptions,
            long capFlags,
            Map<String, String> propagatedAttrs,
            OfferStatus offerStatus,
            ProductStatus productStatus,
            int offerVersion,
            int productVersion,
            Instant firstOnShelfAt,
            boolean pickupOnly) {}

    /**
     * 搜索文档来源（按产品；搜索按 familyId 折叠）。
     *
     * @param categoryPathIds 后台类目路径（根到叶）
     * @param frontendCategoryIds 绑定了该叶子类目的前台类目
     * @param offers 在售 offers（含 gift_only，搜索按 giftOnly 排除）
     * @param searchableAttrValues 类目模板中 searchable 的属性值，每个枚举值一条（带 valueId，供属性筛选与分面）；
     *     切片 4 新增（attrs 只有展示名，没有 valueId）
     */
    record ProductIndexView(
            long productId,
            long familyId,
            String familyName,
            String familySlug,
            long categoryId,
            List<Long> categoryPathIds,
            List<String> categoryPathNames,
            List<Long> frontendCategoryIds,
            Long brandId,
            String brandName,
            ProductType productType,
            String title,
            String gtin,
            String modelNumber,
            String mainImage,
            String slug,
            String url,
            List<VariantAttr> variantAttrs,
            List<AttrDisplay> attrs,
            List<String> bulletPoints,
            ProductStatus status,
            int version,
            Instant createdAt,
            Instant updatedAt,
            List<OfferSnapshotView> offers,
            List<IndexAttrValue> searchableAttrValues) {}

    /**
     * 索引用属性值：枚举属性每个取值一条（valueId 非空）；文本属性 valueId 为空、value 为文本；数值属性 number 非空。
     *
     * @param attrName 买家可见的属性名（分面标题）
     */
    record IndexAttrValue(long attrId, String attrName, Long valueId, String value, BigDecimal number) {}
}
