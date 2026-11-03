package com.yuanyuan.trade.application.pricing;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.promotion.api.PromoKind;
import com.yuanyuan.promotion.api.PromotionCalcApi.Nudge;
import com.yuanyuan.promotion.api.PromotionCalcApi.QuoteResult;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 凑单提示映射（iteration-4 #331）：按卖家分组、带 key 与参数；没有卖家的旧式 Nudge 丢弃；无报价为空。 */
class PromoNudgesTest {

    static QuoteResult quote(List<Nudge> nudges) {
        return new QuoteResult(
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                null,
                nudges,
                null,
                Money.zero(),
                "q",
                "none");
    }

    @Test
    void groupsBySellerAndKeepsKeys() {
        Nudge a = Nudge.keyed(
                PromoKind.ORDER_PROMO,
                9L,
                1L,
                Money.usd("6.03"),
                Money.usd("5.00"),
                MessageText.of("promo.nudge.ORDER_PROMO", "6.03", "5.00"));
        Nudge legacy = new Nudge(PromoKind.ORDER_PROMO, 8L, Money.usd("1"), Money.usd("1"), "old");
        QuoteResult q = quote(List.of(a, legacy));

        var bySeller = PromoNudges.bySeller(q);
        assertThat(bySeller).containsOnlyKeys(1L);
        assertThat(bySeller.get(1L).getFirst().message()).isEqualTo("Spend $6.03 more to save $5.00");
        assertThat(bySeller.get(1L).getFirst().kind()).isEqualTo("ORDER_PROMO");
        assertThat(bySeller.get(1L).getFirst().args()).containsExactly("6.03", "5.00");

        var hints = PromoNudges.sellerHints(q);
        assertThat(hints).singleElement().satisfies(h -> {
            assertThat(h.sellerId()).isEqualTo(1L);
            assertThat(h.gapToNextTier()).isEqualTo(Money.usd("6.03"));
            assertThat(h.messageKey()).isEqualTo("promo.nudge.ORDER_PROMO");
        });
        assertThat(PromoNudges.bySeller((QuoteResult) null)).isEmpty();
        assertThat(PromoNudges.sellerHints((PricingService.Priced) null)).isEmpty();
    }
}
