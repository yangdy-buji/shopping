package com.yuanyuan.trade.application.checkout;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.pricing.core.PriceResult;
import com.yuanyuan.pricing.core.PricingMode;
import com.yuanyuan.pricing.core.SplitGroup;
import com.yuanyuan.promotion.api.PromoKind;
import com.yuanyuan.promotion.api.PromotionCalcApi;
import com.yuanyuan.trade.domain.CheckoutSession;
import com.yuanyuan.trade.domain.TradePriceContext;
import com.yuanyuan.trade.domain.TradePricingFacts;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** 结算页包邮凑单提示（变更 iteration-5 #544）：只取 SHIPPING_PROMO、同一卖家只给第一个分组、没有营销结果不报错。 */
class CheckoutShippingHintTest {

    private static PromotionCalcApi.Nudge nudge(PromoKind kind, long seller) {
        return new PromotionCalcApi.Nudge(
                kind,
                1L,
                Money.usd("12.50"),
                Money.usd("6.99"),
                "Add $12.50 more",
                seller,
                "promo.nudge." + kind.name(),
                List.of("12.50"));
    }

    @Test
    void onlyShippingPromoForTheFirstGroupOfEachSeller() {
        PromotionCalcApi.QuoteResult q = mock(PromotionCalcApi.QuoteResult.class);
        when(q.nudges())
                .thenReturn(List.of(
                        nudge(PromoKind.ORDER_PROMO, 1),
                        nudge(PromoKind.SHIPPING_PROMO, 1),
                        nudge(PromoKind.SHIPPING_PROMO, 2)));
        TradePricingFacts facts = new TradePricingFacts();
        facts.quoteResult = q;
        Set<Long> hinted = new HashSet<>();
        var first = CheckoutViews.hintsFor(1, facts, hinted);
        assertThat(first).hasSize(1);
        assertThat(first.getFirst().kind()).isEqualTo("SHIPPING_PROMO");
        assertThat(first.getFirst().messageKey()).isEqualTo("promo.nudge.SHIPPING_PROMO");
        assertThat(CheckoutViews.hintsFor(1, facts, hinted)).isEmpty(); // 同一卖家第二个分组
        assertThat(CheckoutViews.hintsFor(2, facts, hinted)).hasSize(1);
        assertThat(CheckoutViews.hintsFor(3, facts, hinted)).isEmpty();
    }

    @Test
    void noQuoteResultMeansNoHints() {
        assertThat(CheckoutViews.hintsFor(1, null, new HashSet<>())).isEmpty();
        assertThat(CheckoutViews.hintsFor(1, new TradePricingFacts(), new HashSet<>()))
                .isEmpty();
    }

    /** 同一卖家拆成两个分组：只有第一个分组带包邮凑单提示（去重集合跨分组共用）。 */
    @Test
    void groupsOfTheSameSellerShareTheHintOnce() {
        PromotionCalcApi.QuoteResult q = mock(PromotionCalcApi.QuoteResult.class);
        when(q.nudges()).thenReturn(List.of(nudge(PromoKind.SHIPPING_PROMO, 1)));
        TradePriceContext ctx =
                new TradePriceContext(PricingMode.CONFIRM, 1L, null, Money.USD, Instant.EPOCH, List.of(), null);
        ctx.facts().quoteResult = q;
        ctx.setGroups(List.of(
                new SplitGroup("G1", 1, FulfillmentType.PHYSICAL, null, null, null, null, null, List.of()),
                new SplitGroup("G2", 1, FulfillmentType.PHYSICAL, null, null, null, null, null, List.of())));
        CheckoutSession.Input input = mock(CheckoutSession.Input.class);
        when(input.lines()).thenReturn(List.of());
        PriceResult r = mock(PriceResult.class);
        when(r.lines()).thenReturn(List.of());
        when(r.groups()).thenReturn(List.of());

        var groups = CheckoutViews.groups(input, r, ctx, new ArrayList<>(), java.util.Map.of());

        assertThat(groups).hasSize(2);
        assertThat(groups.get(0).hints()).hasSize(1);
        assertThat(groups.get(1).hints()).isEmpty();
    }
}
