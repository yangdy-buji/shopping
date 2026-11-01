package com.yuanyuan.events.aftersale;

import com.yuanyuan.common.Quantity;

/**
 * 补发行。
 */
public record ReshipLineBrief(long itemId, long offerId, long productId, Quantity quantity) {}
