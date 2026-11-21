package com.yuanyuan.product.application.offer;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.common.Money;
import org.junit.jupiter.api.Test;

/** 成本暂停工单里的建议售价（平台 SPI S10，platform-spi #317）：保持原加价倍数，向上取到 .99，不低于现价。 */
class SupplierOfferSyncListenerTest {

    @Test
    void suggestedPriceKeepsMarkupAndRoundsUpToNinetyNine() {
        assertThat(SupplierOfferSyncListener.suggested(Money.usd("39.00"), Money.usd("3.00"), Money.usd("3.60")))
                .isEqualTo(Money.usd("46.99"));
        assertThat(SupplierOfferSyncListener.suggested(Money.usd("9.99"), Money.usd("2.00"), Money.usd("2.40")))
                .isEqualTo(Money.usd("11.99"));
        // 正好落在整数：取下一个 .99
        assertThat(SupplierOfferSyncListener.suggested(Money.usd("10.00"), Money.usd("2.00"), Money.usd("2.40")))
                .isEqualTo(Money.usd("12.99"));
        // 成本下降：不低于现价
        assertThat(SupplierOfferSyncListener.suggested(Money.usd("19.99"), Money.usd("5.00"), Money.usd("4.00")))
                .isEqualTo(Money.usd("19.99"));
    }

    @Test
    void missingInputsGiveNoSuggestion() {
        assertThat(SupplierOfferSyncListener.suggested(null, Money.usd("3.00"), Money.usd("3.60")))
                .isNull();
        assertThat(SupplierOfferSyncListener.suggested(Money.usd("39.00"), null, Money.usd("3.60")))
                .isNull();
        assertThat(SupplierOfferSyncListener.suggested(Money.usd("39.00"), Money.usd("0.00"), Money.usd("3.60")))
                .isNull();
    }
}
