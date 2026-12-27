package com.yuanyuan.product.application.price;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.common.Money;
import com.yuanyuan.product.api.PriceQueryApi.ProductPriceSummaryView;
import com.yuanyuan.product.domain.price.EffectivePrice;
import com.yuanyuan.product.domain.price.PriceSource;
import com.yuanyuan.product.domain.price.StrikeType;
import java.util.Currency;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 列表价格聚合：划线价跟着最低价那个规格走（cn-#130）。 */
class PriceSummaryTest {

    @Test
    void strikeComesFromTheLowestPricedOffer() {
        // 最低价 10 的划线价是 30；另一规格 20、划线价 25：不能拿 25 配 10
        ProductPriceSummaryView v =
                PriceQueryService.summarize(1L, List.of(price(2, "20.00", "25.00"), price(3, "10.00", "30.00")));
        assertThat(v.minPrice()).isEqualTo(cny("10.00"));
        assertThat(v.maxPrice()).isEqualTo(cny("20.00"));
        assertThat(v.minStrike()).isEqualTo(cny("30.00"));
        assertThat(v.lowestOfferId()).isEqualTo(3);
        assertThat(v.offerCount()).isEqualTo(2);
    }

    @Test
    void noStrikeWhenTheLowestPricedOfferHasNone() {
        ProductPriceSummaryView v =
                PriceQueryService.summarize(1L, List.of(price(2, "20.00", "25.00"), price(3, "10.00", null)));
        assertThat(v.minStrike()).isNull();
    }

    private static EffectivePrice price(long offerId, String unit, String strike) {
        return new EffectivePrice(
                offerId,
                1L,
                cny(unit),
                cny(unit),
                PriceSource.REGULAR,
                1L,
                strike == null ? null : cny(strike),
                strike == null ? StrikeType.NONE : StrikeType.WAS,
                null);
    }

    private static Money cny(String amount) {
        return Money.of(amount, Currency.getInstance("CNY"));
    }
}
