package com.yuanyuan.search.infrastructure;

import com.yuanyuan.search.api.SortType;
import com.yuanyuan.search.domain.PromotionScopeFilter;
import com.yuanyuan.search.domain.TermRuleSet;
import com.yuanyuan.search.infrastructure.ItemSearcher.Criteria;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** 搜索请求构造：查询、筛选、排序、提权、同款折叠、分面聚合与规格数聚合（从 {@link ItemSearcher} 拆出，iteration-5 #894）。 */
final class ItemSearchRequests {

    private final JsonMapper json;

    ItemSearchRequests(JsonMapper json) {
        this.json = json;
    }

    private static final int FACET_BRANDS = 30;

    private static final int FACET_ATTRS = 20;

    private static final int FACET_VALUES = 30;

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
        if (prefixable(keyword)) {
            // 输入未完成的词（如 cer → Ceramic）：标题按原词分词，最后一个词按前缀、其余词全部命中
            should.addObject()
                    .putObject("match_bool_prefix")
                    .putObject("title.plain")
                    .put("query", keyword)
                    .put("operator", "and");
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

    /** 前缀匹配只对最后一个词至少 3 个字母或数字时启用，避免一两个字母召回整个类目。 */
    static boolean prefixable(String keyword) {
        String[] words = keyword.strip().split("\\s+");
        String last = words[words.length - 1];
        return last.codePoints().filter(Character::isLetterOrDigit).count() >= 3;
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
        if (p.sellerId() != 0) {
            must.addObject().putObject("term").put("seller_ids", String.valueOf(p.sellerId()));
        }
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
        ObjectNode brandAggs = brands.putObject("aggs");
        brandAggs
                .putObject("label")
                .putObject("terms")
                .put("field", "brand_name.keyword")
                .put("size", 1);
        familyCount(brandAggs);
        if (categoryFacet != null && !categoryFacet.isEmpty()) {
            ObjectNode cat = aggs.putObject("categories");
            ObjectNode t = cat.putObject("terms");
            t.put("field", "frontend_category_ids").put("size", categoryFacet.size());
            ArrayNode include = t.putArray("include");
            categoryFacet.keySet().forEach(id -> include.add(String.valueOf(id)));
            familyCount(cat.putObject("aggs"));
        }
        if (tagFacet != null && !tagFacet.isEmpty()) {
            ObjectNode tag = aggs.putObject("ext_tags");
            ObjectNode t = tag.putObject("terms");
            t.put("field", "ext_tags").put("size", tagFacet.size());
            ArrayNode include = t.putArray("include");
            tagFacet.keySet().forEach(include::add);
            familyCount(tag.putObject("aggs"));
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
        ObjectNode valueAggs = values.putObject("aggs");
        valueAggs
                .putObject("label")
                .putObject("terms")
                .put("field", "attrs.value")
                .put("size", 1);
        ObjectNode rev = valueAggs.putObject("doc");
        rev.putObject("reverse_nested");
        familyCount(rev.putObject("aggs"));
    }

    /**
     * 分面计数按款（与结果数同一口径：结果按 family 折叠），不按产品文档数；
     * 多规格商品每个规格一个文档，按文档数计会多于列表里的商品数。
     */
    private static void familyCount(ObjectNode aggs) {
        aggs.putObject("families")
                .putObject("cardinality")
                .put("field", "family_id")
                .put("precision_threshold", 40000);
    }

    private static void terms(ArrayNode filter, String field, Collection<Long> ids) {
        ArrayNode arr = filter.addObject().putObject("terms").putArray(field);
        ids.forEach(id -> arr.add(String.valueOf(id)));
    }
}
