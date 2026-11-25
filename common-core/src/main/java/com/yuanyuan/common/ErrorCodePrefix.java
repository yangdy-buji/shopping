package com.yuanyuan.common;

import java.util.Arrays;
import java.util.Optional;

/**
 * 错误码前缀登记表（总纲 §11“错误”）。新增前缀须先改设计文档，再在这里登记。
 * 子前缀（CHECKOUT_ 属于 TRADE，AUTH_ / PRIVACY_ / RISK_ 属于 USER）与模块前缀同样登记。
 */
public enum ErrorCodePrefix {
    PRODUCT("PRODUCT_", "product"),
    PRICE("PRICE_", "product"),
    LISTING("LISTING_", "product"),
    /** 评价子域（迭代 5 切片 5B，变更 iteration-5 #32）。 */
    REVIEW("REVIEW_", "product"),
    INV("INV_", "inventory"),
    SEARCH("SEARCH_", "search"),
    CMS("CMS_", "search"),
    TRADE("TRADE_", "trade"),
    CHECKOUT("CHECKOUT_", "trade"),
    PROMO("PROMO_", "promotion"),
    AFTERSALE("AFTERSALE_", "aftersale"),
    PAY("PAY_", "payment"),
    SETTLE("SETTLE_", "settlement"),
    FUL("FUL_", "fulfillment"),
    USER("USER_", "user"),
    AUTH("AUTH_", "user"),
    PRIVACY("PRIVACY_", "user"),
    RISK("RISK_", "user"),
    MERCHANT("MERCHANT_", "merchant"),
    NOTIFY("NOTIFY_", "notification"),
    REPORT("REPORT_", "report"),
    CS("CS_", "cs"),
    B2B("B2B_", "b2b"),
    CHAT("CHAT_", "chat"),
    OPEN("OPEN_", "web-open"),
    CHANNEL("CHANNEL_", "channel"),
    CONFIG("CONFIG_", "config"),
    COMMON("COMMON_", "common");

    private final String prefix;
    private final String owner;

    ErrorCodePrefix(String prefix, String owner) {
        this.prefix = prefix;
        this.owner = owner;
    }

    public String prefix() {
        return prefix;
    }

    /** 归属的模块 id（与 Modulith 模块 id 一致；channel 为全部渠道模块共用）。 */
    public String owner() {
        return owner;
    }

    /** 按最长前缀匹配，找不到说明错误码未登记。 */
    public static Optional<ErrorCodePrefix> match(String code) {
        return Arrays.stream(values())
                .filter(p -> code.startsWith(p.prefix))
                .max((a, b) -> Integer.compare(a.prefix.length(), b.prefix.length()));
    }
}
