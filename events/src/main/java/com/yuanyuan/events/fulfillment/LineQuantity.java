package com.yuanyuan.events.fulfillment;

import com.yuanyuan.common.Quantity;

/**
 * 订单行与数量（履约事件共用）。
 */
public record LineQuantity(long itemId, Quantity quantity) {}
