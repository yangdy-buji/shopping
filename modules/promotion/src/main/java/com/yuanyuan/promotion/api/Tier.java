package com.yuanyuan.promotion.api;

import com.yuanyuan.common.Money;

/**
 * 满减阶梯：满 threshold 减 discount。
 */
public record Tier(Money threshold, Money discount) {}
