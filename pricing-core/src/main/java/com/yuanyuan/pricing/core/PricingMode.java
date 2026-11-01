package com.yuanyuan.pricing.core;

/**
 * 计价模式（专题“价格与金额一致性”§4.1）。DISPLAY 详情页预估到手价、CART 购物车小计：只跑到券步骤，不算运费与税、不校验限购；
 * CONFIRM 结算页试算，无副作用；SUBMIT 代码与 CONFIRM 相同，另绕过价格本地缓存、遇阻断类警告即拒绝；RENEWAL 订阅续费（二期）。
 */
public enum PricingMode {
    DISPLAY,
    CART,
    CONFIRM,
    SUBMIT,
    RENEWAL;

    /** 是否计算拆单分组、运费、运费优惠与税（DISPLAY / CART 不算）。 */
    public boolean full() {
        return this != DISPLAY && this != CART;
    }
}
