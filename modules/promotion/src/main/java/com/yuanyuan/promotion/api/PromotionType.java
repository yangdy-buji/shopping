package com.yuanyuan.promotion.api;

/** 活动类型：满减、满额包邮、买赠（设计在 promotion.domain，运营接口与事件引用故放 api）。 */
public enum PromotionType {
    ORDER_THRESHOLD,
    FREE_SHIPPING,
    GIFT
}
