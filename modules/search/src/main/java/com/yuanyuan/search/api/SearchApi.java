package com.yuanyuan.search.api;

import com.yuanyuan.common.Money;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/** 买家端搜索、类目列表与前台类目树（web-buyer 调用）。 */
public interface SearchApi {

    /** 每页最多 48 条；页码 × 每页条数不超过 {@link #MAX_WINDOW}（限制最大翻页深度）。 */
    int MAX_SIZE = 48;

    int MAX_WINDOW = 1000;

    SearchResultView search(SearchQuery query);

    /** 前台类目树（启用节点，按 sort 排序），短时缓存。 */
    List<CategoryNodeView> categoryTree();

    /**
     * 详情页面包屑（变更 iteration-5 #810）：绑定该后台类目的最深前台类目，自一级类目到该节点；没有绑定时为空列表，不抛异常。
     */
    List<CategoryCrumb> categoryTrail(long backendCategoryId);

    /**
     * 同类推荐（停产详情页“同类推荐”，商品领域页“URL 与 SEO”）：同一后台类目下有货的其他款，按相关度取前 limit 个；
     * 排除 excludeFamilyId。搜索不可用或参数无效时返回空列表（推荐位不展示），不抛异常。
     */
    List<ItemCardView> similarItems(long categoryId, long excludeFamilyId, int limit);

    /** 联想词（目标 50 毫秒）：OpenSearch 不可用或降级时返回空列表，不抛异常。limit 上限 10。 */
    List<SuggestItem> suggest(String prefix, int limit);

    /** 热搜词：运营配置 + 按天统计合成；上限 20。 */
    List<String> hotTerms(int limit);

    /** 结果点击计数（只进按天汇总的查询统计，不关联买家；疑似个人信息的词丢弃）。 */
    void recordClick(String query);

    /** sitemap 文件内容；name 为 index、categories、pages 或 products-N，不存在时为空。 */
    java.util.Optional<byte[]> sitemapFile(String name);

    /**
     * Google Merchant Center 商品 feed 文件（平台 SPI 计划 K4）；name 只接受 google-merchant.xml，开关 search.merchant-feed
     * 关闭或文件尚未生成时为空。
     */
    default java.util.Optional<byte[]> merchantFeedFile(String name) {
        return java.util.Optional.empty();
    }

    /**
     * @param text 联想词
     * @param targetCategoryId 可直达的前台类目，没有为空
     */
    record SuggestItem(String text, Long targetCategoryId, String targetCategoryName) {}

    /**
     * @param keyword 为空时按类目浏览
     * @param attrFilters attrId → valueIds：同一属性内为“或”，不同属性之间为“且”
     * @param fulfillmentType 履约类型筛选（商品模块取值：PHYSICAL、VOUCHER、CREDENTIAL）
     * @param deliveryBy PLATFORM / SELLER
     * @param sort 为空按 RELEVANCE
     * @param page 从 1 开始
     * @param tags 标签筛选（多个为“且”）：只接受定义 buyer_visible 的 code，其他忽略（内部标签不能被探测，变更 iteration-5 #481）
     * @param promotionId 活动商品筛选（购物车凑单提示 “Shop qualifying items”，变更 iteration-5 #760）：只返回该活动适用范围内的商品；
     *     活动未生效（未开始、暂停、已结束）或不存在时返回空结果，{@link SearchResultView#promotion()} 为空
     */
    record SearchQuery(
            String keyword,
            Long frontendCategoryId,
            List<Long> brandIds,
            BigDecimal minPrice,
            BigDecimal maxPrice,
            Map<Long, List<Long>> attrFilters,
            boolean inStockOnly,
            String fulfillmentType,
            String deliveryBy,
            SortType sort,
            int page,
            int size,
            List<String> tags,
            Long promotionId,
            Long couponTemplateId) {

        /** 价格区间 min > max 时自动交换（主流做法，变更 iteration-5 #737，UAT E13），不静默返回 0 结果。 */
        public SearchQuery {
            if (minPrice != null && maxPrice != null && minPrice.compareTo(maxPrice) > 0) {
                BigDecimal swap = minPrice;
                minPrice = maxPrice;
                maxPrice = swap;
            }
        }

        /** 不按券筛选的旧构造器（cn-#56 追加 couponTemplateId 前的全部字段）。 */
        public SearchQuery(
                String keyword,
                Long frontendCategoryId,
                List<Long> brandIds,
                BigDecimal minPrice,
                BigDecimal maxPrice,
                Map<Long, List<Long>> attrFilters,
                boolean inStockOnly,
                String fulfillmentType,
                String deliveryBy,
                SortType sort,
                int page,
                int size,
                List<String> tags,
                Long promotionId) {
            this(
                    keyword,
                    frontendCategoryId,
                    brandIds,
                    minPrice,
                    maxPrice,
                    attrFilters,
                    inStockOnly,
                    fulfillmentType,
                    deliveryBy,
                    sort,
                    page,
                    size,
                    tags,
                    promotionId,
                    null);
        }

        public SearchQuery(
                String keyword,
                Long frontendCategoryId,
                List<Long> brandIds,
                BigDecimal minPrice,
                BigDecimal maxPrice,
                Map<Long, List<Long>> attrFilters,
                boolean inStockOnly,
                String fulfillmentType,
                String deliveryBy,
                SortType sort,
                int page,
                int size,
                List<String> tags) {
            this(
                    keyword,
                    frontendCategoryId,
                    brandIds,
                    minPrice,
                    maxPrice,
                    attrFilters,
                    inStockOnly,
                    fulfillmentType,
                    deliveryBy,
                    sort,
                    page,
                    size,
                    tags,
                    null,
                    null);
        }

        public SearchQuery(
                String keyword,
                Long frontendCategoryId,
                List<Long> brandIds,
                BigDecimal minPrice,
                BigDecimal maxPrice,
                Map<Long, List<Long>> attrFilters,
                boolean inStockOnly,
                String fulfillmentType,
                String deliveryBy,
                SortType sort,
                int page,
                int size) {
            this(
                    keyword,
                    frontendCategoryId,
                    brandIds,
                    minPrice,
                    maxPrice,
                    attrFilters,
                    inStockOnly,
                    fulfillmentType,
                    deliveryBy,
                    sort,
                    page,
                    size,
                    List.of());
        }

        public SearchQuery withTags(List<String> codes) {
            return new SearchQuery(
                    keyword,
                    frontendCategoryId,
                    brandIds,
                    minPrice,
                    maxPrice,
                    attrFilters,
                    inStockOnly,
                    fulfillmentType,
                    deliveryBy,
                    sort,
                    page,
                    size,
                    codes,
                    promotionId,
                    couponTemplateId);
        }

        public SearchQuery withPromotion(Long id) {
            return new SearchQuery(
                    keyword,
                    frontendCategoryId,
                    brandIds,
                    minPrice,
                    maxPrice,
                    attrFilters,
                    inStockOnly,
                    fulfillmentType,
                    deliveryBy,
                    sort,
                    page,
                    size,
                    tags,
                    id,
                    couponTemplateId);
        }

        /** 按券适用范围筛选（cn-#56）；与按活动筛选互斥。 */
        public SearchQuery withCoupon(Long templateId) {
            return new SearchQuery(
                    keyword,
                    frontendCategoryId,
                    brandIds,
                    minPrice,
                    maxPrice,
                    attrFilters,
                    inStockOnly,
                    fulfillmentType,
                    deliveryBy,
                    sort,
                    page,
                    size,
                    tags,
                    promotionId,
                    templateId);
        }
    }

    /**
     * @param total 款数（family_id 去重计数）
     * @param relaxedQuery 原查询零结果，已减少匹配词重试
     * @param didYouMean 零结果时的拼写建议，没有为空
     * @param redirectUrl 搜索词干预的跳转（站内路径），此时没有结果
     * @param degraded OpenSearch 不可用，结果来自 MySQL 降级查询：可能不完整，没有分面
     * @param promotion 按活动筛选且活动生效时的活动说明（结果页标题），其他情况为空（变更 iteration-5 #760）；按券筛选（cn-#56）时为券模板 id 与券名
     */
    record SearchResultView(
            long total,
            int page,
            int size,
            List<ItemCardView> items,
            List<Facet> facets,
            boolean relaxedQuery,
            String didYouMean,
            String redirectUrl,
            boolean degraded,
            PromotionInfo promotion) {

        public SearchResultView(
                long total,
                int page,
                int size,
                List<ItemCardView> items,
                List<Facet> facets,
                boolean relaxedQuery,
                String didYouMean,
                String redirectUrl,
                boolean degraded) {
            this(total, page, size, items, facets, relaxedQuery, didYouMean, redirectUrl, degraded, null);
        }

        public SearchResultView withPromotion(PromotionInfo p) {
            return new SearchResultView(
                    total, page, size, items, facets, relaxedQuery, didYouMean, redirectUrl, degraded, p);
        }
    }

    /** @param label 买家可见的活动说明，如 “Save $10 on $150+”（与活动标签同一文案） */
    record PromotionInfo(long id, String label) {}

    /**
     * 列表卡片（代表变体）：一期只展示索引价格，不展示到手价；priceHidden 时不返回价格与划线价。
     *
     * @param familyId 详情页 URL /p/{slug}-{familyId}?v={productId}
     * @param variantCount 命中筛选的同款规格数（卡片“N 种规格”）
     * @param fulfillmentTypes 可索引 offer 的履约类型（PHYSICAL / VOUCHER / CREDENTIAL）；买家端列表只对纯实物开放一键加购（变更 iteration-5 #690）
     */
    record ItemCardView(
            long productId,
            long familyId,
            String slug,
            long lowestOfferId,
            String title,
            String mainImage,
            String brandName,
            Money minPrice,
            Money minStrikePrice,
            boolean priceHidden,
            int offerCount,
            int variantCount,
            boolean inStock,
            boolean hasInstallService,
            List<String> tags,
            List<String> fulfillmentTypes) {}

    /** @param key brand / category / attr:{attrId} / tag */
    record Facet(String name, String key, List<FacetBucket> buckets) {}

    record FacetBucket(String value, String label, long count) {}

    /** 面包屑的一级：买家类目页 /c/{slug}-{id}。 */
    record CategoryCrumb(long id, String name, String slug) {}

    record CategoryNodeView(
            long id, Long parentId, String name, String slug, String image, List<CategoryNodeView> children) {}
}
