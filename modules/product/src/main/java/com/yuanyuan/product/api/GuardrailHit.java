package com.yuanyuan.product.api;

/** 护栏命中项。BELOW_MIN / ABOVE_MAX 直接拒绝；其余需二次确认或审批。 */
public enum GuardrailHit {
    BELOW_MIN,
    ABOVE_MAX,
    DROP_OVER_LIMIT,
    RISE_OVER_LIMIT,
    BELOW_COST,
    MARGIN_TOO_LOW;

    /** 拦截类命中：价格不能保存。 */
    public boolean blocking() {
        return this == BELOW_MIN || this == ABOVE_MAX;
    }
}
