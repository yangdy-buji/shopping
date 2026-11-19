package com.yuanyuan.search.application;

import com.yuanyuan.common.CursorPage;
import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.common.model.FulfillmentType;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collection;
import java.util.List;

/**
 * 搜索的商品数据源端口（模块内）：索引文档所需的产品、在售 offer 与前台类目。
 * 由商品模块的读接口实现（设计：OfferInternalApi.getProductForIndex / listIndexableProductIds、前台类目），
 * 价格与库存不在这里，搜索直接调 {@code PriceQueryApi.getProductPriceSummaries} 与 {@code StockQueryApi.batchGetStock}。
 *
 * <p>可索引判定（产品状态、服务类、gift_only、不可搜索标签、无有效价）在搜索模块内完成（{@code ItemDocumentFactory}），
 * 实现方如实返回原始数据即可。
 */
public interface SearchCatalogSource {

    /**
     * 按产品批量取索引数据（最多 200 个）；不存在的 productId 不在结果中（搜索据此删除文档）。
     * 每个产品只带在售（ON_SHELF）且已绑定该产品的 offer，含 gift_only 与不可搜索的（搜索自行排除）。
     */
    List<ProductForIndex> getProductsForIndex(Collection<Long> productIds);

    /**
     * 按 productId 升序游标列出候选产品（全量重建用）：至少应包含所有 ACTIVE 且有在售 offer 的产品，多给无妨（搜索会过滤）。
     *
     * @param cursor 上一页的 nextCursor，首页为空
     * @param limit 1–500
     */
    CursorPage<Long> listIndexableProductIds(String cursor, int limit);

    /** 款级评分（迭代 5 切片 5B：评价按款汇总）；没有评价的款不在结果中。 */
    /** offer 近 30 天净销量（综合排序与销量排序用，变更 iteration-5 #339）；没有数据的 offer 不在结果里。 */
    default java.util.Map<Long, Long> recentSales(Collection<Long> offerIds) {
        return java.util.Map.of();
    }

    default java.util.Map<Long, Rating> ratings(Collection<Long> familyIds) {
        return java.util.Map.of();
    }

    /** 款下全部产品 id（评价事件后按款重建）。 */
    default List<Long> productIdsOfFamily(long familyId) {
        return List.of();
    }

    /**
     * OpenSearch 不可用时的降级候选（商品模块 MySQL 查询）：ACTIVE、非服务、有在售 offer 的产品，标题词前缀匹配且在后台类目（含子类目）下；按 id 倒序。
     *
     * @param keyword 为空不按标题过滤
     * @param backendCategoryIds 为空不按类目过滤
     */
    default List<Long> searchCandidates(String keyword, Collection<Long> backendCategoryIds, int limit) {
        return List.of();
    }

    /** @param average 保留一位小数 */
    record Rating(BigDecimal average, int count) {}

    /** offer 所属产品（标签变更增量）；offer 不存在或还没绑定产品为空。 */
    default java.util.Optional<Long> productIdOfOffer(long offerId) {
        return java.util.Optional.empty();
    }

    /**
     * 商品 feed 数据（平台 SPI 计划 K4）：按 offer 取，任意状态都返回（下架的 offer 要在 feed 里标缺货）；
     * offer 不存在或还没绑定产品的不在结果里。最多 200 个。
     */
    default List<OfferForFeed> offersForFeed(Collection<Long> offerIds) {
        return List.of();
    }

    /** 前台类目全部启用节点（扁平列表，parentId 为空是一级类目），按 sort 升序。 */
    List<FrontendCategory> frontendCategories();

    /**
     * @param status ACTIVE / RETIRED / BLOCKED 等产品状态，只有 ACTIVE 进索引
     * @param productType GOODS / SERVICE / VIRTUAL：服务类一期不进搜索结果
     * @param categoryPath 后台类目路径上的全部 id（根到叶）
     * @param searchableAttrs 只放类目模板中 searchable 的属性值
     * @param mainImage 主图 URL
     * @param slug 款式 slug（详情页 /p/{slug}-{familyId}）
     */
    record ProductForIndex(
            long productId,
            long familyId,
            String status,
            String productType,
            String title,
            String slug,
            String gtin,
            String modelNumber,
            Long brandId,
            String brandName,
            List<Long> categoryPath,
            List<AttrValue> searchableAttrs,
            List<String> bulletPoints,
            String mainImage,
            List<OfferForIndex> offers) {}

    /**
     * @param searchable cap_flags 第 0 位：被标签拒绝 SEARCHABLE 时为 false（一期默认 true）
     * @param priceHidden cap_flags 第 3 位：隐藏价格（MAP 商品）
     * @param fulfillmentType 商品模块的履约类型：PHYSICAL、VOUCHER、CREDENTIAL（一期）
     * @param deliveryModes PLATFORM / SELLER
     * @param hasInstallService 挂了安装或送装服务
     * @param firstOnShelfAt 首次上架时间（新品排序）
     * @param tags offer 生效标签的 code（含产品标，extTags，变更 iteration-5 #480）
     */
    record OfferForIndex(
            long offerId,
            long sellerId,
            boolean giftOnly,
            boolean searchable,
            boolean priceHidden,
            FulfillmentType fulfillmentType,
            List<DeliveryBy> deliveryModes,
            boolean hasInstallService,
            Instant firstOnShelfAt,
            List<String> tags) {

        public OfferForIndex(
                long offerId,
                long sellerId,
                boolean giftOnly,
                boolean searchable,
                boolean priceHidden,
                FulfillmentType fulfillmentType,
                List<DeliveryBy> deliveryModes,
                boolean hasInstallService,
                Instant firstOnShelfAt) {
            this(
                    offerId,
                    sellerId,
                    giftOnly,
                    searchable,
                    priceHidden,
                    fulfillmentType,
                    deliveryModes,
                    hasInstallService,
                    firstOnShelfAt,
                    List.of());
        }
    }

    /**
     * @param attrName 买家可见的属性名（分面标题）
     * @param valueId 枚举值 id；自由文本或数值属性为空
     * @param numValue 数值属性的值（可为空）
     */
    record AttrValue(long attrId, String attrName, Long valueId, String value, BigDecimal numValue) {}

    /**
     * @param backendCategoryIds 映射到的后台类目（任意层级；搜索按产品的后台类目路径匹配，子类目自动包含）
     */
    record FrontendCategory(
            long id, Long parentId, String name, String slug, String image, int sort, List<Long> backendCategoryIds) {}

    /**
     * 商品 feed 用的 offer 视图（K4）。
     *
     * @param offerStatus ON_SHELF 以外都视为不可售
     * @param productStatus ACTIVE / RETIRED / BLOCKED 等
     * @param productType GOODS / SERVICE / VIRTUAL
     * @param sellable cap_flags 第 2 位未置位
     * @param recurring 订阅类计费（按期扣款）
     * @param title 产品标题 + 规格后缀
     * @param description 卖点（bullet points）拼成的文本，没有为空
     * @param image 主图 URL
     * @param gtin offer 上的 GTIN（未校验）
     * @param condition NEW / REFURBISHED / USED
     * @param ageRestricted 合规信息里有年龄限制
     * @param categoryPathNames 后台类目路径名（根到叶）
     * @param familySlug 款式 slug（详情页 /p/{familySlug}-{familyId}）
     */
    record OfferForFeed(
            long offerId,
            long productId,
            long familyId,
            String familySlug,
            String offerStatus,
            String productStatus,
            String productType,
            FulfillmentType fulfillmentType,
            boolean giftOnly,
            boolean searchable,
            boolean sellable,
            boolean priceHidden,
            boolean recurring,
            String title,
            String description,
            String image,
            String gtin,
            String brandName,
            String modelNumber,
            String condition,
            boolean ageRestricted,
            List<String> categoryPathNames) {}
}
