package com.yuanyuan.common.site;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Currency;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** 站点币种（中国站设计 §5.1，变更 cn-#1）与业务日时区（§5.2，cn-#2）。 */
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

    @Test
    void businessZoneDefaultsToLosAngeles() {
        assertThat(SiteContext.businessZone()).isEqualTo(ZoneId.of("America/Los_Angeles"));
    }

    @Test
    void chinaSiteBusinessDayFollowsBeijingTime() {
        SiteContext.initializeBusinessZone(" Asia/Shanghai ");
        assertThat(SiteContext.businessZone()).isEqualTo(ZoneId.of("Asia/Shanghai"));
        Instant t = Instant.parse("2026-12-01T16:00:00Z");
        assertThat(t.atZone(SiteContext.businessZone()).toLocalDate()).isEqualTo(LocalDate.of(2026, 12, 2));
        assertThat(LocalDate.of(2026, 12, 2)
                        .atStartOfDay(SiteContext.businessZone())
                        .toInstant())
                .isEqualTo(t);
    }

    @Test
    void businessZoneIsSetOnceAndValidated() {
        assertThatThrownBy(() -> SiteContext.initializeBusinessZone("Mars/Olympus"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("shop.site.business-zone");
        SiteContext.initializeBusinessZone("America/Los_Angeles");
        SiteContext.initializeBusinessZone("America/Los_Angeles");
        assertThatThrownBy(() -> SiteContext.initializeBusinessZone("Asia/Shanghai"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("already initialized as America/Los_Angeles");
    }

    @Test
    void countryDefaultsToUsAndIsSetOnceFromTheSupportedList() {
        assertThat(SiteContext.country()).isEqualTo("US");
        assertThat(SiteContext.chinaSite()).isFalse();
        assertThatThrownBy(() -> SiteContext.initializeCountry("JP"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("shop.site.country");
        SiteContext.initializeCountry(" cn ");
        assertThat(SiteContext.country()).isEqualTo("CN");
        assertThat(SiteContext.chinaSite()).isTrue();
        SiteContext.initializeCountry("CN");
        assertThatThrownBy(() -> SiteContext.initializeCountry("US"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("already initialized as CN");
    }
}
