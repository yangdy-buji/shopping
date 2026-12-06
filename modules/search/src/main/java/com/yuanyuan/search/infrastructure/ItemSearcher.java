package com.yuanyuan.search.infrastructure;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.search.api.SearchApi.Facet;
import com.yuanyuan.search.api.SearchApi.FacetBucket;
import com.yuanyuan.search.api.SearchApi.ItemCardView;
import com.yuanyuan.search.api.SortType;
import com.yuanyuan.search.domain.PromotionScopeFilter;
import com.yuanyuan.search.domain.TermRuleSet;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * 查询构造与结果解析（搜索与导购“查询能力”“同款折叠与代表变体”）：
 * <ul>
 *   <li>筛选作用在产品文档上，再按 family_id 折叠；外层排序决定款的先后，代表变体经 inner_hits 取：有货 → 有效价最低 → product_id
 *   <li>total 为 family_id 的 cardinality（1 万量级精确）；分面按产品文档计数
 *   <li>关键词：title（最高权重）、brand_name、bullet_points（低权重）跨字段匹配，gtin / 型号精确命中；综合排序叠加 log1p(销量)
 * </ul>
 */
public class ItemSearcher {

    private static final int FACET_BRANDS = 30;
    private static final int FACET_ATTRS = 20;
    private static final int FACET_VALUES = 30;

    private final ItemIndexStore store;
    private final JsonMapper json;

    public ItemSearcher(ItemIndexStore store, JsonMapper json) {
        this.store = store;
        this.json = json;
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
        ObjectNode req = json.createObjectNode();
        req.put("size", 0);
        req.put("track_total_hits", false);
        terms(req.putObject("query").putObject("bool").putArray("filter"), "family_id", familyIds);
        req.putObject("aggs")
                .putObject("families")
                .putObject("terms")
                .put("field", "family_id")
                .put("size", familyIds.size());
        return req;
    }

    /** 把聚合出的规格数写回卡片；聚合缺失（别名不存在、款不在结果里）时保留原值。 */
    static List<ItemCardView> withVariantCounts(List<ItemCardView> items, JsonNode res) {
        if (res == null) {
            return items;
        }
        Map<Long, Integer> counts = new HashMap<>();
        for (JsonNode b : res.path("aggregations").path("families").path("buckets")) {
            counts.put(
                    Long.parseLong(b.path("key").asString()),
                    b.path("doc_count").asInt(1));
        }
        return items.stream()
                .map(i -> {
                    Integer n = counts.get(i.familyId());
                    return n == null || n <= i.variantCount()
                            ? i
                            : new ItemCardView(
                                    i.productId(),
                                    i.familyId(),
                                    i.slug(),
                                    i.lowestOfferId(),
                                    i.title(),
                                    i.mainImage(),
                                    i.brandName(),
                                    i.minPrice(),
                                    i.minStrikePrice(),
                                    i.priceHidden(),
                                    i.offerCount(),
                                    n,
                                    i.inStock(),
                                    i.hasInstallService(),
                                    i.tags(),
                                    i.fulfillmentTypes());
                })
                .toList();
    }

    ObjectNode buildRequest(Criteria c) {
        boolean byIds = c.productIds() != null;
        ObjectNode req = json.createObjectNode();
        req.put("from", c.from());
        req.put("size", c.size());
        req.put("track_total_hits", byIds);

        ObjectNode bool = json.createObjectNode();
        ObjectNode b = bool.putObject("bool");
        ArrayNode filter = b.putArray("filter");
        String keyword = c.keyword() == null ? "" : c.keyword().trim();
        if (!keyword.isEmpty()) {
            keywordQuery(b, keyword, c.relaxed());
        }
        filters(filter, c);
        if (c.excludedFamilyIds() != null && !c.excludedFamilyIds().isEmpty()) {
            terms(b.putArray("must_not"), "family_id", c.excludedFamilyIds());
        }

        sorts(req, bool, c.sort(), byIds);
        applyBoosts(req, c);

        if (byIds) {
            return req;
        }
        collapseByFamily(req);
        aggregations(req, c.categoryFacet(), c.tagFacet());

        if (c.withSuggest() && !keyword.isEmpty()) {
            ObjectNode s = req.putObject("suggest").putObject("dym");
            s.put("text", keyword);
            s.putObject("term")
                    .put("field", "title.plain")
                    .put("suggest_mode", "missing")
                    .put("size", 1);
        }
        return req;
    }

    /** 关键词：标题 / 品牌 / 卖点跨字段匹配（严格时全部词命中，放宽时至少一半），GTIN 与型号精确命中加权。 */
    private void keywordQuery(ObjectNode b, String keyword, boolean relaxed) {
        ObjectNode inner = b.putArray("must").addObject().putObject("bool");
        ArrayNode should = inner.putArray("should");
        ObjectNode mm = should.addObject().putObject("multi_match");
        mm.put("query", keyword);
        mm.put("type", "cross_fields");
        mm.putArray("fields").add("title^3").add("brand_name^2").add("bullet_points^0.5");
        if (relaxed) {
            mm.put("minimum_should_match", "50%");
        } else {
            mm.put("operator", "and");
        }
        should.addObject()
                .putObject("term")
                .putObject("gtin")
                .put("value", keyword)
                .put("boost", 10);
        should.addObject()
                .putObject("term")
                .putObject("model_number")
                .put("value", keyword.toLowerCase(java.util.Locale.ROOT))
                .put("boost", 10);
        inner.put("minimum_should_match", 1);
    }

    /** 筛选条件（作用在产品文档上，再按款折叠）。 */
    private static void filters(ArrayNode filter, Criteria c) {
        boolean byIds = c.productIds() != null;
        if (byIds) {
            terms(filter, "product_id", c.productIds());
        }
        if (c.backendCategoryIds() != null) {
            terms(filter, "category_ids", c.backendCategoryIds());
        }
        if (c.brandIds() != null && !c.brandIds().isEmpty()) {
            terms(filter, "brand_id", c.brandIds());
        }
        if (c.minPrice() != null || c.maxPrice() != null) {
            ObjectNode range = filter.addObject().putObject("range").putObject("min_price");
            if (c.minPrice() != null) {
                range.put("gte", c.minPrice());
            }
            if (c.maxPrice() != null) {
                range.put("lte", c.maxPrice());
            }
        }
        if (c.attrFilters() != null) {
            for (var e : c.attrFilters().entrySet()) {
                if (e.getValue() == null || e.getValue().isEmpty()) {
                    continue;
                }
                ObjectNode nested = filter.addObject().putObject("nested");
                nested.put("path", "attrs");
                ArrayNode nf = nested.putObject("query").putObject("bool").putArray("filter");
                nf.addObject().putObject("term").put("attrs.attr_id", String.valueOf(e.getKey()));
                terms(nf, "attrs.value_id", e.getValue());
            }
        }
        if (c.inStockOnly()) {
            filter.addObject().putObject("term").put("in_stock", true);
        }
        if (c.fulfillmentType() != null && !c.fulfillmentType().isBlank()) {
            filter.addObject().putObject("term").put("fulfillment_types", c.fulfillmentType());
        }
        if (c.deliveryBy() != null && !c.deliveryBy().isBlank()) {
            filter.addObject().putObject("term").put("delivery_modes", c.deliveryBy());
        }
        if (c.tags() != null) {
            c.tags().forEach(code -> filter.addObject().putObject("term").put("ext_tags", code));
        }
        if (c.promotion() != null) {
            promotionFilter(filter, c.promotion());
        }
    }

    /**
     * 活动商品筛选（变更 iteration-5 #760）：一个 bool 子句——卖家、履约类型为 filter，排除为 must_not，包含条件为 should（至少命中一个）；
     * 有包含条件但都为空（如圈的 offer 已下架）时 match_none。判定与 {@link PromotionScopeFilter#matches} 一致。
     */
    private static void promotionFilter(ArrayNode filter, PromotionScopeFilter p) {
        ObjectNode b = filter.addObject().putObject("bool");
        ArrayNode must = b.putArray("filter");
        must.addObject().putObject("term").put("seller_ids", String.valueOf(p.sellerId()));
        if (!p.fulfillmentTypes().isEmpty()) {
            ArrayNode arr = must.addObject().putObject("terms").putArray("fulfillment_types");
            p.fulfillmentTypes().stream().sorted().forEach(arr::add);
        }
        if (!p.excludeProductIds().isEmpty() || !p.excludeTagCodes().isEmpty()) {
            ArrayNode not = b.putArray("must_not");
            if (!p.excludeProductIds().isEmpty()) {
                terms(not, "product_id", p.excludeProductIds().stream().sorted().toList());
            }
            if (!p.excludeTagCodes().isEmpty()) {
                ArrayNode arr = not.addObject().putObject("terms").putArray("ext_tags");
                p.excludeTagCodes().stream().sorted().forEach(arr::add);
            }
        }
        if (!p.restricted()) {
            return;
        }
        ArrayNode should = b.putArray("should");
        if (!p.categoryIds().isEmpty()) {
            terms(should, "category_ids", p.categoryIds().stream().sorted().toList());
        }
        if (!p.brandIds().isEmpty()) {
            terms(should, "brand_id", p.brandIds().stream().sorted().toList());
        }
        if (!p.productIds().isEmpty()) {
            terms(should, "product_id", p.productIds().stream().sorted().toList());
        }
        if (!p.tagCodes().isEmpty()) {
            ArrayNode arr = should.addObject().putObject("terms").putArray("ext_tags");
            p.tagCodes().stream().sorted().forEach(arr::add);
        }
        if (should.isEmpty()) {
            b.remove("should");
            must.addObject().putObject("match_none");
        } else {
            b.put("minimum_should_match", 1);
        }
    }

    /** 排序：综合排序叠加 log1p(销量)；其余按字段排序后以相关度、product_id 兜底保证稳定分页。 */
    private void sorts(ObjectNode req, ObjectNode bool, SortType requested, boolean byIds) {
        SortType sort = requested == null ? SortType.RELEVANCE : requested;
        ArrayNode sorts = req.putArray("sort");
        if (sort == SortType.RELEVANCE && !byIds) {
            ObjectNode fs = json.createObjectNode();
            ObjectNode f = fs.putObject("function_score");
            f.set("query", bool);
            f.putArray("functions")
                    .addObject()
                    .putObject("field_value_factor")
                    .put("field", "sales")
                    .put("modifier", "log1p")
                    .put("factor", 1)
                    .put("missing", 0);
            f.put("boost_mode", "sum");
            req.set("query", fs);
            sorts.addObject().put("_score", "desc");
        } else {
            req.set("query", bool);
            switch (sort) {
                case SALES -> sorts.addObject().put("sales", "desc");
                case PRICE_ASC -> sorts.addObject().put("min_price", "asc");
                case PRICE_DESC -> sorts.addObject().put("min_price", "desc");
                case NEWEST ->
                    sorts.addObject()
                            .putObject("first_on_shelf_time")
                            .put("order", "desc")
                            .put("missing", "_last");
                case RATING -> sorts.addObject().put("rating_sort", "desc");
                case RELEVANCE -> {}
            }
            sorts.addObject().put("_score", "desc");
        }
        sorts.addObject().put("product_id", "asc");
    }

    /**
     * 搜索词干预的提权、降权：在综合排序的分数外再包一层 function_score，命中筛选的文档分数乘以系数，未命中不变。
     * 没有干预时查询结构不变（快照测试保证）。
     */
    private void applyBoosts(ObjectNode req, Criteria c) {
        boolean relevance = c.sort() == null || c.sort() == SortType.RELEVANCE;
        if (!relevance || c.boosts() == null || c.boosts().isEmpty()) {
            return;
        }
        ObjectNode outer = json.createObjectNode();
        ObjectNode fs = outer.putObject("function_score");
        fs.set("query", req.get("query"));
        ArrayNode functions = fs.putArray("functions");
        for (TermRuleSet.Boost boost : c.boosts()) {
            ObjectNode fn = functions.addObject();
            fn.putObject("filter").putObject("term").put(boost.field(), boost.value());
            fn.put("weight", boost.factor().doubleValue());
        }
        fs.put("score_mode", "multiply");
        fs.put("boost_mode", "multiply");
        req.set("query", outer);
    }

    /** 同款折叠：代表变体取有货 → 有效价最低 → product_id。 */
    private static void collapseByFamily(ObjectNode req) {
        ObjectNode collapse = req.putObject("collapse");
        collapse.put("field", "family_id");
        ObjectNode inner = collapse.putObject("inner_hits");
        inner.put("name", "rep");
        inner.put("size", 1);
        ArrayNode innerSort = inner.putArray("sort");
        innerSort.addObject().put("in_stock", "desc");
        innerSort.addObject().put("min_price", "asc");
        innerSort.addObject().put("product_id", "asc");
    }

    /** 款数（cardinality）、品牌、前台类目与属性分面。 */
    private static void aggregations(ObjectNode req, Map<Long, String> categoryFacet, Map<String, String> tagFacet) {
        ObjectNode aggs = req.putObject("aggs");
        aggs.putObject("families")
                .putObject("cardinality")
                .put("field", "family_id")
                .put("precision_threshold", 40000);
        ObjectNode brands = aggs.putObject("brands");
        brands.putObject("terms").put("field", "brand_id").put("size", FACET_BRANDS);
        brands.putObject("aggs")
                .putObject("label")
                .putObject("terms")
                .put("field", "brand_name.keyword")
                .put("size", 1);
        if (categoryFacet != null && !categoryFacet.isEmpty()) {
            ObjectNode t = aggs.putObject("categories").putObject("terms");
            t.put("field", "frontend_category_ids").put("size", categoryFacet.size());
            ArrayNode include = t.putArray("include");
            categoryFacet.keySet().forEach(id -> include.add(String.valueOf(id)));
        }
        if (tagFacet != null && !tagFacet.isEmpty()) {
            ObjectNode t = aggs.putObject("ext_tags").putObject("terms");
            t.put("field", "ext_tags").put("size", tagFacet.size());
            ArrayNode include = t.putArray("include");
            tagFacet.keySet().forEach(include::add);
        }
        ObjectNode attrs = aggs.putObject("attrs");
        attrs.putObject("nested").put("path", "attrs");
        ObjectNode byAttr = attrs.putObject("aggs").putObject("by_attr");
        byAttr.putObject("terms").put("field", "attrs.attr_id").put("size", FACET_ATTRS);
        ObjectNode byAttrAggs = byAttr.putObject("aggs");
        byAttrAggs
                .putObject("name")
                .putObject("terms")
                .put("field", "attrs.attr_name")
                .put("size", 1);
        ObjectNode values = byAttrAggs.putObject("values");
        values.putObject("terms").put("field", "attrs.value_id").put("size", FACET_VALUES);
        values.putObject("aggs")
                .putObject("label")
                .putObject("terms")
                .put("field", "attrs.value")
                .put("size", 1);
    }

    private static void terms(ArrayNode filter, String field, Collection<Long> ids) {
        ArrayNode arr = filter.addObject().putObject("terms").putArray(field);
        ids.forEach(id -> arr.add(String.valueOf(id)));
    }

    Result parse(JsonNode res, Criteria c) {
        boolean byIds = c.productIds() != null;
        List<ItemCardView> items = new ArrayList<>();
        for (JsonNode hit : res.path("hits").path("hits")) {
            JsonNode rep = hit.path("inner_hits").path("rep").path("hits");
            JsonNode repHit = rep.path("hits").path(0);
            JsonNode src = repHit.isMissingNode() ? hit.path("_source") : repHit.path("_source");
            int variants = repHit.isMissingNode()
                    ? 1
                    : (int) rep.path("total").path("value").asLong(1);
            items.add(card(src, variants));
        }
        long total = byIds
                ? res.path("hits").path("total").path("value").asLong(items.size())
                : res.path("aggregations").path("families").path("value").asLong(0);
        List<Facet> facets = new ArrayList<>();
        JsonNode aggs = res.path("aggregations");
        if (!byIds) {
            List<FacetBucket> brandBuckets = new ArrayList<>();
            for (JsonNode bk : aggs.path("brands").path("buckets")) {
                brandBuckets.add(new FacetBucket(
                        bk.path("key").asString(),
                        firstKey(bk.path("label"), bk.path("key").asString()),
                        bk.path("doc_count").asLong()));
            }
            if (!brandBuckets.isEmpty()) {
                facets.add(new Facet("Brand", "brand", brandBuckets));
            }
            if (c.categoryFacet() != null) {
                List<FacetBucket> catBuckets = new ArrayList<>();
                for (JsonNode bk : aggs.path("categories").path("buckets")) {
                    String id = bk.path("key").asString();
                    String label = c.categoryFacet().get(Long.parseLong(id));
                    catBuckets.add(new FacetBucket(
                            id, label == null ? id : label, bk.path("doc_count").asLong()));
                }
                if (!catBuckets.isEmpty()) {
                    facets.add(new Facet("Category", "category", catBuckets));
                }
            }
            if (c.tagFacet() != null) {
                List<FacetBucket> tagBuckets = new ArrayList<>();
                for (JsonNode bk : aggs.path("ext_tags").path("buckets")) {
                    String code = bk.path("key").asString();
                    String label = c.tagFacet().get(code);
                    tagBuckets.add(new FacetBucket(
                            code,
                            label == null ? code : label,
                            bk.path("doc_count").asLong()));
                }
                if (!tagBuckets.isEmpty()) {
                    facets.add(new Facet("Highlights", "tag", tagBuckets));
                }
            }
            for (JsonNode attr : aggs.path("attrs").path("by_attr").path("buckets")) {
                String attrId = attr.path("key").asString();
                List<FacetBucket> vb = new ArrayList<>();
                for (JsonNode v : attr.path("values").path("buckets")) {
                    vb.add(new FacetBucket(
                            v.path("key").asString(),
                            firstKey(v.path("label"), v.path("key").asString()),
                            v.path("doc_count").asLong()));
                }
                if (!vb.isEmpty()) {
                    facets.add(new Facet(firstKey(attr.path("name"), attrId), "attr:" + attrId, vb));
                }
            }
        }
        return new Result(total, items, facets, didYouMean(res.path("suggest").path("dym")));
    }

    private static String firstKey(JsonNode termsAgg, String fallback) {
        JsonNode b = termsAgg.path("buckets").path(0);
        return b.isMissingNode() ? fallback : b.path("key").asString(fallback);
    }

    /** 把有建议的词替换为首个建议；没有任何替换时返回 null。 */
    static String didYouMean(JsonNode entries) {
        if (!entries.isArray() || entries.isEmpty()) {
            return null;
        }
        List<String> words = new ArrayList<>();
        boolean changed = false;
        for (JsonNode e : entries) {
            JsonNode opt = e.path("options").path(0);
            if (opt.isMissingNode()) {
                words.add(e.path("text").asString());
            } else {
                words.add(opt.path("text").asString());
                changed = true;
            }
        }
        return changed ? String.join(" ", words) : null;
    }

    private static ItemCardView card(JsonNode s, int variants) {
        boolean priceHidden = s.path("price_hidden").asBoolean(false);
        List<String> tags = new ArrayList<>();
        s.path("tags").forEach(t -> tags.add(t.asString()));
        List<String> fulfillmentTypes = new ArrayList<>();
        s.path("fulfillment_types").forEach(t -> fulfillmentTypes.add(t.asString()));
        return new ItemCardView(
                Long.parseLong(s.path("product_id").asString()),
                Long.parseLong(s.path("family_id").asString()),
                text(s.path("slug")),
                parseLong(s.path("lowest_offer_id")),
                text(s.path("title")),
                text(s.path("main_image")),
                text(s.path("brand_name")),
                priceHidden ? null : money(s.path("min_price")),
                priceHidden ? null : money(s.path("min_strike_price")),
                priceHidden,
                s.path("offer_count").asInt(1),
                Math.max(variants, 1),
                s.path("in_stock").asBoolean(false),
                s.path("has_install_service").asBoolean(false),
                tags,
                fulfillmentTypes);
    }

    private static String text(JsonNode n) {
        return n.isNull() || n.isMissingNode() ? null : n.asString();
    }

    private static long parseLong(JsonNode n) {
        String t = text(n);
        return t == null || t.isBlank() ? 0 : Long.parseLong(t);
    }

    private static Money money(JsonNode n) {
        if (n.isNull() || n.isMissingNode()) {
            return null;
        }
        return Money.of(n.decimalValue(), SiteContext.currency());
    }
}
