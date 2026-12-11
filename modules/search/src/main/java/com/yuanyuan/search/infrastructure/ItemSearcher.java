package com.yuanyuan.search.infrastructure;

import com.yuanyuan.search.api.SearchApi.Facet;
import com.yuanyuan.search.api.SearchApi.ItemCardView;
import com.yuanyuan.search.api.SortType;
import com.yuanyuan.search.domain.PromotionScopeFilter;
import com.yuanyuan.search.domain.TermRuleSet;
import java.math.BigDecimal;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * 查询构造与结果解析（搜索与导购“查询能力”“同款折叠与代表变体”）：
 * <ul>
 *   <li>筛选作用在产品文档上，再按 family_id 折叠；外层排序决定款的先后，代表变体经 inner_hits 取：有货 → 有效价最低 → product_id
 *   <li>total 为 family_id 的 cardinality（1 万量级精确）；分面按产品文档计数
 *   <li>关键词：title（最高权重）、brand_name、bullet_points（低权重）跨字段匹配，gtin / 型号精确命中；综合排序叠加 log1p(销量)
 * </ul>
 *
 * <p>本类管入口与条件、结果类型；请求构造在 {@link ItemSearchRequests}，结果解析在 {@link ItemSearchResults}（iteration-5 #894）。
 */
public class ItemSearcher {

    private final ItemIndexStore store;
    private final ItemSearchRequests requests;

    public ItemSearcher(ItemIndexStore store, JsonMapper json) {
        this.store = store;
        this.requests = new ItemSearchRequests(json);
    }

    /**
     * @param backendCategoryIds 前台类目展开后的后台类目；为空不过滤，空集合表示类目下没有映射（无结果）
     * @param productIds 按 id 取（首页商品楼层）：不折叠、不算分面
     * @param categoryFacet 类目分面只统计这些前台类目（id → 名称），为空不出类目分面
     * @param relaxed 减少匹配词重试（至少匹配一半的词）
     * @param withSuggest 附带拼写建议
     * @param excludedFamilyIds 排除的款（搜索词干预隐藏的商品、已置顶的商品）
     * @param boosts 搜索词干预的提权与降权（只在综合排序生效）
     * @param tags 标签筛选（ext_tags，多个为“且”）
     * @param tagFacet 标签分面只统计这些 code（code → 展示名），为空不出标签分面
     * @param promotion 活动商品筛选（变更 iteration-5 #760），为空不过滤；没有活动时查询结构不变（快照测试保证）
     */
    public record Criteria(
            String keyword,
            boolean relaxed,
            Collection<Long> backendCategoryIds,
            List<Long> brandIds,
            BigDecimal minPrice,
            BigDecimal maxPrice,
            Map<Long, List<Long>> attrFilters,
            boolean inStockOnly,
            String fulfillmentType,
            String deliveryBy,
            List<Long> productIds,
            SortType sort,
            int from,
            int size,
            Map<Long, String> categoryFacet,
            boolean withSuggest,
            List<Long> excludedFamilyIds,
            List<TermRuleSet.Boost> boosts,
            List<String> tags,
            Map<String, String> tagFacet,
            PromotionScopeFilter promotion) {

        public Criteria(
                String keyword,
                boolean relaxed,
                Collection<Long> backendCategoryIds,
                List<Long> brandIds,
                BigDecimal minPrice,
                BigDecimal maxPrice,
                Map<Long, List<Long>> attrFilters,
                boolean inStockOnly,
                String fulfillmentType,
                String deliveryBy,
                List<Long> productIds,
                SortType sort,
                int from,
                int size,
                Map<Long, String> categoryFacet,
                boolean withSuggest,
                List<Long> excludedFamilyIds,
                List<TermRuleSet.Boost> boosts,
                List<String> tags,
                Map<String, String> tagFacet) {
            this(
                    keyword,
                    relaxed,
                    backendCategoryIds,
                    brandIds,
                    minPrice,
                    maxPrice,
                    attrFilters,
                    inStockOnly,
                    fulfillmentType,
                    deliveryBy,
                    productIds,
                    sort,
                    from,
                    size,
                    categoryFacet,
                    withSuggest,
                    excludedFamilyIds,
                    boosts,
                    tags,
                    tagFacet,
                    null);
        }

        public Criteria(
                String keyword,
                boolean relaxed,
                Collection<Long> backendCategoryIds,
                List<Long> brandIds,
                BigDecimal minPrice,
                BigDecimal maxPrice,
                Map<Long, List<Long>> attrFilters,
                boolean inStockOnly,
                String fulfillmentType,
                String deliveryBy,
                List<Long> productIds,
                SortType sort,
                int from,
                int size,
                Map<Long, String> categoryFacet,
                boolean withSuggest,
                List<Long> excludedFamilyIds,
                List<TermRuleSet.Boost> boosts) {
            this(
                    keyword,
                    relaxed,
                    backendCategoryIds,
                    brandIds,
                    minPrice,
                    maxPrice,
                    attrFilters,
                    inStockOnly,
                    fulfillmentType,
                    deliveryBy,
                    productIds,
                    sort,
                    from,
                    size,
                    categoryFacet,
                    withSuggest,
                    excludedFamilyIds,
                    boosts,
                    List.of(),
                    null);
        }

        public Criteria(
                String keyword,
                boolean relaxed,
                Collection<Long> backendCategoryIds,
                List<Long> brandIds,
                BigDecimal minPrice,
                BigDecimal maxPrice,
                Map<Long, List<Long>> attrFilters,
                boolean inStockOnly,
                String fulfillmentType,
                String deliveryBy,
                List<Long> productIds,
                SortType sort,
                int from,
                int size,
                Map<Long, String> categoryFacet,
                boolean withSuggest) {
            this(
                    keyword,
                    relaxed,
                    backendCategoryIds,
                    brandIds,
                    minPrice,
                    maxPrice,
                    attrFilters,
                    inStockOnly,
                    fulfillmentType,
                    deliveryBy,
                    productIds,
                    sort,
                    from,
                    size,
                    categoryFacet,
                    withSuggest,
                    List.of(),
                    List.of());
        }
    }

    public record Result(long total, List<ItemCardView> items, List<Facet> facets, String didYouMean) {}

    public Result search(Criteria c) {
        if (c.backendCategoryIds() != null && c.backendCategoryIds().isEmpty()) {
            return new Result(0, List.of(), List.of(), null);
        }
        JsonNode res = store.search(buildRequest(c));
        if (res == null) {
            return new Result(0, List.of(), List.of(), null);
        }
        Result r = parse(res, c);
        if (c.productIds() == null || r.items().isEmpty()) {
            return r;
        }
        // 按 id 取卡片不折叠，规格数另查一次（首页楼层的多规格款要显示“选择规格”，变更 iteration-5 #810）
        List<Long> families =
                r.items().stream().map(ItemCardView::familyId).distinct().toList();
        return new Result(
                r.total(),
                withVariantCounts(r.items(), store.search(variantCountRequest(families))),
                r.facets(),
                r.didYouMean());
    }

    /** 各款在索引里的规格数：只聚合，不取文档。 */
    ObjectNode variantCountRequest(List<Long> familyIds) {
        return requests.variantCountRequest(familyIds);
    }

    /** 把聚合出的规格数写回卡片；聚合缺失（别名不存在、款不在结果里）时保留原值。 */
    static List<ItemCardView> withVariantCounts(List<ItemCardView> items, JsonNode res) {
        return ItemSearchResults.withVariantCounts(items, res);
    }

    ObjectNode buildRequest(Criteria c) {
        return requests.buildRequest(c);
    }

    Result parse(JsonNode res, Criteria c) {
        return ItemSearchResults.parse(res, c);
    }

    static String didYouMean(JsonNode entries) {
        return ItemSearchResults.didYouMean(entries);
    }
}
