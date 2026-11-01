package com.yuanyuan.pricing.core;

/**
 * 计价警告：限购超限、超配送范围、商品下架、价格变化等。blocking 的警告在 SUBMIT 时拒绝下单（TRADE_SUBMIT_BLOCKED）。
 *
 * <p>code 取值（交易“计价流水线”）：OFFER_UNAVAILABLE、GIFT_ONLY、SALE_MODE_UNSUPPORTED、SHIP_RESTRICTED、LIMIT_EXCEEDED、UNDELIVERABLE、
 * GIFT_UNAVAILABLE、SERVICE_NOT_AVAILABLE、SLOT_REQUIRED、SLOT_TAKEN、TAX_ESTIMATED；是否阻断以警告码表为准（交易实现）。
 *
 * @param lineKey 行级警告的行键；卖家级为 "seller:{sellerId}"，分组级为 "group:{groupKey}"
 */
public record PriceWarning(String code, String lineKey, String message, boolean blocking) {}
