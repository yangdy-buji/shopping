package com.yuanyuan.pricing.core;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.common.Money;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 提交比对：买家看得到的任何价格项变化都要求重新确认；只换版本号、金额不变不打扰买家（交易缺陷修复 iteration-4 #285）。 */
class PriceSnapshotVisibleTest {

    static PriceResult.Totals totals(String item, String discount, String pay) {
        Money z = Money.zero();
        return new PriceResult.Totals(Money.usd(item), Money.usd(discount), z, z, z, z, Money.usd(pay));
    }

    static PriceSnapshot snap(
            Map<String, Long> versions, Map<String, Money> prices, String digest, PriceResult.Totals t) {
        return new PriceSnapshot(PricingMode.CONFIRM, versions, prices, "q", digest, Map.of(), Map.of(), false, "d", t);
    }

    final PriceSnapshot base =
            snap(Map.of("L1", 1L), Map.of("L1", Money.usd("20.00")), "v1", totals("20.00", "0.00", "20.00"));

    @Test
    void unchangedIsSame() {
        assertThat(base.sameBuyerVisible(snap(
                        Map.of("L1", 1L), Map.of("L1", Money.usd("20.00")), "v1", totals("20.00", "0.00", "20.00"))))
                .isTrue();
    }

    @Test
    void priceUpWithEqualExtraDiscountIsVisibleEvenThoughPayIsSame() {
        PriceSnapshot latest =
                snap(Map.of("L1", 2L), Map.of("L1", Money.usd("25.00")), "v2", totals("25.00", "5.00", "20.00"));
        assertThat(base.samePayAmount(latest)).isTrue();
        assertThat(base.sameBuyerVisible(latest)).isFalse();
    }

    @Test
    void versionOnlyChangeIsNotVisible() {
        PriceSnapshot latest =
                snap(Map.of("L1", 2L), Map.of("L1", Money.usd("20.00")), "v2", totals("20.00", "0.00", "20.00"));
        assertThat(base.changesTo(latest)).isNotEmpty();
        assertThat(base.sameBuyerVisible(latest)).isTrue();
    }

    @Test
    void lineAddedOrRemovedIsVisible() {
        PriceSnapshot withGift = snap(
                Map.of("L1", 1L, "gift:1", 0L),
                Map.of("L1", Money.usd("20.00"), "gift:1", Money.usd("5.00")),
                "v1",
                totals("25.00", "5.00", "20.00"));
        assertThat(base.sameBuyerVisible(withGift)).isFalse();
        assertThat(withGift.sameBuyerVisible(base)).isFalse();
    }
}
