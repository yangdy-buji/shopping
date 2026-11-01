package com.yuanyuan.promotion.api;

/** 试算模式：DISPLAY 单件预估；CART 购物车（不算运费优惠）；CONFIRM / SUBMIT 完整计算。各模式都不锁定。 */
public enum QuoteMode {
    DISPLAY,
    CART,
    CONFIRM,
    SUBMIT
}
