package com.yuanyuan.trade.application.pricing;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.fulfillment.api.FulfillmentApi.FreightQuote;
import com.yuanyuan.fulfillment.api.FulfillmentApi.UndeliverableReason;
import com.yuanyuan.pricing.core.PriceWarning;
import org.junit.jupiter.api.Test;

/**
 * 不可配送警告按履约给出的原因码与文案 key 构造（iteration-4 #272、#293）：英文与原先转述的履约自由文案一致，带 key 与参数；
 * 旧式只有英文的报价仍原样转述，无报价用 order 变体。
 */
class UndeliverableWarningTest {

    @Test
    void keyedWhenFulfillmentGivesAReasonCode() {
        FreightQuote region = FreightQuote.undeliverable(
                "Q", 1L, UndeliverableReason.REGION_RESTRICTED, UndeliverableReason.REGION_RESTRICTED.text("AE"));
        PriceWarning w = OrderPromotionStep.undeliverable(region, "seller:1");
        assertThat(w.code()).isEqualTo("UNDELIVERABLE");
        assertThat(w.blocking()).isTrue();
        assertThat(w.message()).isEqualTo("This item can't be shipped to AE.");
        assertThat(w.messageKey()).isEqualTo("price.warning.UNDELIVERABLE.region");
        assertThat(w.args()).containsExactly("AE");

        FreightQuote level = FreightQuote.undeliverable(
                "Q",
                1L,
                UndeliverableReason.SERVICE_LEVEL_UNAVAILABLE,
                UndeliverableReason.SERVICE_LEVEL_UNAVAILABLE.text("expedited"));
        assertThat(OrderPromotionStep.undeliverable(level, "seller:1").message())
                .isEqualTo("Shipping option expedited isn't available for this address.");
        FreightQuote none = FreightQuote.undeliverable(
                "Q", 1L, UndeliverableReason.NO_FREIGHT_TEMPLATE, UndeliverableReason.NO_FREIGHT_TEMPLATE.text(null));
        assertThat(OrderPromotionStep.undeliverable(none, "seller:1").message())
                .isEqualTo("Shipping is not configured for this seller.");
    }

    @Test
    void legacyTextIsRelayedAndMissingQuoteUsesTheOrderVariant() {
        PriceWarning legacy =
                OrderPromotionStep.undeliverable(new FreightQuote("Q", 1L, false, null, "Carrier text."), "seller:1");
        assertThat(legacy.message()).isEqualTo("Carrier text.");
        assertThat(legacy.messageKey()).isNull();
        PriceWarning missing = OrderPromotionStep.undeliverable(null, "seller:1");
        assertThat(missing.messageKey()).isEqualTo("price.warning.UNDELIVERABLE.order");
        assertThat(missing.message()).isEqualTo("This order can't be shipped to this address.");
    }
}
