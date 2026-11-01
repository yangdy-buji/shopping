package com.yuanyuan.trade.api;

/** 销售属性（规格），如 Color = White；下单时快照到订单行。 */
public record SaleAttr(String name, String value) {}
