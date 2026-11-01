package com.yuanyuan.events.trade;

import com.yuanyuan.common.Money;

/**
 * 订单调整退款的组件拆分（一期只有 FREIGHT / SHIPPING_PROMO / TAX）。
 */
public record AdjustmentSplit(String component, String sourceId, String bearer, Money amount) {}
