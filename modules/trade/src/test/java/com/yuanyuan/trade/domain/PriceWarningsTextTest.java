package com.yuanyuan.trade.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.common.Quantity;
import com.yuanyuan.pricing.core.PriceWarning;
import com.yuanyuan.trade.infrastructure.TradeJson;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * 计价警告改为 key + 参数后（提示文案 I18N #233），英文兜底文案与迁移前的字面量逐字一致；Redis 里旧的结算结果（只有 message）仍可读。
 */
class PriceWarningsTextTest {

    @Test
    void englishTextIsUnchangedAfterMovingToResourceKeys() {
        assertText(PriceWarnings.of(PriceWarnings.OFFER_UNAVAILABLE, "L"), "This item is no longer available.");
        assertText(
                PriceWarnings.variant(PriceWarnings.OFFER_UNAVAILABLE, "L", PriceWarnings.V_NO_PRICE),
                "This item has no price right now.");
        assertText(PriceWarnings.of(PriceWarnings.GIFT_ONLY, "L"), "This item is only available as a gift.");
        assertText(PriceWarnings.of(PriceWarnings.SALE_MODE_UNSUPPORTED, "L"), "Pre-orders aren't supported yet.");
        assertText(PriceWarnings.of(PriceWarnings.SHIP_RESTRICTED, "L"), "This item can't be shipped to this address.");
        assertText(
                PriceWarnings.variant(PriceWarnings.SHIP_RESTRICTED, "L", PriceWarnings.V_MILITARY),
                "We can't ship to APO/FPO addresses yet.");
        assertText(PriceWarnings.of(PriceWarnings.OUT_OF_STOCK, "L"), "This item is out of stock.");
        assertText(
                PriceWarnings.variant(PriceWarnings.OUT_OF_STOCK, "L", PriceWarnings.V_LIMITED, Quantity.of(1500)),
                "Only 1500 left in stock.");
        assertText(
                PriceWarnings.variant(
                        PriceWarnings.LIMIT_EXCEEDED, "L", PriceWarnings.V_PER_ORDER, Quantity.of(2), Quantity.of(1)),
                "Limit 2 per order. You can buy 1 more.");
        assertText(
                PriceWarnings.variant(
                        PriceWarnings.LIMIT_EXCEEDED,
                        "L",
                        PriceWarnings.V_PER_CUSTOMER,
                        Quantity.of(3),
                        Quantity.of(0)),
                "Limit 3 per customer. You can buy 0 more.");
        assertText(PriceWarnings.of(PriceWarnings.GIFT_UNAVAILABLE, "L"), "The free gift is no longer available.");
        assertText(PriceWarnings.of(PriceWarnings.UNDELIVERABLE, "L"), "This item can't be delivered to this address.");
        assertText(
                PriceWarnings.variant(PriceWarnings.UNDELIVERABLE, "seller:1", PriceWarnings.V_ORDER),
                "This order can't be shipped to this address.");
        assertText(
                PriceWarnings.of(PriceWarnings.TAX_ESTIMATED, null),
                "Sales tax is estimated and may be finalized after payment.");
        assertText(PriceWarnings.of(PriceWarnings.ADDRESS_REQUIRED, null), "Please add a shipping address.");
        assertText(
                PriceWarnings.keyed(PriceWarnings.RISK_BLOCKED, null, null, true),
                "We can't complete this request. Please contact support.");
        assertText(
                PriceWarnings.keyed(PriceWarnings.RISK_CHALLENGE, null, null, true),
                "Too many attempts. Please try again later.");
    }

    @Test
    void keysArgsAndBlockingAreCarried() {
        PriceWarning w = PriceWarnings.variant(
                PriceWarnings.LIMIT_EXCEEDED, "L", PriceWarnings.V_PER_ORDER, Quantity.of(2), Quantity.of(1));
        assertThat(w.messageKey()).isEqualTo("price.warning.LIMIT_EXCEEDED.perOrder");
        assertThat(w.args()).containsExactly("2", "1");
        assertThat(w.blocking()).isTrue();
        assertThat(PriceWarnings.keyed(PriceWarnings.RISK_BLOCKED, null, null, true)
                        .blocking())
                .isTrue();
        PriceWarning literal = PriceWarnings.literal(PriceWarnings.UNDELIVERABLE, "seller:1", "Carrier says no.");
        assertThat(literal.messageKey()).isNull();
        assertThat(literal.message()).isEqualTo("Carrier says no.");
        assertThat(literal.blocking()).isTrue();
    }

    @Test
    void cachedResultsRoundTripAndOldEntriesWithoutKeyStillRead() {
        PriceWarning w =
                PriceWarnings.variant(PriceWarnings.OUT_OF_STOCK, "L", PriceWarnings.V_LIMITED, Quantity.of(5));
        assertThat(TradeJson.read(TradeJson.write(w), PriceWarning.class)).isEqualTo(w);

        // 迁移前写入 Redis 的结算结果：只有 code / lineKey / message / blocking
        PriceWarning old = TradeJson.read(
                "{\"code\":\"OUT_OF_STOCK\",\"lineKey\":\"L\",\"message\":\"Only 5 left in stock.\",\"blocking\":false}",
                PriceWarning.class);
        assertThat(old.message()).isEqualTo("Only 5 left in stock.");
        assertThat(old.messageKey()).isNull();
        assertThat(old.args()).isEmpty();
        assertThat(TradeJson.read(TradeJson.write(List.of(old)), PriceWarning[].class))
                .containsExactly(old);
    }

    private static void assertText(PriceWarning w, String expected) {
        assertThat(w.message()).as(w.messageKey()).isEqualTo(expected);
        assertThat(w.messageKey()).startsWith("price.warning." + w.code());
    }
}
