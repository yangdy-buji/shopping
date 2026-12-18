package com.yuanyuan.search.infrastructure;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.search.api.SearchApi.Facet;
import com.yuanyuan.search.api.SearchApi.FacetBucket;
import com.yuanyuan.search.api.SearchApi.ItemCardView;
import com.yuanyuan.search.infrastructure.ItemSearcher.Criteria;
import com.yuanyuan.search.infrastructure.ItemSearcher.Result;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.JsonNode;

/** 搜索结果解析：卡片、分面、拼写建议与规格数回写（从 {@link ItemSearcher} 拆出，iteration-5 #894）。 */
final class ItemSearchResults {

    private ItemSearchResults() {}

    static Result parse(JsonNode res, Criteria c) {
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
                        families(bk)));
            }
            if (!brandBuckets.isEmpty()) {
                facets.add(new Facet("Brand", "brand", brandBuckets));
            }
            if (c.categoryFacet() != null) {
                List<FacetBucket> catBuckets = new ArrayList<>();
                for (JsonNode bk : aggs.path("categories").path("buckets")) {
                    String id = bk.path("key").asString();
                    String label = c.categoryFacet().get(Long.parseLong(id));
                    catBuckets.add(new FacetBucket(id, label == null ? id : label, families(bk)));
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
                    tagBuckets.add(new FacetBucket(code, label == null ? code : label, families(bk)));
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
                            v.path("doc")
                                    .path("families")
                                    .path("value")
                                    .asLong(v.path("doc_count").asLong())));
                }
                if (!vb.isEmpty()) {
                    facets.add(new Facet(firstKey(attr.path("name"), attrId), "attr:" + attrId, vb));
                }
            }
        }
        return new Result(total, items, facets, didYouMean(res.path("suggest").path("dym")));
    }

    /** 分面桶的款数（子聚合 families）；旧响应没有时回落文档数。 */
    private static long families(JsonNode bucket) {
        return bucket.path("families")
                .path("value")
                .asLong(bucket.path("doc_count").asLong());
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
