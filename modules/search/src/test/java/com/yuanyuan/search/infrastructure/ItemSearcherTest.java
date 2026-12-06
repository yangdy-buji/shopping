package com.yuanyuan.search.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.search.api.SortType;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class ItemSearcherTest {

    private static ItemSearcher.Criteria ruled(
            SortType sort, List<Long> excluded, List<com.yuanyuan.search.domain.TermRuleSet.Boost> boosts) {
        return new ItemSearcher.Criteria(
                "mug", false, null, null, null, null, null, false, null, null, null, sort, 0, 24, null, false, excluded,
                boosts);
    }

    /** 列表卡片带履约类型（买家端列表一键加购只对实物开放，变更 iteration-5 #690）。 */
    @Test
    void cardsCarryFulfillmentTypes() {
        JsonMapper json = JsonMapper.builder().build();
        var res = json.readTree("""
                {"hits":{"hits":[
                  {"_source":{"product_id":"7","family_id":"7","lowest_offer_id":"70","title":"Mug",
                              "in_stock":true,"fulfillment_types":["PHYSICAL"]}},
                  {"_source":{"product_id":"8","family_id":"8","lowest_offer_id":"80","title":"Spa voucher",
                              "in_stock":true,"fulfillment_types":["VOUCHER"]}},
                  {"_source":{"product_id":"9","family_id":"9","lowest_offer_id":"90","title":"Old doc"}}
                ]}}
                """);
        var items = new ItemSearcher(null, json)
                .parse(res, ruled(SortType.RELEVANCE, List.of(), List.of()))
                .items();
        assertThat(items)
                .extracting(c -> c.fulfillmentTypes())
                .containsExactly(List.of("PHYSICAL"), List.of("VOUCHER"), List.of());
    }

    /** 按 id 取的卡片（首页楼层）补同款规格数：多规格款列表上显示“选择规格”（变更 iteration-5 #810）。 */
    @Test
    void cardsByIdsGetVariantCountsFromFamilyAggregation() {
        JsonMapper json = JsonMapper.builder().build();
        ItemSearcher s = new ItemSearcher(null, json);
        assertThat(s.variantCountRequest(List.of(7L, 8L)).toString())
                .isEqualTo("{\"size\":0,\"track_total_hits\":false,"
                        + "\"query\":{\"bool\":{\"filter\":[{\"terms\":{\"family_id\":[\"7\",\"8\"]}}]}},"
                        + "\"aggs\":{\"families\":{\"terms\":{\"field\":\"family_id\",\"size\":2}}}}");
        var items = s.parse(json.readTree("""
                        {"hits":{"hits":[
                          {"_source":{"product_id":"71","family_id":"7","lowest_offer_id":"70","title":"Tee"}},
                          {"_source":{"product_id":"8","family_id":"8","lowest_offer_id":"80","title":"Mug"}},
                          {"_source":{"product_id":"9","family_id":"9","lowest_offer_id":"90","title":"Cap"}}
                        ]}}
                        """), ruled(SortType.RELEVANCE, List.of(), List.of()))
                .items();
        var counted = ItemSearcher.withVariantCounts(items, json.readTree("""
                {"aggregations":{"families":{"buckets":[{"key":"7","doc_count":4},{"key":"8","doc_count":1}]}}}
                """));
        assertThat(counted).extracting(c -> c.variantCount()).containsExactly(4, 1, 1);
        assertThat(counted.getFirst().title()).isEqualTo("Tee");
        assertThat(ItemSearcher.withVariantCounts(items, null)).isSameAs(items);
    }

    @Test
    void excludedFamiliesBecomeMustNot() {
        ItemSearcher s = new ItemSearcher(null, JsonMapper.builder().build());
        String body = s.buildRequest(ruled(SortType.PRICE_ASC, List.of(7L), List.of()))
                .toString();
        org.assertj.core.api.Assertions.assertThat(body).contains("\"must_not\":[{\"terms\":{\"family_id\":[\"7\"]}}]");
    }

    @Test
    void boostsWrapRelevanceOnly() {
        ItemSearcher s = new ItemSearcher(null, JsonMapper.builder().build());
        var boost = new com.yuanyuan.search.domain.TermRuleSet.Boost("brand_id", "5", new java.math.BigDecimal("2.5"));
        String relevance = s.buildRequest(ruled(SortType.RELEVANCE, List.of(), List.of(boost)))
                .toString();
        org.assertj.core.api.Assertions.assertThat(relevance)
                .contains("\"filter\":{\"term\":{\"brand_id\":\"5\"}},\"weight\":2.5")
                .contains("\"boost_mode\":\"multiply\"");
        String byPrice = s.buildRequest(ruled(SortType.PRICE_ASC, List.of(), List.of(boost)))
                .toString();
        org.assertj.core.api.Assertions.assertThat(byPrice).doesNotContain("weight");
    }

    final JsonMapper json = JsonMapper.builder().build();

    private static ItemSearcher.Criteria promoted(com.yuanyuan.search.domain.PromotionScopeFilter p) {
        return new ItemSearcher.Criteria(
                null,
                false,
                null,
                null,
                null,
                null,
                null,
                false,
                null,
                null,
                null,
                SortType.RELEVANCE,
                0,
                24,
                null,
                false,
                List.of(),
                List.of(),
                List.of(),
                null,
                p);
    }

    /** 活动商品筛选（变更 iteration-5 #760）：卖家与履约类型为 filter，排除为 must_not，包含条件取并集（至少命中一个）。 */
    @Test
    void promotionScopeBecomesOneBoolClause() {
        var p = new com.yuanyuan.search.domain.PromotionScopeFilter(
                42L,
                "Save $10 on $150+",
                1L,
                java.util.Set.of("PHYSICAL"),
                true,
                java.util.Set.of(10L),
                java.util.Set.of(20L),
                java.util.Set.of(30L),
                java.util.Set.of("plat.kitchen"),
                java.util.Set.of(31L),
                java.util.Set.of("plat.final_sale"));
        String body = new ItemSearcher(null, json).buildRequest(promoted(p)).toString();
        assertThat(body)
                .contains("{\"bool\":{\"filter\":[{\"term\":{\"seller_ids\":\"1\"}},"
                        + "{\"terms\":{\"fulfillment_types\":[\"PHYSICAL\"]}}],"
                        + "\"must_not\":[{\"terms\":{\"product_id\":[\"31\"]}},{\"terms\":{\"ext_tags\":[\"plat.final_sale\"]}}],"
                        + "\"should\":[{\"terms\":{\"category_ids\":[\"10\"]}},{\"terms\":{\"brand_id\":[\"20\"]}},"
                        + "{\"terms\":{\"product_id\":[\"30\"]}},{\"terms\":{\"ext_tags\":[\"plat.kitchen\"]}}],"
                        + "\"minimum_should_match\":1}}");
    }

    @Test
    void storeWidePromotionOnlyPinsTheSeller() {
        var store = new com.yuanyuan.search.domain.PromotionScopeFilter(
                7L, "Free shipping", 1L, null, false, null, null, null, null, null, null);
        assertThat(new ItemSearcher(null, json).buildRequest(promoted(store)).toString())
                .contains("{\"bool\":{\"filter\":[{\"term\":{\"seller_ids\":\"1\"}}]}}");
        var gone = new com.yuanyuan.search.domain.PromotionScopeFilter(
                8L, "Save", 1L, null, true, null, null, null, null, null, null);
        assertThat(new ItemSearcher(null, json).buildRequest(promoted(gone)).toString())
                .contains("{\"bool\":{\"filter\":[{\"term\":{\"seller_ids\":\"1\"}},{\"match_none\":{}}]}}");
    }

    @Test
    void didYouMeanReplacesMisspelledWords() {
        assertThat(
                        ItemSearcher.didYouMean(
                                json.readTree(
                                        "[{\"text\":\"red\",\"options\":[]},{\"text\":\"skilet\",\"options\":[{\"text\":\"skillet\"}]}]")))
                .isEqualTo("red skillet");
        assertThat(ItemSearcher.didYouMean(json.readTree("[{\"text\":\"red\",\"options\":[]}]")))
                .isNull();
        assertThat(ItemSearcher.didYouMean(json.readTree("[]"))).isNull();
        assertThat(ItemSearcher.didYouMean(json.missingNode())).isNull();
    }

    @Test
    void mappingIsBundled() {
        assertThat(ItemIndexStore.mappingJson()).contains("\"family_id\"").contains("scaled_float");
    }

    /**
     * 查询体快照：buildRequest 拆分为私有方法后，生成的 OpenSearch 请求须与拆分前逐字节一致（快照由拆分前的实现生成）。
     * 覆盖关键词严格 / 放宽、全部筛选、各排序、按 id 取、类目分面与拼写建议。
     */
    @Test
    void requestBodiesMatchSnapshot() throws IOException {
        ItemSearcher searcher = new ItemSearcher(null, json);
        List<String> bodies = new ArrayList<>();
        for (SortType sort : SortType.values()) {
            bodies.add(searcher.buildRequest(new ItemSearcher.Criteria(
                            "red skillet",
                            sort == SortType.SALES,
                            List.of(11L, 12L),
                            List.of(5L),
                            new BigDecimal("10.00"),
                            new BigDecimal("99.99"),
                            Map.of(7L, List.of(70L, 71L)),
                            true,
                            "PHYSICAL",
                            "PLATFORM",
                            null,
                            sort,
                            24,
                            24,
                            Map.of(3L, "Kitchen"),
                            true))
                    .toString());
        }
        bodies.add(searcher.buildRequest(new ItemSearcher.Criteria(
                        null,
                        false,
                        null,
                        null,
                        null,
                        null,
                        null,
                        false,
                        null,
                        null,
                        List.of(1L, 2L),
                        null,
                        0,
                        10,
                        null,
                        false))
                .toString());
        Path snapshot = Path.of("src/test/resources/item-searcher-requests.txt");
        String actual = String.join("\n", bodies) + "\n";
        if (Boolean.getBoolean("snapshot.write")) {
            Files.createDirectories(snapshot.getParent());
            Files.writeString(snapshot, actual);
        }
        assertThat(actual).isEqualTo(Files.readString(snapshot));
    }
}
