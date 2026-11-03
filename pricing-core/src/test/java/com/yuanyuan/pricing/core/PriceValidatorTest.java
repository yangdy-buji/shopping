package com.yuanyuan.pricing.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.common.model.FulfillmentType;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

/** 校验与落账步骤的失败分支，以及上下文、小类型的边界。 */
class PriceValidatorTest {

    static PriceLine priced(String key, String price) {
        return new PriceLine(
                key,
                1,
                1,
                1,
                null,
                ItemType.GOODS,
                null,
                null,
                "IN_STOCK",
                null,
                Quantity.of(1),
                FulfillmentType.PHYSICAL,
                "txcd",
                1L,
                BigDecimal.ONE,
                price == null ? null : Money.usd(price),
                null,
                "LIST",
                1);
    }

    static SplitGroup group(String key, String... lines) {
        return new SplitGroup(
                key, 1, FulfillmentType.PHYSICAL, 1L, "90001", "CA", DeliveryBy.PLATFORM, "STANDARD", List.of(lines));
    }

    static DefaultPriceContext ctx(PricingMode mode, PriceLine... lines) {
        return DefaultPriceContext.builder(mode, Money.USD, Instant.EPOCH)
                .lines(List.of(lines))
                .build();
    }

    static AmountDetail detail(String line, String group, AmountComponent c, String amount) {
        return new AmountDetail(line, group, c, Money.usd(amount), null, null, "", null);
    }

    static void assertInvariant(DefaultPriceContext c, Consumer<DefaultPriceContext> setup, String message) {
        setup.accept(c);
        assertThatThrownBy(() -> new SummaryStep().apply(c))
                .isInstanceOf(PricingInvariantException.class)
                .hasMessageContaining(message);
    }

    static PromotionQuote quote(
            List<PromotionQuote.LineAllocation> lines, List<PromotionQuote.GroupAllocation> groups, String total) {
        return new PromotionQuote(lines, groups, List.of(), total == null ? null : Money.usd(total), "q", "d");
    }

    @Test
    void groupCoverageRules() {
        assertInvariant(ctx(PricingMode.SUBMIT, priced("A", null)), c -> {}, "no price at SUBMIT");
        assertInvariant(
                ctx(PricingMode.CONFIRM, priced("A", "1"), priced("B", "1")),
                c -> c.setGroups(List.of(group("G", "A"), group("G", "B"))),
                "duplicate groupKey");
        assertInvariant(
                ctx(PricingMode.CONFIRM, priced("A", "1")),
                c -> c.setGroups(List.of(group("G", "A", "X"))),
                "unknown line");
        assertInvariant(
                ctx(PricingMode.CONFIRM, priced("A", "1")),
                c -> c.setGroups(List.of(group("G", "A"), group("H", "A"))),
                "more than one group");
        assertInvariant(ctx(PricingMode.CONFIRM, priced("A", "1")), c -> {}, "not in any group");
        assertInvariant(
                ctx(PricingMode.CONFIRM, priced("A", "1")),
                c -> {
                    c.setGroups(List.of(group("G", "A")));
                    c.setGroupFreight("H", Money.usd("1"));
                },
                "freight for unknown group");
    }

    @Test
    void detailRules() {
        assertInvariant(
                ctx(PricingMode.CART, priced("A", "1")),
                c -> c.addDetail(detail("A", null, AmountComponent.ITEM_PRICE, "-1")),
                "detail sign");
        assertInvariant(
                ctx(PricingMode.CART, priced("A", "1")),
                c -> c.addDetail(detail("A", null, AmountComponent.COUPON, "1")),
                "detail sign");
        assertInvariant(
                ctx(PricingMode.CART, priced("A", "1")),
                c -> c.addDetail(detail("Z", null, AmountComponent.ITEM_PRICE, "1")),
                "unknown line");
        assertInvariant(
                ctx(PricingMode.CART, priced("A", "1")),
                c -> c.addDetail(detail(null, "G", AmountComponent.COUPON, "-1")),
                "without lineKey");
        assertInvariant(
                ctx(PricingMode.CART, priced("A", "1")),
                c -> c.addDetail(detail(null, "G", AmountComponent.FREIGHT, "1")),
                "unknown group");
        assertInvariant(
                ctx(PricingMode.CART, priced("A", "1")),
                c -> {
                    c.addDetail(detail("A", null, AmountComponent.ITEM_PRICE, "1"));
                    c.addDetail(detail("A", null, AmountComponent.ORDER_PROMO, "-2"));
                },
                "line amount negative");
        assertInvariant(
                ctx(PricingMode.CONFIRM, priced("A", "1")),
                c -> {
                    c.setGroups(List.of(group("G", "A")));
                    c.addDetail(detail(null, "G", AmountComponent.FREIGHT, "1"));
                    c.addDetail(detail(null, "G", AmountComponent.SHIPPING_PROMO, "-2"));
                },
                "shipping discount exceeds freight");
    }

    @Test
    void promotionTotalMustMatchAllocations() {
        PromotionQuote.LineAllocation a = new PromotionQuote.LineAllocation(
                "A", AmountComponent.ORDER_PROMO, "PROMOTION", "1", Money.usd("0.50"), "PLATFORM", null);
        PromotionQuote.LineAllocation giftPromo = new PromotionQuote.LineAllocation(
                "A", AmountComponent.GIFT_PROMO, "PROMOTION", "1", Money.usd("9.00"), "PLATFORM", null);
        assertInvariant(
                ctx(PricingMode.CART, priced("A", "1")),
                c -> c.setPromotionQuote(quote(List.of(a, giftPromo), List.of(), "0.40")),
                "promotion allocations");
        assertInvariant(
                ctx(PricingMode.CART, priced("A", "1")),
                c -> c.setPromotionQuote(quote(List.of(a), List.of(), null)),
                "promotion allocations");
        DefaultPriceContext ok = ctx(PricingMode.CART, priced("A", "1"));
        ok.setPromotionQuote(quote(List.of(a, giftPromo), List.of(), "0.50"));
        new SummaryStep().apply(ok);
        // 满减分摊到不存在的行
        DefaultPriceContext bad = ctx(PricingMode.CART, priced("A", "1"));
        bad.setPromotionQuote(quote(
                List.of(new PromotionQuote.LineAllocation(
                        "X", AmountComponent.ORDER_PROMO, "PROMOTION", "1", Money.usd("0.50"), null, null)),
                List.of(),
                "0.50"));
        assertThatThrownBy(() -> new PostingSteps.OrderPromotionPosting().apply(bad))
                .isInstanceOf(PricingInvariantException.class);
    }

    @Test
    void postingStepEdgeCases() {
        // 无营销结果、无税结果时落账步骤什么都不做
        DefaultPriceContext empty = ctx(PricingMode.CONFIRM, priced("A", "1"));
        new PostingSteps.GiftPosting().apply(empty);
        new PostingSteps.CouponPosting().apply(empty);
        new PostingSteps.ShippingPromotionPosting().apply(empty);
        new PostingSteps.TaxPosting().apply(empty);
        assertThat(empty.details()).isEmpty();

        // 赠品行缺失
        DefaultPriceContext gift = ctx(PricingMode.CONFIRM, priced("A", "1"));
        gift.setPromotionQuote(new PromotionQuote(
                List.of(),
                List.of(),
                List.of(new PromotionQuote.GiftLine(
                        "gift:1:2", 1, 2, Quantity.of(1), Money.usd("3"), List.of("A"), "PLATFORM")),
                Money.zero(),
                "q",
                "d"));
        assertThatThrownBy(() -> new PostingSteps.GiftPosting().apply(gift))
                .isInstanceOf(PricingInvariantException.class);
        // 0 元赠品：只入 ITEM_PRICE 0，不冲减
        DefaultPriceContext freeGift = ctx(PricingMode.CONFIRM, priced("A", "1"), priced("gift:1:2", "0"));
        freeGift.setPromotionQuote(new PromotionQuote(
                List.of(),
                List.of(),
                List.of(new PromotionQuote.GiftLine(
                        "gift:1:2", 1, 2, Quantity.of(1), Money.zero(), List.of("A"), "PLATFORM")),
                Money.zero(),
                "q",
                "d"));
        new PostingSteps.ItemPricePosting().apply(freeGift);
        new PostingSteps.GiftPosting().apply(freeGift);
        assertThat(freeGift.details())
                .extracting(AmountDetail::component)
                .containsExactly(AmountComponent.ITEM_PRICE, AmountComponent.ITEM_PRICE);

        // 税：未知行、0 税额与无费用 Map、无分组的行
        DefaultPriceContext tax = ctx(PricingMode.CONFIRM, priced("A", "1"), priced("B", "1"));
        tax.setTaxResult(new TaxResult(Map.of("Z", Money.usd("1")), List.of(), false));
        assertThatThrownBy(() -> new PostingSteps.TaxPosting().apply(tax))
                .isInstanceOf(PricingInvariantException.class);
        DefaultPriceContext tax2 = ctx(PricingMode.CONFIRM, priced("A", "1"), priced("B", "1"));
        tax2.setGroups(List.of(group("G", "A")));
        tax2.setTaxResult(new TaxResult(
                Map.of("A", Money.zero(), "B", Money.usd("0.10")),
                List.of(
                        new TaxResult.GroupTax("G", "calc", null, null, false),
                        new TaxResult.GroupTax("H", null, Money.usd("0.05"), Map.of("X", Money.zero()), false)),
                false));
        new PostingSteps.TaxPosting().apply(tax2);
        assertThat(tax2.details())
                .extracting(AmountDetail::lineKey, AmountDetail::sourceId)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple("B", ""), org.assertj.core.groups.Tuple.tuple(null, ""));

        // 0 运费与 0 运费优惠不落账
        DefaultPriceContext freight = ctx(PricingMode.CONFIRM, priced("A", "1"));
        freight.setGroupFreight("G", Money.zero());
        freight.setPromotionQuote(quote(
                List.of(),
                List.of(new PromotionQuote.GroupAllocation("G", "PROMOTION", null, Money.zero(), null)),
                "0"));
        new PostingSteps.FreightPosting().apply(freight);
        new PostingSteps.ShippingPromotionPosting().apply(freight);
        assertThat(freight.details()).isEmpty();
        assertThat(new PostingSteps.FreightPosting().enabledFor(PricingMode.CART))
                .isFalse();
        assertThat(new PostingSteps.ShippingPromotionPosting().enabledFor(PricingMode.SUBMIT))
                .isTrue();
        assertThat(new PostingSteps.TaxPosting().enabledFor(PricingMode.DISPLAY))
                .isFalse();
    }

    @Test
    void contextGuards() {
        DefaultPriceContext c = ctx(PricingMode.CONFIRM, priced("A", "1"));
        assertThatThrownBy(() -> c.addLine(priced("A", "2"))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> c.replaceLine(priced("Z", "2"))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> c.setGroupFreight("G", Money.usd("-1"))).isInstanceOf(IllegalArgumentException.class);
        assertThat(c.line("Z")).isEmpty();
        assertThat(c.buyerId()).isNull();
        assertThat(c.at()).isEqualTo(Instant.EPOCH);
        assertThat(c.currency()).isEqualTo(Money.USD);
        assertThat(c.promotionQuote()).isEmpty();
        assertThat(c.taxResult()).isEmpty();
    }

    @Test
    void smallTypes() {
        assertThat(PricingMode.CONFIRM.full()).isTrue();
        assertThat(PricingMode.SUBMIT.full()).isTrue();
        assertThat(PricingMode.RENEWAL.full()).isTrue();
        assertThat(PricingMode.DISPLAY.full()).isFalse();
        assertThat(PricingMode.CART.full()).isFalse();
        // 地址 toString 不含街道与完整邮编
        ShipToAddress a = new ShipToAddress("1 Main St", "Apt 2", "Denver", "CO", "80202", "US");
        assertThat(a.toString()).doesNotContain("Main").doesNotContain("80202").contains("zip3=802");
        assertThat(new ShipToAddress(null, null, null, "CO", "80", "US").toString())
                .contains("zip3=80");
        assertThat(new ShipToAddress(null, null, null, null, null, "US").toString())
                .contains("zip3=null");
        assertThat(
                        new PriceStep() {
                            @Override
                            public int order() {
                                return 1;
                            }

                            @Override
                            public void apply(PriceContext ctx) {}
                        }.enabledFor(PricingMode.DISPLAY))
                .isTrue();
    }

    @Test
    void freightSplitterAndTaxBases() {
        PriceLine heavy = priced("A", "1");
        PriceLine noWeight = new PriceLine(
                "B",
                1,
                1,
                1,
                null,
                ItemType.GOODS,
                null,
                null,
                null,
                null,
                Quantity.of(2),
                FulfillmentType.PHYSICAL,
                null,
                null,
                null,
                Money.usd("1"),
                null,
                null,
                0);
        Map<String, Money> split = FreightSplitter.byWeight(
                Money.usd("10.00"),
                List.of(group("G", "A"), group("H", "B"), group("I", "missing")),
                List.of(heavy, noWeight));
        assertThat(split)
                .containsExactly(
                        Map.entry("G", Money.usd("10.00")), Map.entry("H", Money.zero()), Map.entry("I", Money.zero()));
        // 全部无重量：平均分摊，尾差给前面的分组
        assertThat(FreightSplitter.byWeight(Money.usd("1.00"), List.of(group("H", "B"), group("I")), List.of(noWeight)))
                .containsExactly(Map.entry("H", Money.usd("0.50")), Map.entry("I", Money.usd("0.50")));
        assertThatThrownBy(() -> FreightSplitter.byWeight(Money.usd("-1"), List.of(group("G")), List.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> FreightSplitter.byWeight(Money.usd("1"), List.of(), List.of()))
                .isInstanceOf(IllegalArgumentException.class);

        DefaultPriceContext c = ctx(PricingMode.CONFIRM, priced("A", "5"));
        c.addDetail(detail("A", null, AmountComponent.ITEM_PRICE, "5"));
        c.addDetail(detail("A", null, AmountComponent.GIFT_PROMO, "-6"));
        c.addDetail(detail("A", null, AmountComponent.TAX, "1"));
        c.addDetail(detail(null, "G", AmountComponent.FREIGHT, "2"));
        c.addDetail(detail(null, "G", AmountComponent.SHIPPING_PROMO, "-3"));
        c.addDetail(detail(null, "G", AmountComponent.TAX, "1"));
        c.addDetail(detail(null, "H", AmountComponent.FREIGHT, "4"));
        TaxBases.LineBase base = TaxBases.line(c, "A");
        assertThat(base.gross()).isEqualTo(Money.usd("5"));
        assertThat(base.discount()).isEqualTo(Money.usd("6"));
        assertThat(base.net()).isEqualTo(Money.zero());
        assertThat(TaxBases.freight(c, "G")).isEqualTo(Money.zero());
        assertThat(TaxBases.freight(c, "H")).isEqualTo(Money.usd("4"));
        // 摘要：无地址、分组中有不存在的行也能计算；输入不同摘要不同
        c.setGroups(List.of(group("G", "A", "ghost")));
        String d1 = TaxBases.inputDigest(c);
        assertThat(d1).hasSize(64);
        c.setGroups(List.of(group("G", "A")));
        assertThat(TaxBases.inputDigest(c)).isNotEqualTo(d1);
    }

    @Test
    void snapshotEdgeCases() {
        PriceResult.Totals t = new PriceResult.Totals(
                Money.usd("1"), Money.zero(), Money.zero(), Money.zero(), Money.zero(), Money.zero(), Money.usd("1"));
        PriceSnapshot base = new PriceSnapshot(
                PricingMode.CONFIRM,
                Map.of("A", 1L),
                Map.of("A", Money.usd("1")),
                "q",
                "d",
                Map.of(),
                Map.of(),
                false,
                "x",
                t);
        PriceSnapshot noPrice = new PriceSnapshot(
                PricingMode.SUBMIT, Map.of("A", 1L), Map.of(), "q", "d", Map.of(), Map.of(), false, "x", t);
        assertThat(base.changesTo(noPrice)).containsExactly(PriceSnapshot.ChangeReason.PRICE_CHANGED);
        assertThat(noPrice.changesTo(base)).containsExactly(PriceSnapshot.ChangeReason.PRICE_CHANGED);
        assertThat(noPrice.changesTo(noPrice)).isEmpty();
        PriceSnapshot newVersion = new PriceSnapshot(
                PricingMode.SUBMIT,
                Map.of("A", 2L),
                Map.of("A", Money.usd("1")),
                "q",
                "d2",
                Map.of(),
                Map.of(),
                false,
                "x",
                t);
        assertThat(base.changesTo(newVersion))
                .containsExactlyInAnyOrder(
                        PriceSnapshot.ChangeReason.PRICE_CHANGED, PriceSnapshot.ChangeReason.PROMOTION_CHANGED);
        PriceSnapshot otherLines = new PriceSnapshot(
                PricingMode.SUBMIT,
                Map.of("B", 1L),
                Map.of(),
                "q",
                "d",
                Map.of(),
                Map.of(),
                false,
                "x",
                new PriceResult.Totals(
                        Money.usd("1"),
                        Money.usd("1"),
                        Money.usd("1"),
                        Money.usd("1"),
                        Money.zero(),
                        Money.usd("1"),
                        Money.usd("1")));
        assertThat(base.changesTo(otherLines))
                .containsExactlyInAnyOrder(
                        PriceSnapshot.ChangeReason.LINES_CHANGED,
                        PriceSnapshot.ChangeReason.PROMOTION_CHANGED,
                        PriceSnapshot.ChangeReason.FREIGHT_CHANGED,
                        PriceSnapshot.ChangeReason.TAX_CHANGED);
    }
}
