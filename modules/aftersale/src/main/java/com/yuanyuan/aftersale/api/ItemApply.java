package com.yuanyuan.aftersale.api;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;

/**
 * 申请行：数量为 0 表示非按件的部分退款（协商补偿），amount 不超过行可退余额；amount 为空时取按件上限。
 */
public record ItemApply(long itemId, Quantity quantity, Money amount) {}
