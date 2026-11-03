package com.yuanyuan.trade.application.checkout;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.pricing.core.ItemType;
import com.yuanyuan.pricing.core.SplitGroup;
import com.yuanyuan.trade.api.CheckoutApi.CheckoutLineView;
import com.yuanyuan.trade.api.CheckoutApi.CheckoutResult;
import com.yuanyuan.trade.api.CheckoutApi.PriceChange;
import com.yuanyuan.trade.api.CheckoutApi.SplitGroupView;
import com.yuanyuan.trade.api.CheckoutSource;
import com.yuanyuan.trade.api.PriceBreakdownView;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class CheckoutCalculatorTest {

    static SplitGroupView group(String key, long seller, String freight, String unit) {
        CheckoutLineView line = new CheckoutLineView(
                "L1",
                ItemType.GOODS,
                null,
                7,
                8,
                "t",
                null,
                List.of(),
                Money.usd(unit),
                Money.usd(unit),
                Quantity.ONE,
                Money.usd(unit),
                Money.zero(),
                Money.zero(),
                Money.usd(unit),
                null,
                Map.of());
        return new SplitGroupView(
                key,
                seller,
                null,
                FulfillmentType.PHYSICAL,
                DeliveryBy.PLATFORM,
                null,
                true,
                List.of("STANDARD", "EXPEDITED"),
                "STANDARD",
                Money.usd(freight),
                null,
                List.of(line));
    }

    static PriceBreakdownView price(String tax) {
        Money z = Money.zero();
        return new PriceBreakdownView(z, z, z, z, z, Money.usd(tax), z, z, z);
    }

    static CheckoutResult result(List<SplitGroupView> groups, String tax) {
        return new CheckoutResult(
                "sid",
                CheckoutSource.BUY_NOW,
                1,
                Instant.EPOCH,
                "t",
                1L,
                null,
                groups,
                price(tax),
                List.of(),
                List.of(),
                List.of(),
                null,
                0,
                List.of(),
                List.of());
    }

    @Test
    void diffReportsFreightTaxGroupAndPriceChanges() {
        CheckoutResult prev = result(List.of(group("G1", 1, "5.99", "10.00")), "1.00");
        List<PriceChange> changes = CheckoutViews.diff(prev, List.of(group("G1", 1, "14.99", "12.00")), price("1.20"));
        assertThat(changes)
                .extracting(PriceChange::code)
                .containsExactly("FREIGHT_CHANGED", "PRICE_CHANGED", "TAX_CHANGED");
        assertThat(changes.getFirst().message()).isEqualTo("Shipping +$9.00");
        assertThat(CheckoutViews.diff(prev, List.of(group("G2", 1, "1.00", "10.00")), price("1.00")))
                .extracting(PriceChange::code)
                .containsExactly("GROUP_CHANGED");
        assertThat(CheckoutViews.diff(null, List.of(), price("0"))).isEmpty();
        assertThat(CheckoutViews.diff(prev, List.of(group("G1", 1, "1.00", "10.00")), price("1.00"))
                        .getFirst()
                        .message())
                .isEqualTo("Shipping -$4.99");
    }

    @Test
    void shippingChoiceIsInheritedByRegroupedShipment() {
        CheckoutResult prev = result(List.of(group("OLD", 1, "5.99", "10.00")), "0");
        SplitGroup now = new SplitGroup(
                "NEW", 1, FulfillmentType.PHYSICAL, 2L, "07114", "NJ", DeliveryBy.PLATFORM, "STANDARD", List.of("L1"));
        assertThat(CheckoutCalculator.inheritShipping(Map.of("OLD", "EXPEDITED"), List.of(), List.of(now), prev))
                .containsExactly(Map.entry("NEW", "EXPEDITED"));
        assertThat(CheckoutCalculator.inheritShipping(Map.of("NEW", "STANDARD"), List.of(), List.of(now), prev))
                .containsExactly(Map.entry("NEW", "STANDARD"));
        assertThat(CheckoutCalculator.inheritShipping(Map.of("GONE", "EXPEDITED"), List.of(), List.of(now), null))
                .isEmpty();
    }
}
