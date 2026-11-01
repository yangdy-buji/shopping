package com.yuanyuan.promotion.api;

import com.yuanyuan.common.Money;
import java.util.Set;

/**
 * 满额包邮：按卖家累计参与金额判断门槛；shippingMethods 为空表示不限配送方式。
 */
public record FreeShippingRule(Money threshold, Set<String> shippingMethods) {}
