package com.yuanyuan.common.model;

import java.util.Locale;
import java.util.Map;

/**
 * 支付方式与卡品牌的显示名（专有名词，不翻译；UAT E8，变更 iteration-5 #752）。邮件、订单详情、退款去向等服务端拼出的支付摘要统一用这里，
 * 不在模板或各模块里各写一套；买家站 lib/payment-methods.ts 的 BRANDS 与此同一张表。未登记的值按单词首字母大写兜底。
 */
public final class PaymentLabels {

    /** 支付方式（PaymentMethodType 名称）。 */
    private static final Map<String, String> METHODS = Map.of(
            "CARD", "Card",
            "PAYPAL", "PayPal",
            "APPLE_PAY", "Apple Pay",
            "GOOGLE_PAY", "Google Pay",
            "US_BANK_ACCOUNT", "Bank account",
            "LINK", "Link",
            // 零元单内部“无需支付”（券抵扣全部应付，没有渠道，变更 iteration-5 #781）
            "NONE", "No payment needed");

    /** 卡组织 / 钱包品牌（Stripe card.brand 与 PayPal 的取值，小写）。 */
    private static final Map<String, String> BRANDS = Map.ofEntries(
            Map.entry("visa", "Visa"),
            Map.entry("mastercard", "Mastercard"),
            Map.entry("amex", "American Express"),
            Map.entry("american_express", "American Express"),
            Map.entry("discover", "Discover"),
            Map.entry("diners", "Diners Club"),
            Map.entry("diners_club", "Diners Club"),
            Map.entry("jcb", "JCB"),
            Map.entry("unionpay", "UnionPay"),
            Map.entry("cartes_bancaires", "Cartes Bancaires"),
            Map.entry("eftpos_au", "eftpos Australia"),
            Map.entry("interac", "Interac"),
            Map.entry("paypal", "PayPal"),
            Map.entry("apple_pay", "Apple Pay"),
            Map.entry("google_pay", "Google Pay"),
            Map.entry("link", "Link"));

    private PaymentLabels() {}

    /** 支付方式显示名；空按 “Card”。 */
    public static String method(String method) {
        if (method == null || method.isBlank()) {
            return "Card";
        }
        String m = METHODS.get(method.trim().toUpperCase(Locale.ROOT));
        return m != null ? m : titleCase(method);
    }

    /** 卡品牌显示名；空或 unknown 按 “Card”。 */
    public static String brand(String brand) {
        if (brand == null || brand.isBlank() || "unknown".equalsIgnoreCase(brand.trim())) {
            return "Card";
        }
        String b = BRANDS.get(brand.trim().toLowerCase(Locale.ROOT).replace(' ', '_'));
        return b != null ? b : titleCase(brand);
    }

    /** PayPal（方式或品牌任一为 PayPal）：摘要只写 PayPal，不展示账户信息（邮箱属于个人信息）。 */
    public static boolean isPayPal(String method, String brand) {
        return "PAYPAL".equalsIgnoreCase(method == null ? "" : method.trim())
                || "paypal".equalsIgnoreCase(brand == null ? "" : brand.trim());
    }

    static String titleCase(String code) {
        StringBuilder out = new StringBuilder();
        for (String w : code.trim().replace('_', ' ').toLowerCase(Locale.ROOT).split(" ")) {
            if (!w.isEmpty()) {
                out.append(Character.toUpperCase(w.charAt(0)))
                        .append(w.substring(1))
                        .append(' ');
            }
        }
        return out.toString().trim();
    }
}
