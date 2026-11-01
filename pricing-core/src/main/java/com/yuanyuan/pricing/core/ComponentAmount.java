package com.yuanyuan.pricing.core;

import com.yuanyuan.common.Money;

/** 退款拆分结果的一项：某组件本次退的金额（带符号，与 order_amount_detail 同号）。 */
public record ComponentAmount(AmountComponent component, String sourceId, String bearer, Money amount) {}
