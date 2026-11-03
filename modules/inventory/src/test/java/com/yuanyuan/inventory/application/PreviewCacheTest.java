package com.yuanyuan.inventory.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.common.Quantity;
import com.yuanyuan.inventory.api.StockApi.PreviewAllocation;
import com.yuanyuan.inventory.api.StockApi.PreviewLine;
import com.yuanyuan.inventory.api.StockApi.PreviewSourcingQuery;
import com.yuanyuan.inventory.api.StockApi.PreviewSourcingResult;
import java.time.Clock;
import java.util.List;
import java.util.Set;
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

    /** 换仓回滚后按 (卖家, offer) 失效（#295）：含该 offer 的条目（含作为赠品主商品出现）被清掉，其他卖家与其他 offer 不受影响。 */
    @Test
    void evictRemovesEntriesOfTheSellerContainingTheOffers() {
        PreviewCache cache = new PreviewCache(Clock.systemUTC());
        PreviewSourcingQuery withA =
                new PreviewSourcingQuery(1L, "94105", List.of(new PreviewLine(1L, Quantity.ONE, null)));
        PreviewSourcingQuery giftOfA =
                new PreviewSourcingQuery(1L, "10001", List.of(new PreviewLine(3L, Quantity.ONE, 1L)));
        PreviewSourcingQuery onlyB =
                new PreviewSourcingQuery(1L, "94105", List.of(new PreviewLine(2L, Quantity.ONE, null)));
        PreviewSourcingQuery otherSeller =
                new PreviewSourcingQuery(2L, "94105", List.of(new PreviewLine(1L, Quantity.ONE, null)));
        PreviewSourcingResult r =
                new PreviewSourcingResult(List.of(new PreviewAllocation(1L, 1L, true)), List.of(), true, false, false);
        for (PreviewSourcingQuery q : List.of(withA, giftOfA, onlyB, otherSeller)) {
            cache.put(q, PreviewCache.key(q), r);
        }

        assertThat(cache.evict(1L, Set.of(1L))).isEqualTo(2);
        assertThat(cache.get(PreviewCache.key(withA))).isNull();
        assertThat(cache.get(PreviewCache.key(giftOfA))).isNull();
        assertThat(cache.get(PreviewCache.key(onlyB))).isSameAs(r);
        assertThat(cache.get(PreviewCache.key(otherSeller))).isSameAs(r);
        assertThat(cache.evict(1L, Set.of())).isZero();
    }
}
