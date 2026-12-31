package com.yuanyuan.inventory.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.cache.InProcessCacheInvalidation;
import com.yuanyuan.inventory.api.StockApi.PreviewAllocation;
import com.yuanyuan.inventory.api.StockApi.PreviewLine;
import com.yuanyuan.inventory.api.StockApi.PreviewSourcingQuery;
import com.yuanyuan.inventory.api.StockApi.PreviewSourcingResult;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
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

    /** 中国站按省份选仓（cn-#35）：同省不同区县共用、不同省份分开；美国站没有区划代码，键与原来相同。 */
    @Test
    void keySeparatesProvinces() {
        List<PreviewLine> lines = List.of(new PreviewLine(1L, Quantity.ONE, null));
        String hz = PreviewCache.key(new PreviewSourcingQuery(1L, "310000", lines, "330106"));
        assertThat(PreviewCache.key(new PreviewSourcingQuery(1L, "310000", lines, "330102")))
                .isEqualTo(hz);
        assertThat(PreviewCache.key(new PreviewSourcingQuery(1L, "310000", lines, "650102")))
                .isNotEqualTo(hz);
        assertThat(PreviewCache.key(new PreviewSourcingQuery(1L, "94105", lines, null)))
                .isEqualTo(PreviewCache.key(new PreviewSourcingQuery(1L, "94105", lines)))
                .doesNotContain("|p");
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

    /** 跨实例失效（#333）：一个实例广播后，同一总线上的另一实例清掉同卖家含该 offer 的条目；格式不对的消息忽略。 */
    @Test
    void broadcastEvictsOtherInstances() {
        InProcessCacheInvalidation bus = new InProcessCacheInvalidation();
        PreviewCache a = new PreviewCache(Clock.systemUTC(), bus);
        PreviewCache b = new PreviewCache(Clock.systemUTC(), bus);
        PreviewSourcingQuery q =
                new PreviewSourcingQuery(1L, "94105", List.of(new PreviewLine(7L, Quantity.ONE, null)));
        PreviewSourcingResult r =
                new PreviewSourcingResult(List.of(new PreviewAllocation(1L, 1L, true)), List.of(), true, false, false);
        b.put(q, PreviewCache.key(q), r);

        a.broadcastEvict(2L, Set.of(7L));
        assertThat(b.get(PreviewCache.key(q))).isSameAs(r);
        a.broadcastEvict(1L, Set.of(7L, 8L));
        assertThat(b.get(PreviewCache.key(q))).isNull();

        b.put(q, PreviewCache.key(q), r);
        b.onEvictMessage("garbage");
        b.onEvictMessage("x:7");
        assertThat(b.size()).isEqualTo(1);
        assertThat(PreviewCache.encode(1L, List.of(7L, 8L))).isEqualTo("1:7,8");
    }

    /** 缺货结果只缓存 10 秒，补库存后很快恢复可配送；能配送的结果仍缓存 5 分钟（iteration-5 #1078）。 */
    @Test
    void undeliverableResultExpiresQuickly() {
        Instant start = Instant.parse("2026-12-31T04:01:53Z");
        AtomicReference<Instant> now = new AtomicReference<>(start);
        Clock clock = mock(Clock.class);
        when(clock.instant()).thenAnswer(i -> now.get());
        PreviewCache cache = new PreviewCache(clock);
        PreviewSourcingQuery soldOut =
                new PreviewSourcingQuery(1L, "310000", List.of(new PreviewLine(1L, Quantity.ONE, null)));
        PreviewSourcingQuery inStock =
                new PreviewSourcingQuery(1L, "310000", List.of(new PreviewLine(2L, Quantity.ONE, null)));
        cache.put(
                soldOut,
                PreviewCache.key(soldOut),
                new PreviewSourcingResult(
                        List.of(new PreviewAllocation(1L, null, false)), List.of(), false, false, false));
        cache.put(
                inStock,
                PreviewCache.key(inStock),
                new PreviewSourcingResult(List.of(new PreviewAllocation(2L, 1L, true)), List.of(), true, false, false));

        now.set(start.plusSeconds(9));
        assertThat(cache.get(PreviewCache.key(soldOut))).isNotNull();
        now.set(start.plusSeconds(10));
        assertThat(cache.get(PreviewCache.key(soldOut))).isNull();
        assertThat(cache.get(PreviewCache.key(inStock))).isNotNull();
        now.set(start.plusSeconds(300));
        assertThat(cache.get(PreviewCache.key(inStock))).isNull();
    }
}
