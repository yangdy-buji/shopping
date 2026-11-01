package com.yuanyuan.pricing.core;

/**
 * 订单行类型：赠品与服务行通过 parentLineKey / parentItemId 挂在主商品行下。设计放在 trade.api.model；计价行需要它而本库不能依赖交易模块，
 * 实现放在本库，交易 api 直接复用（迭代 2 设计变更 #10）。
 */
public enum ItemType {
    GOODS,
    GIFT,
    SERVICE
}
