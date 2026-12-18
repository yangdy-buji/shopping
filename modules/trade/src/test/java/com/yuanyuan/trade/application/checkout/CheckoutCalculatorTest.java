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
import com.yuanyuan.trade.api.ReceiverSnapshot;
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

    static final ReceiverSnapshot SHIP_TO = new ReceiverSnapshot(
            "A",
            "+12125550147",
            null,
            "1 Main St",
            null,
            "New York",
            "NY",
            "10013",
            "US",
            true,
            false,
            false,
            null,
            "h");

    static CheckoutResult result(List<SplitGroupView> groups, String tax) {
        return result(groups, tax, SHIP_TO);
    }

    static CheckoutResult result(List<SplitGroupView> groups, String tax, ReceiverSnapshot shipTo) {
        return new CheckoutResult(
                "sid",
                CheckoutSource.BUY_NOW,
                1,
                Instant.EPOCH,
                "t",
                1L,
                shipTo,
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

    /** 第一次填地址：运费与税是新算出的，不提示“变化”（买家自测 2026-12-18）。 */
    @Test
    void noChangeNoticeWhenTheFirstAddressIsAdded() {
        CheckoutResult noAddress = result(List.of(group("G1", 1, "0.00", "10.00")), "0", null);
        assertThat(CheckoutViews.diff(noAddress, List.of(group("G1", 1, "5.95", "10.00")), price("1.00")))
                .isEmpty();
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

    /** 子单参数（配送备注）与配送方式同一继承规则：分组键因换仓变化后由同卖家、同履约类型的新分组继承（iteration-4 #283）。 */
    @Test
    void groupAttrsAreInheritedByRegroupedShipment() {
        CheckoutResult prev = result(List.of(group("OLD", 1, "5.99", "10.00")), "0");
        SplitGroup now = new SplitGroup(
                "NEW", 1, FulfillmentType.PHYSICAL, 2L, "07114", "NJ", DeliveryBy.PLATFORM, "STANDARD", List.of("L1"));
        SplitGroup otherSeller = new SplitGroup(
                "OTHER",
                2,
                FulfillmentType.PHYSICAL,
                3L,
                "75201",
                "TX",
                DeliveryBy.PLATFORM,
                "STANDARD",
                List.of("L2"));
        Map<String, Map<String, String>> attrs = Map.of("OLD", Map.of("plat.delivery_note", "Leave at door"));
        assertThat(CheckoutCalculator.inheritByGroup(attrs, List.of(now, otherSeller), prev))
                .containsExactly(Map.entry("NEW", Map.of("plat.delivery_note", "Leave at door")));
        // 分组仍在：原样保留
        assertThat(CheckoutCalculator.inheritByGroup(
                        Map.of("NEW", Map.of("plat.delivery_note", "x")), List.of(now), prev))
                .containsExactly(Map.entry("NEW", Map.of("plat.delivery_note", "x")));
    }

    /** 刷新与操作复用会话已有的风控结论，换地址时重新判定（iteration-2 #92，iteration-4 #282）。 */
    @Test
    void knownRiskVerdictIsReusedUntilAddressChanges() {
        CheckoutResult prev = result(List.of(group("G1", 1, "5.99", "10.00")), "0"); // addressId = 1
        com.yuanyuan.trade.domain.CheckoutSession.Input same = new com.yuanyuan.trade.domain.CheckoutSession.Input(
                List.of(), 1L, Map.of(), com.yuanyuan.trade.api.CouponMode.AUTO, List.of(), Map.of(), Map.of());
        com.yuanyuan.trade.domain.CheckoutSession.Input moved = new com.yuanyuan.trade.domain.CheckoutSession.Input(
                List.of(), 2L, Map.of(), com.yuanyuan.trade.api.CouponMode.AUTO, List.of(), Map.of(), Map.of());
        assertThat(CheckoutCalculator.reusable("ALLOW", prev, same)).isTrue();
        assertThat(CheckoutCalculator.reusable("ALLOW", prev, moved)).isFalse();
        assertThat(CheckoutCalculator.reusable(null, prev, same)).isFalse();
        assertThat(CheckoutCalculator.reusable("ALLOW", null, same)).isFalse();
        assertThat(CheckoutCalculator.known("BLOCK", prev).verdict())
                .isEqualTo(com.yuanyuan.user.api.RiskApi.RiskVerdict.BLOCK);
        assertThat(CheckoutCalculator.known("CHALLENGE", prev).challengeProvider())
                .isNull();
    }
}
