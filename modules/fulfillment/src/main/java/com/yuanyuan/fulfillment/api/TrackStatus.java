package com.yuanyuan.fulfillment.api;

/** 7 个标准轨迹状态（履约 api 自有一份，不引用 channel-logistics：交易、售后、客服与 web 模块不得依赖渠道模块）。 */
public enum TrackStatus {
    PRE_TRANSIT,
    PICKED_UP,
    IN_TRANSIT,
    OUT_FOR_DELIVERY,
    DELIVERED,
    EXCEPTION,
    RETURN_TO_SENDER
}
