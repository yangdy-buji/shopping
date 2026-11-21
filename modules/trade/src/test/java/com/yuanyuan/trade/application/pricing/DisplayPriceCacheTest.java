package com.yuanyuan.trade.application.pricing;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.cache.InProcessCacheInvalidation;
import com.yuanyuan.events.product.PriceChanged;
import com.yuanyuan.events.promotion.PromotionChanged;
import com.yuanyuan.trade.api.PriceCalcApi.DisplayPriceView;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** 详情页预估到手价匿名缓存（iteration-4 #332）：60 秒、价格变化按 offer 失效、活动变化全清、跨实例广播。 */
class DisplayPriceCacheTest {

    static DisplayPriceView view(long offerId) {
        Money p = Money.usd("10.00");
        return new DisplayPriceView(offerId, p, p, p, List.of(), null, 1, false);
    }

    static PriceChanged priceChanged(long offerId) {
        return new PriceChanged(
                "e1",
                "b",
                Instant.EPOCH,
                offerId,
                1,
                1,
                "LIST",
                Money.usd("1"),
                Money.usd("2"),
                2,
                Instant.EPOCH,
                null);
    }

    @Test
    void entriesExpireAfterSixtySeconds() {
        MutableClock clock = new MutableClock();
        DisplayPriceCache cache = new DisplayPriceCache(clock, new InProcessCacheInvalidation());
        cache.put(1L, view(1L));
        cache.put(2L, null);
        assertThat(cache.get(1L)).contains(view(1L));
        assertThat(cache.get(2L)).isEqualTo(Optional.empty());
        assertThat(cache.get(3L)).isNull();
        clock.now = clock.now.plus(Duration.ofSeconds(60));
        assertThat(cache.get(1L)).isNull();
    }

    @Test
    void priceChangeEvictsTheOfferOnEveryInstanceAndPromotionChangeClearsAll() {
        InProcessCacheInvalidation bus = new InProcessCacheInvalidation();
        DisplayPriceCache a = new DisplayPriceCache(Clock.systemUTC(), bus);
        DisplayPriceCache b = new DisplayPriceCache(Clock.systemUTC(), bus);
        b.put(1L, view(1L));
        b.put(2L, view(2L));

        a.on(priceChanged(1L));
        assertThat(b.get(1L)).isNull();
        assertThat(b.get(2L)).isNotNull();

        a.on(new PromotionChanged(
                "e2",
                "b",
                Instant.EPOCH,
                9,
                "ORDER_THRESHOLD",
                "ACTIVE",
                List.of(),
                List.of(),
                true,
                List.of(),
                List.of(),
                null));
        assertThat(b.size()).isZero();

        b.put(2L, view(2L));
        b.onMessage("not-a-number");
        assertThat(b.size()).isEqualTo(1);
    }

    static final class MutableClock extends Clock {
        Instant now = Instant.parse("2026-11-03T00:00:00Z");

        @Override
        public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
