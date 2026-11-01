package com.yuanyuan.product.domain.price;

/** 取价来源（写入订单行 price_source）。对外字符串见 {@link #code()}。 */
public enum PriceSource {
    REGULAR("LIST"),
    SALE("SALE"),
    /** 二期价格表。 */
    PRICE_LIST("PRICE_LIST");

    private final String code;

    PriceSource(String code) {
        this.code = code;
    }

    /** PriceQueryApi.EffectivePriceView.source 的取值（共享契约：LIST / SALE）。 */
    public String code() {
        return code;
    }
}
