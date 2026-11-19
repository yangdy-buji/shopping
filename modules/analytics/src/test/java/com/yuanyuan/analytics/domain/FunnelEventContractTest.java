package com.yuanyuan.analytics.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * 漏斗事件契约（平台 SPI 计划 K2 验收）：事件名与属性键集合等于引流页「交易漏斗分析」事件表（表格抄成下面的期望常量；改设计表时同步改这里与
 * {@code docs/analytics/events.md}）；关键事件里没有姓名、邮箱、电话、地址类键；含个人信息的值被守卫丢弃。
 */
class FunnelEventContractTest {

    /** 引流页「交易漏斗分析」事件表 → 属性键（平台 SPI K2 卡步骤 2 的展开）。 */
    static final Map<String, Set<String>> DESIGN_TABLE = Map.ofEntries(
            Map.entry(
                    "session_started",
                    Set.of(
                            "landing_type",
                            "utm_source",
                            "utm_medium",
                            "utm_campaign",
                            "utm_content",
                            "source_class",
                            "is_returning")),
            Map.entry("product_viewed", Set.of("product_id", "category_id", "price", "in_stock", "fulfillment_type")),
            Map.entry("cart_item_added", Set.of("offer_id", "product_id", "quantity", "cart_amount")),
            Map.entry("checkout_started", Set.of("item_count", "amount", "logged_in")),
            Map.entry("shipping_info_added", Set.of("state", "freight", "tax")),
            Map.entry("order_submitted", Set.of("payment_method", "amount", "discount")),
            Map.entry("order_paid", Set.of("order_no", "pay_amount", "attributed_source")),
            Map.entry("order_shipped", Set.of("hours_since_paid")),
            Map.entry("order_delivered", Set.of("hours_since_paid")),
            Map.entry("checkout_error", Set.of("error_code")),
            Map.entry("payment_failed", Set.of("error_code")),
            Map.entry("search_no_result", Set.of("term_hash")),
            Map.entry("out_of_stock_viewed", Set.of("product_id")));

    static final Set<String> BROWSER = Set.of("session_started", "product_viewed", "out_of_stock_viewed");

    @Test
    void eventNamesAndPropertyKeysEqualTheDesignTable() {
        assertThat(FunnelEvents.all().keySet()).containsExactlyInAnyOrderElementsOf(DESIGN_TABLE.keySet());
        DESIGN_TABLE.forEach((name, keys) -> {
            assertThat(FunnelEvents.get(name).props().keySet()).as(name).containsExactlyInAnyOrderElementsOf(keys);
            assertThat(FunnelEvents.get(name).source())
                    .as(name)
                    .isEqualTo(BROWSER.contains(name) ? FunnelEvents.Source.BROWSER : FunnelEvents.Source.SERVER);
        });
    }

    @Test
    void funnelStepsFollowTheDesignOrder() {
        assertThat(FunnelEvents.FUNNEL_STEPS)
                .containsExactly(
                        "session_started",
                        "product_viewed",
                        "cart_item_added",
                        "checkout_started",
                        "shipping_info_added",
                        "order_submitted",
                        "order_paid",
                        "order_shipped");
    }

    @Test
    void noPersonalDataKeysInAnyEvent() {
        List<String> forbidden =
                List.of("email", "name", "phone", "address", "street", "line1", "line2", "city", "zip");
        FunnelEvents.all()
                .values()
                .forEach(d -> d.props()
                        .keySet()
                        .forEach(k -> assertThat(forbidden)
                                .as(d.name() + "." + k)
                                .noneMatch(f -> k.equals(f)
                                        || k.startsWith("address")
                                        || k.contains("email")
                                        || k.contains("phone"))));
        assertThat(FunnelEvents.get("order_paid").props().keySet())
                .doesNotContain("email", "name", "phone", "zip")
                .noneMatch(k -> k.startsWith("address"));
    }

    @Test
    void personalDataValuesAreDropped() {
        Map<String, Object> raw = new LinkedHashMap<>();
        raw.put("order_no", "jane.doe@example.com");
        raw.put("attributed_source", "call 512-555-0100");
        raw.put("pay_amount", new BigDecimal("40.00"));
        raw.put("email", "jane.doe@example.com");
        EventPropertyGuard.Result r = EventPropertyGuard.clean("order_paid", raw);
        assertThat(r.accepted()).isTrue();
        assertThat(r.properties()).containsOnlyKeys("pay_amount");
        assertThat(r.piiDropped()).isEqualTo(2);
        assertThat(r.dropped()).isEqualTo(3);
    }
}
