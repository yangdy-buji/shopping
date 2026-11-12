package com.yuanyuan.search.api;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.search.api.SearchApi.SearchQuery;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 价格区间 min > max 自动交换（变更 iteration-5 #737，UAT E13）。 */
class SearchQueryTest {

    static SearchQuery query(String min, String max) {
        return new SearchQuery(
                "shoes",
                null,
                List.of(),
                min == null ? null : new BigDecimal(min),
                max == null ? null : new BigDecimal(max),
                Map.of(),
                false,
                null,
                null,
                null,
                1,
                24);
    }

    @Test
    void swapsWhenMinGreaterThanMax() {
        SearchQuery q = query("50", "10");
        assertThat(q.minPrice()).isEqualByComparingTo("10");
        assertThat(q.maxPrice()).isEqualByComparingTo("50");
        // withTags 经规范构造器，仍保持交换后的顺序
        assertThat(q.withTags(List.of("NEW")).minPrice()).isEqualByComparingTo("10");
    }

    @Test
    void keepsOrderedOrOpenRanges() {
        assertThat(query("10", "50").minPrice()).isEqualByComparingTo("10");
        assertThat(query("10", "10").maxPrice()).isEqualByComparingTo("10");
        assertThat(query("50", null).minPrice()).isEqualByComparingTo("50");
        assertThat(query(null, "5").maxPrice()).isEqualByComparingTo("5");
    }
}
