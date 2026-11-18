package com.yuanyuan.spi.supply;

import com.yuanyuan.common.Money;
import java.util.Map;

/**
 * 一种物流方式的报价。
 *
 * @param optionCode 物流方式代码（下单时作为 {@link PurchaseOrderRequest#preferredShippingOption()}）
 * @param name 名称
 * @param cost 运费
 * @param minDays 最快天数
 * @param maxDays 最慢天数
 * @param attributes 供应商专属字段
 */
public record ShippingQuote(
        String optionCode, String name, Money cost, int minDays, int maxDays, Map<String, String> attributes) {

    public ShippingQuote {
        Models.text(optionCode, "quote.optionCode");
        name = Models.orEmpty(name);
        Models.required(cost, "quote.cost");
        if (minDays < 0 || maxDays < minDays) {
            throw Models.invalid("quote days must satisfy 0 <= minDays <= maxDays");
        }
        attributes = Models.attrs(attributes);
    }
}
