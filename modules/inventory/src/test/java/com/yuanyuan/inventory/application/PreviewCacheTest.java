package com.yuanyuan.inventory.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.common.Quantity;
import com.yuanyuan.inventory.api.StockApi.PreviewLine;
import com.yuanyuan.inventory.api.StockApi.PreviewSourcingQuery;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 预演缓存键保留行顺序：结果按位置对应请求行，顺序不同的请求不能共用一条缓存（iteration-4 #280）。 */
class PreviewCacheTest {

    @Test
    void keyKeepsLineOrder() {
        PreviewLine a = new PreviewLine(1L, Quantity.ONE, null);
        PreviewLine b = new PreviewLine(2L, Quantity.of(2), null);
        PreviewLine gift = new PreviewLine(3L, Quantity.ONE, 1L);
        String ab = PreviewCache.key(new PreviewSourcingQuery(1L, "94105", List.of(a, b, gift)));
        String ba = PreviewCache.key(new PreviewSourcingQuery(1L, "94199", List.of(b, a, gift)));
        assertThat(ab).isNotEqualTo(ba);
        // 同顺序、同邮编前 3 位仍然命中
        assertThat(PreviewCache.key(new PreviewSourcingQuery(1L, "94199", List.of(a, b, gift))))
                .isEqualTo(ab);
    }
}
