package com.yuanyuan.product.domain.price;

import com.yuanyuan.product.api.PriceType;

/**
 * 对外字符串的唯一映射处：共享契约（PriceQueryApi、PriceChanged）中标准售价记作 LIST，其余与 price_type 相同。
 * 取价来源与划线类型见 {@link PriceSource#code()}、{@link StrikeType#code()}。
 */
public final class PriceCodes {

    private PriceCodes() {}

    /** PriceChanged.priceType：LIST / SALE / MSRP / COST。 */
    public static String eventType(PriceType type) {
        return type == PriceType.REGULAR ? "LIST" : type.name();
    }
}
