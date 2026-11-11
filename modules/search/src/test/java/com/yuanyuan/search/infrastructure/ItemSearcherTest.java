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
