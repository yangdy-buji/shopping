package com.yuanyuan.product.domain.price;

import static com.yuanyuan.product.domain.price.Lines.usd;
import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.product.api.GuardrailHit;
import com.yuanyuan.product.api.GuardrailScope;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;

class GuardrailTest {

    static Guardrail rail(String min, String max, String drop, String rise, String margin, boolean approval) {
        return new Guardrail(
                GuardrailScope.GLOBAL,
                0,
                min == null ? null : usd(min),
                max == null ? null : usd(max),
                drop == null ? null : new BigDecimal(drop),
                rise == null ? null : new BigDecimal(rise),
                margin == null ? null : new BigDecimal(margin),
                approval);
    }

    @Test
    void typoDropIsCaught() {
        // “$199.9 打成 $19.99”
        Guardrail g = rail(null, null, "30.00", null, null, false);
        assertThat(g.evaluate(usd("199.90"), usd("19.99"), null)).containsExactly(GuardrailHit.DROP_OVER_LIMIT);
    }

    @Test
    void dropExactlyAtLimitPasses() {
        Guardrail g = rail(null, null, "30.00", "50.00", null, false);
        assertThat(g.evaluate(usd("100.00"), usd("70.00"), null)).isEmpty();
        assertThat(g.evaluate(usd("100.00"), usd("69.99"), null)).containsExactly(GuardrailHit.DROP_OVER_LIMIT);
        assertThat(g.evaluate(usd("100.00"), usd("150.00"), null)).isEmpty();
        assertThat(g.evaluate(usd("100.00"), usd("150.01"), null)).containsExactly(GuardrailHit.RISE_OVER_LIMIT);
    }

    @Test
    void firstPriceSkipsChangeChecks() {
        Guardrail g = rail(null, null, "1.00", "1.00", null, false);
        assertThat(g.evaluate(null, usd("5.00"), null)).isEmpty();
        assertThat(g.evaluate(usd("0.00"), usd("5.00"), null)).isEmpty();
    }

    @Test
    void minAndMaxAreBlocking() {
        Guardrail g = rail("10.00", "100.00", null, null, null, false);
        List<GuardrailHit> low = g.evaluate(null, usd("9.99"), null);
        assertThat(low).containsExactly(GuardrailHit.BELOW_MIN);
        assertThat(Guardrail.blocks(low)).isTrue();
        assertThat(g.evaluate(null, usd("100.01"), null)).containsExactly(GuardrailHit.ABOVE_MAX);
        assertThat(g.evaluate(null, usd("10.00"), null)).isEmpty();
        assertThat(g.evaluate(null, usd("100.00"), null)).isEmpty();
        assertThat(Guardrail.blocks(List.of(GuardrailHit.DROP_OVER_LIMIT, GuardrailHit.BELOW_COST)))
                .isFalse();
    }

    @Test
    void costAndMargin() {
        Guardrail g = rail(null, null, null, null, "20.00", true);
        assertThat(g.requireApproval()).isTrue();
        assertThat(g.evaluate(null, usd("9.00"), usd("10.00")))
                .containsExactly(GuardrailHit.BELOW_COST, GuardrailHit.MARGIN_TOO_LOW);
        // 毛利 (12.5-10)/12.5 = 20%，刚好达标
        assertThat(g.evaluate(null, usd("12.50"), usd("10.00"))).isEmpty();
        assertThat(g.evaluate(null, usd("12.49"), usd("10.00"))).containsExactly(GuardrailHit.MARGIN_TOO_LOW);
        // 没有毛利阈值时只看成本
        assertThat(rail(null, null, null, null, null, false).evaluate(null, usd("9.00"), usd("10.00")))
                .containsExactly(GuardrailHit.BELOW_COST);
        assertThat(rail(null, null, null, null, null, false).evaluate(null, usd("11.00"), usd("10.00")))
                .isEmpty();
    }

    @Test
    void noneNeverHits() {
        assertThat(Guardrail.none().evaluate(usd("100.00"), usd("0.01"), usd("50.00")))
                .containsExactly(GuardrailHit.BELOW_COST);
        assertThat(Guardrail.none().requireApproval()).isFalse();
    }

    @Test
    void nearestScopeWins() {
        Guardrail global = new Guardrail(GuardrailScope.GLOBAL, 0, null, null, BigDecimal.TEN, null, null, false);
        Guardrail category = new Guardrail(GuardrailScope.CATEGORY, 5, null, null, BigDecimal.ONE, null, null, false);
        Guardrail offer = new Guardrail(GuardrailScope.OFFER, 9, null, null, BigDecimal.TWO, null, null, true);
        List<Guardrail> all = List.of(global, category, offer);
        assertThat(Guardrail.nearest(all, 9, 5L)).isEqualTo(offer);
        assertThat(Guardrail.nearest(all, 8, 5L)).isEqualTo(category);
        assertThat(Guardrail.nearest(all, 8, null)).isEqualTo(global);
        assertThat(Guardrail.nearest(all, 8, 6L)).isEqualTo(global);
        assertThat(Guardrail.nearest(List.of(), 8, 6L)).isEqualTo(Guardrail.none());
    }
}
