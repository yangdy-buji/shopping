package com.yuanyuan.events.fulfillment;

import com.yuanyuan.common.Quantity;

/**
 * 拦截的行结果。
 *
 * @param reason 失败原因：OUTBOUND / NOT_FOUND
 */
public record InterceptLineOutcome(
        long itemId, Quantity requested, Quantity intercepted, boolean success, String reason) {}
