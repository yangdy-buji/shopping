package com.yuanyuan.product.domain.price;

/** 划线价类型：前台标注 “Was” 或 “MSRP”；不展示划线价时为 NONE。对外字符串见 {@link #code()}。 */
public enum StrikeType {
    WAS("WAS_PRICE"),
    MSRP("MSRP"),
    NONE("NONE");

    private final String code;

    StrikeType(String code) {
        this.code = code;
    }

    /** PriceQueryApi.EffectivePriceView.strikeType 的取值（共享契约：WAS_PRICE / MSRP / NONE）。 */
    public String code() {
        return code;
    }
}
