package com.yuanyuan.product.domain.price;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.common.Money;
import com.yuanyuan.product.api.PriceHint;
import com.yuanyuan.product.api.PriceType;
import org.junit.jupiter.api.Test;

/** 设价提示（变更 iteration-5 #782）：买家支付价低于 $0.50 给不拦截的提示，与护栏无关。 */
class PriceHintsTest {

    @Test
    void buyerPricesBelowFiftyCentsGetTheCardMinimumHint() {
        for (PriceType t : new PriceType[] {PriceType.REGULAR, PriceType.SALE}) {
            assertThat(PriceHints.of(t, Money.usd("0.49"))).singleElement().satisfies(h -> {
                assertThat(h.code()).isEqualTo(PriceHint.BELOW_CARD_MINIMUM);
                assertThat(h.messageKey()).isEqualTo("PRICE_HINT.BELOW_CARD_MINIMUM");
                assertThat(h.message())
                        .isEqualTo("Prices under $0.50 can't be paid by card when bought alone."
                                + " We recommend at least $0.50.");
            });
            assertThat(PriceHints.of(t, Money.usd("0.01"))).hasSize(1);
        }
    }

    @Test
    void noHintAtFiftyCentsForNonBuyerPricesOrWithoutAmount() {
        assertThat(PriceHints.of(PriceType.REGULAR, Money.usd("0.50"))).isEmpty();
        assertThat(PriceHints.of(PriceType.REGULAR, Money.usd("19.99"))).isEmpty();
        assertThat(PriceHints.of(PriceType.MSRP, Money.usd("0.10"))).isEmpty();
        assertThat(PriceHints.of(PriceType.COST, Money.usd("0.10"))).isEmpty();
        assertThat(PriceHints.of(PriceType.REGULAR, null)).isEmpty();
        // 未通过“价格须大于 0”的校验不会走到这里；即便为 0 也不提示（0 元单不走渠道）
        assertThat(PriceHints.of(PriceType.REGULAR, Money.usd("0.00"))).isEmpty();
    }

    @Test
    void hintsAreNotGuardrailHits() {
        // 只看护栏：$0.30 首次设价、没有成本时不命中任何护栏，不二次确认、不审批
        assertThat(Guardrail.none().evaluate(null, Money.usd("0.30"), null)).isEmpty();
    }
}
