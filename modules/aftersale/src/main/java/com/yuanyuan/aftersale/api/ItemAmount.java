package com.yuanyuan.aftersale.api;

import com.yuanyuan.common.Money;

/**
 * 审核时按行确定的同意金额（不超过按件上限与行可退余额）。
 */
public record ItemAmount(long itemId, Money amount) {}
