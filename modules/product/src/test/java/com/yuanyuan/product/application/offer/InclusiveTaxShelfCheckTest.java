package com.yuanyuan.product.application.offer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.product.infrastructure.catalog.CategoryMapper;
import com.yuanyuan.product.infrastructure.catalog.CategoryRow;
import com.yuanyuan.product.infrastructure.catalog.ProductRow;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** 价内含税站点的上架税率判定（cn-#37）：产品税码覆盖类目税码，与下单快照同口径；美国站不判定；税率表格式错误按空表。 */
class InclusiveTaxShelfCheckTest {

    final Map<String, String> config = new HashMap<>();
    final SysConfig sys = key -> Optional.ofNullable(config.get(key));
    final CategoryMapper categories = mock(CategoryMapper.class);

    static ProductRow product(String taxCode, Long categoryId) {
        ProductRow p = new ProductRow();
        p.taxCode = taxCode;
        p.categoryId = categoryId;
        return p;
    }

    @Test
    void productCodeOverridesCategoryAndCategoryIsLookedUpOncePerBatch() {
        config.put("tax.cn-inclusive.rates", "1090511010000000000=0.13");
        CategoryRow c = new CategoryRow();
        c.taxCode = "1090511010000000000";
        when(categories.selectById(7L)).thenReturn(c);
        InclusiveTaxShelfCheck.Batch b = new InclusiveTaxShelfCheck(true, sys, categories).batch();

        assertThat(b.configured(product(null, 7L))).isTrue();
        assertThat(b.configured(product("", 7L))).isTrue();
        assertThat(b.configured(product("3040201000000000000", 7L))).isFalse();
        assertThat(b.configured(product(null, null))).isFalse();
        assertThat(b.configured(null)).isNull();
        verify(categories, times(1)).selectById(7L);
    }

    @Test
    void exclusiveSiteDoesNotCheckAndBadTableMeansNothingIsConfigured() {
        assertThat(new InclusiveTaxShelfCheck(false, sys, categories).batch()).isNull();
        config.put("tax.cn-inclusive.rates", "oops");
        assertThat(new InclusiveTaxShelfCheck(true, sys, categories).batch().configured(product("A", null)))
                .isFalse();
    }
}
