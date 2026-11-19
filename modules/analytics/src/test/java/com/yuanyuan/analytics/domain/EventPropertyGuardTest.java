package com.yuanyuan.analytics.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class EventPropertyGuardTest {

    @Test
    void unknownEventIsRejected() {
        assertThat(EventPropertyGuard.clean("page_left", Map.of("x", 1)).accepted())
                .isFalse();
    }

    @Test
    void valuesAreCoercedByType() {
        Map<String, Object> raw = new LinkedHashMap<>();
        raw.put("state", "tx");
        raw.put("freight", 5);
        raw.put("tax", "3.20");
        EventPropertyGuard.Result r = EventPropertyGuard.clean("shipping_info_added", raw);
        assertThat(r.properties()).containsEntry("state", "TX").containsEntry("freight", new BigDecimal("5"));
        assertThat(r.properties()).doesNotContainKey("tax");
        assertThat(r.dropped()).isEqualTo(1);
    }

    @Test
    void streetAddressAndCardNumbersAreTreatedAsPersonalData() {
        assertThat(EventPropertyGuard.looksLikePii("1 Main St")).isTrue();
        assertThat(EventPropertyGuard.looksLikePii("4242 4242 4242 4242")).isTrue();
        assertThat(EventPropertyGuard.looksLikePii("pinterest")).isFalse();
    }

    @Test
    void longSnowflakeIdsAndOrderNumbersSurviveButPhoneShapedIdsDoNot() {
        Map<String, Object> raw = new LinkedHashMap<>();
        raw.put("order_no", "S211697292509690265753");
        raw.put("pay_amount", 1);
        assertThat(EventPropertyGuard.clean("order_paid", raw).properties()).containsKey("order_no");
        assertThat(EventPropertyGuard.clean("out_of_stock_viewed", Map.of("product_id", "4242424242424242424"))
                        .properties())
                .containsKey("product_id");
        EventPropertyGuard.Result phone =
                EventPropertyGuard.clean("out_of_stock_viewed", Map.of("product_id", "5125550100"));
        assertThat(phone.properties()).isEmpty();
        assertThat(phone.piiDropped()).isEqualTo(1);
    }

    @Test
    void enumsAndTokensAreNormalized() {
        EventPropertyGuard.Result r = EventPropertyGuard.clean(
                "order_submitted", Map.of("payment_method", "CARD", "amount", 10, "discount", 0));
        assertThat(r.properties()).containsEntry("payment_method", "card");
        assertThat(EventPropertyGuard.clean("order_submitted", Map.of("payment_method", "bitcoin"))
                        .properties())
                .isEmpty();
        assertThat(EventPropertyGuard.clean("checkout_error", Map.of("error_code", "TRADE_PRICE_CHANGED"))
                        .properties())
                .containsEntry("error_code", "TRADE_PRICE_CHANGED");
        assertThat(EventPropertyGuard.clean("search_no_result", Map.of("term_hash", "not-a-hash"))
                        .properties())
                .isEmpty();
    }
}
