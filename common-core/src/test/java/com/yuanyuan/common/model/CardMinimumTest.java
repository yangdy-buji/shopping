package com.yuanyuan.common.model;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.common.Money;
import java.util.Currency;
import org.junit.jupiter.api.Test;

/** 卡支付下限按金额自己的币种（中国站 cn-#29）：美元 0.50 照旧；表里没有的币种（人民币）不设下限。 */
class CardMinimumTest {

    static final Currency CNY = Currency.getInstance("CNY");

    @Test
    void usdKeepsTheFiftyCentMinimum() {
        assertThat(CardMinimum.below(Money.of("0.49", Money.USD))).isTrue();
        assertThat(CardMinimum.below(Money.of("0.50", Money.USD))).isFalse();
        assertThat(CardMinimum.below(Money.of("0.00", Money.USD))).isFalse();
        assertThat(CardMinimum.of(Money.USD)).contains(CardMinimum.USD);
    }

    @Test
    void currenciesWithoutAMinimumAreNeverBelow() {
        assertThat(CardMinimum.below(Money.of("0.01", CNY))).isFalse();
        assertThat(CardMinimum.of(CNY)).isEmpty();
        assertThat(CardMinimum.of(null)).isEmpty();
        assertThat(CardMinimum.below(null)).isFalse();
    }
}
