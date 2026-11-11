package com.yuanyuan.promotion.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.Money;
import com.yuanyuan.promotion.api.Bearer;
import com.yuanyuan.promotion.api.FreeShippingRule;
import com.yuanyuan.promotion.api.PromotionType;
import com.yuanyuan.promotion.api.ScopeRule;
import com.yuanyuan.promotion.api.StorePromotionApi.StoreFreeShippingView;
import com.yuanyuan.promotion.api.ThresholdRules;
import com.yuanyuan.promotion.domain.PromotionRule;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

/** 全店满额包邮查询（变更 iteration-5 #625）：只认范围不限的包邮活动，取门槛最低者，缓存 60 秒。 */
class StoreFreeShippingServiceTest {

    static final Instant NOW = Instant.parse("2026-11-10T12:00:00Z");

    static ScopeRule all() {
        return new ScopeRule(null, null, null, null, null, null, null, null, null, false, true);
    }

    static PromotionRule freeShip(long id, String threshold, ScopeRule scope, Money budgetRemaining) {
        return new PromotionRule(
                id,
                1L,
                PromotionType.FREE_SHIPPING,
                "Free shipping",
                scope,
                null,
                new FreeShippingRule(Money.usd(threshold), Set.of("STANDARD")),
                true,
                Bearer.PLATFORM,
                0,
                1,
                budgetRemaining);
    }

    @Test
    void picksLowestThresholdAmongStoreWideFreeShipping() {
        PromotionRule threshold = new PromotionRule(
                9L,
                1L,
                PromotionType.ORDER_THRESHOLD,
                "Save",
                all(),
                new ThresholdRules(List.of()),
                null,
                true,
                Bearer.PLATFORM,
                0,
                1,
                null);
        PromotionRule category = freeShip(
                2L, "10", new ScopeRule(null, Set.of(5L), null, null, null, null, null, null, null, false, true), null);
        PromotionRule excluded = freeShip(
                3L, "20", new ScopeRule(null, null, null, null, null, Set.of(7L), null, null, null, false, true), null);
        PromotionRule exhausted = freeShip(4L, "30", all(), Money.usd("0"));
        PromotionRule digitalOnly = freeShip(
                5L,
                "40",
                new ScopeRule(Set.of("DIGITAL"), null, null, null, null, null, null, null, null, false, true),
                null);
        PromotionRule high = freeShip(6L, "100", all(), null);
        PromotionRule low = freeShip(7L, "75", null, Money.usd("500"));

        Optional<StoreFreeShippingView> v = StoreFreeShippingService.pick(
                List.of(threshold, category, excluded, exhausted, digitalOnly, high, low));

        assertThat(v).isPresent();
        assertThat(v.get().promotionId()).isEqualTo(7L);
        assertThat(v.get().threshold()).isEqualTo(Money.usd("75"));
        assertThat(v.get().shippingMethods()).containsExactly("STANDARD");
        assertThat(v.get().includeSalePrice()).isTrue();
    }

    @Test
    void emptyWhenNoStoreWideFreeShipping() {
        assertThat(StoreFreeShippingService.pick(List.of())).isEmpty();
        PromotionRule physicalOnly = freeShip(
                1L,
                "50",
                new ScopeRule(Set.of("PHYSICAL"), null, null, null, null, null, null, null, null, false, true),
                null);
        assertThat(StoreFreeShippingService.pick(List.of(physicalOnly))).isPresent();
    }

    @Test
    void cachesPerSellerForSixtySeconds() {
        PromotionCatalog catalog = mock(PromotionCatalog.class);
        AtomicReference<Instant> now = new AtomicReference<>(NOW);
        Clock clock = new Clock() {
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
                return now.get();
            }
        };
        when(catalog.active(any(), any())).thenReturn(List.of(freeShip(1L, "75", all(), null)));
        StoreFreeShippingService service = new StoreFreeShippingService(catalog, clock);

        assertThat(service.storeFreeShipping(1L)).isPresent();
        now.set(NOW.plus(Duration.ofSeconds(30)));
        assertThat(service.storeFreeShipping(1L)).isPresent();
        verify(catalog, times(1)).active(any(), any());

        when(catalog.active(any(), any())).thenReturn(List.of());
        now.set(NOW.plus(Duration.ofSeconds(61)));
        assertThat(service.storeFreeShipping(1L)).isEmpty();
        verify(catalog, times(2)).active(any(), any());
    }
}
