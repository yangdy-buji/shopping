package com.yuanyuan.events.trade;

import com.yuanyuan.common.Money;

/**
 * 改地址的子单费用差额（负数 = 减少）。
 */
public record OrderFeeDiffBrief(String orderNo, Money freightDiff, Money taxDiff) {}
