package com.yuanyuan.trade.application.pricing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuanyuan.channel.tax.api.TaxProvider;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.pricing.core.AmountComponent;
import com.yuanyuan.pricing.core.AmountDetail;
import com.yuanyuan.pricing.core.ItemType;
import com.yuanyuan.pricing.core.PriceLine;
import com.yuanyuan.pricing.core.PricingMode;
import com.yuanyuan.pricing.core.ShipToAddress;
import com.yuanyuan.pricing.core.SplitGroup;
import com.yuanyuan.trade.domain.PriceWarnings;
import com.yuanyuan.trade.domain.TradePriceContext;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 税为估算的提示（变更 iteration-5 #783）：税基全为 0 且无州规定费用时不提示（零元单），否则照常提示。 */
class TaxEstimatedNoticeTest {

    @Test
    void fullyDiscountedOrderWithFreeShippingHasNoEstimatedTaxNotice() {
        assertThat(warn(Money.usd("-20.00"), Money.usd("0.00"), Map.of())).isFalse();
    }

    @Test
    void anyTaxableAmountKeepsTheNotice() {
        assertThat(warn(Money.usd("-19.70"), Money.usd("0.00"), Map.of())).isTrue();
        assertThat(warn(Money.usd("-20.00"), Money.usd("5.95"), Map.of())).isTrue();
        assertThat(warn(Money.usd("-20.00"), Money.usd("0.00"), Map.of("CO_RETAIL_DELIVERY_FEE", Money.usd("0.29"))))
                .isTrue();
    }

    private static boolean warn(Money coupon, Money freight, Map<String, Money> fees) {
        PriceLine l = new PriceLine(
                "L1",
                1,
                2,
                3,
                null,
                ItemType.GOODS,
                null,
                null,
                "IN_STOCK",
                null,
                Quantity.of(1),
                FulfillmentType.PHYSICAL,
                "P",
                null,
                null,
                Money.usd("20.00"),
                Money.usd("20.00"),
                "LIST",
                1);
        TradePriceContext ctx = new TradePriceContext(
                PricingMode.CONFIRM,
                1L,
                new ShipToAddress("1120 SW 5th Ave", null, "Portland", "OR", "97204", "US"),
                Money.USD,
                Instant.EPOCH,
                List.of(l),
                null);
        ctx.setGroups(List.of(new SplitGroup(
                "G1", 1, FulfillmentType.PHYSICAL, 1L, "08817", "NJ", DeliveryBy.PLATFORM, "STANDARD", List.of("L1"))));
        ctx.setGroupFreight("G1", freight);
        ctx.addDetail(
                new AmountDetail("L1", null, AmountComponent.ITEM_PRICE, Money.usd("20.00"), null, null, "", null));
        ctx.addDetail(new AmountDetail("L1", null, AmountComponent.COUPON, coupon, null, null, "", null));
        ctx.addDetail(new AmountDetail(null, "G1", AmountComponent.FREIGHT, freight, null, null, "", null));
        TaxProvider estimated = mock(TaxProvider.class);
        when(estimated.quote(any()))
                .thenReturn(new TaxProvider.TaxQuote(
                        List.of(new TaxProvider.GroupTax("G1", null, Map.of(), Money.usd("0.00"), fees, true, null)),
                        true,
                        "fallback"));
        new TaxStep(estimated).apply(ctx);
        return ctx.toResult().warnings().stream().anyMatch(w -> PriceWarnings.TAX_ESTIMATED.equals(w.code()));
    }
}
