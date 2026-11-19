package com.yuanyuan.analytics.domain;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 漏斗事件字典（引流页「交易漏斗分析」事件表；平台 SPI 计划 K2 步骤 2；事件字典 {@code docs/analytics/events.md}）：事件名、产生方与属性白名单
 * （键 → 值类型）。属性值只允许数字、布尔、枚举、内部 id、州码与哈希；不在白名单的键、类型不符或疑似个人信息的值一律丢弃（{@link EventPropertyGuard}）。
 *
 * <p>前端三个浏览事件在买家站（{@code frontend/buyer-web/src/lib/posthog.ts}）直接发给分析服务，这里登记是为了字典与契约测试完整；服务端只接受
 * {@link Source#SERVER} 的事件。
 */
public final class FunnelEvents {

    public static final String SESSION_STARTED = "session_started";
    public static final String PRODUCT_VIEWED = "product_viewed";
    public static final String OUT_OF_STOCK_VIEWED = "out_of_stock_viewed";
    public static final String CART_ITEM_ADDED = "cart_item_added";
    public static final String CHECKOUT_STARTED = "checkout_started";
    public static final String SHIPPING_INFO_ADDED = "shipping_info_added";
    public static final String ORDER_SUBMITTED = "order_submitted";
    public static final String ORDER_PAID = "order_paid";
    public static final String ORDER_SHIPPED = "order_shipped";
    public static final String ORDER_DELIVERED = "order_delivered";
    public static final String CHECKOUT_ERROR = "checkout_error";
    public static final String PAYMENT_FAILED = "payment_failed";
    public static final String SEARCH_NO_RESULT = "search_no_result";

    /** 漏斗 8 步（后台「流量分析」漏斗卡片的步骤；第 8 步取发货）。 */
    public static final List<String> FUNNEL_STEPS = List.of(
            SESSION_STARTED,
            PRODUCT_VIEWED,
            CART_ITEM_ADDED,
            CHECKOUT_STARTED,
            SHIPPING_INFO_ADDED,
            ORDER_SUBMITTED,
            ORDER_PAID,
            ORDER_SHIPPED);

    /** 属性值类型。 */
    public enum Type {
        /** 有限数字（金额按元、数量、小时数）。 */
        NUMBER,
        BOOL,
        /** 内部 id：字母数字、下划线、连字符，1–40 位。 */
        ID,
        /** 美国州码（两个大写字母）。 */
        STATE,
        /** 小写标识：字母数字、点、下划线、连字符，1–64 位（来源、UTM 取值）。 */
        TOKEN,
        /** 错误码：大写字母数字与下划线，1–64 位。 */
        CODE,
        /** SHA-256 十六进制。 */
        HASH,
        /** 有限取值（见 {@link Prop#values()}）。 */
        ENUM
    }

    public enum Source {
        BROWSER,
        SERVER
    }

    public record Prop(Type type, Set<String> values) {
        static Prop of(Type t) {
            return new Prop(t, Set.of());
        }

        static Prop oneOf(String... values) {
            return new Prop(Type.ENUM, Set.of(values));
        }
    }

    public record Definition(String name, Source source, Map<String, Prop> props) {}

    public static final Set<String> PAYMENT_METHODS = Set.of("card", "paypal", "wallet", "bank", "none", "unknown");

    private static final Map<String, Definition> ALL = build();

    private FunnelEvents() {}

    public static Map<String, Definition> all() {
        return ALL;
    }

    public static Definition get(String name) {
        return ALL.get(name);
    }

    public static boolean isServerEvent(String name) {
        Definition d = ALL.get(name);
        return d != null && d.source() == Source.SERVER;
    }

    private static Map<String, Definition> build() {
        Map<String, Definition> m = new LinkedHashMap<>();
        Prop token = Prop.of(Type.TOKEN);
        Prop num = Prop.of(Type.NUMBER);
        Prop id = Prop.of(Type.ID);
        def(
                m,
                SESSION_STARTED,
                Source.BROWSER,
                ordered(
                        "landing_type", Prop.oneOf("home", "product", "category", "campaign", "search", "other"),
                        "utm_source", token,
                        "utm_medium", token,
                        "utm_campaign", token,
                        "utm_content", token,
                        "source_class", Prop.oneOf("organic", "social", "referral", "direct", "campaign"),
                        "is_returning", Prop.of(Type.BOOL)));
        def(
                m,
                PRODUCT_VIEWED,
                Source.BROWSER,
                ordered(
                        "product_id", id,
                        "category_id", id,
                        "price", num,
                        "in_stock", Prop.of(Type.BOOL),
                        "fulfillment_type", token));
        def(m, OUT_OF_STOCK_VIEWED, Source.BROWSER, ordered("product_id", id));
        def(
                m,
                CART_ITEM_ADDED,
                Source.SERVER,
                ordered("offer_id", id, "product_id", id, "quantity", num, "cart_amount", num));
        def(
                m,
                CHECKOUT_STARTED,
                Source.SERVER,
                ordered("item_count", num, "amount", num, "logged_in", Prop.of(Type.BOOL)));
        def(m, SHIPPING_INFO_ADDED, Source.SERVER, ordered("state", Prop.of(Type.STATE), "freight", num, "tax", num));
        def(
                m,
                ORDER_SUBMITTED,
                Source.SERVER,
                ordered("payment_method", new Prop(Type.ENUM, PAYMENT_METHODS), "amount", num, "discount", num));
        def(m, ORDER_PAID, Source.SERVER, ordered("order_no", id, "pay_amount", num, "attributed_source", token));
        def(m, ORDER_SHIPPED, Source.SERVER, ordered("hours_since_paid", num));
        def(m, ORDER_DELIVERED, Source.SERVER, ordered("hours_since_paid", num));
        def(m, CHECKOUT_ERROR, Source.SERVER, ordered("error_code", Prop.of(Type.CODE)));
        def(m, PAYMENT_FAILED, Source.SERVER, ordered("error_code", Prop.of(Type.CODE)));
        def(m, SEARCH_NO_RESULT, Source.SERVER, ordered("term_hash", Prop.of(Type.HASH)));
        return java.util.Collections.unmodifiableMap(m);
    }

    private static void def(Map<String, Definition> m, String name, Source s, Map<String, Prop> props) {
        m.put(name, new Definition(name, s, java.util.Collections.unmodifiableMap(props)));
    }

    private static Map<String, Prop> ordered(Object... kv) {
        Map<String, Prop> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], (Prop) kv[i + 1]);
        }
        return m;
    }
}
