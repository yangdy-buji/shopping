package com.yuanyuan.common.site;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Currency;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** 站点币种（中国站设计 §5.1，变更 cn-#1）。 */
class SiteContextTest {

    @AfterEach
    void reset() {
        SiteContext.resetForTest();
    }

    @Test
    void defaultsToUsdUntilInitialized() {
        SiteContext.resetForTest();
        assertThat(SiteContext.initialized()).isFalse();
        assertThat(SiteContext.currency()).isEqualTo(Currency.getInstance("USD"));
        assertThat(SiteContext.currencyCode()).isEqualTo("USD");
    }

    @Test
    void initializedCurrencyIsUsed() {
        SiteContext.initialize(" CNY ");
        assertThat(SiteContext.initialized()).isTrue();
        assertThat(SiteContext.currency()).isEqualTo(Currency.getInstance("CNY"));
        assertThat(SiteContext.currencyCode()).isEqualTo("CNY");
    }

    @Test
    void sameValueTwiceIsFineButAnotherValueIsRefused() {
        SiteContext.initialize("USD");
        SiteContext.initialize("USD");
        assertThatThrownBy(() -> SiteContext.initialize("CNY"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("already initialized as USD");
    }

    @Test
    void unknownOrUnsupportedCurrenciesAreRejected() {
        assertThatThrownBy(() -> SiteContext.initialize("XYZ")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SiteContext.initialize("JPY"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("two decimal places");
        assertThat(SiteContext.initialized()).isFalse();
    }
}
