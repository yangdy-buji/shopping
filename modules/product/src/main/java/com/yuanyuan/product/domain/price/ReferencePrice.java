package com.yuanyuan.product.domain.price;

import com.yuanyuan.common.Money;

/**
 * 参考价（offer_reference_price，每晚由 price_daily 计算）。
 *
 * @param wasPrice 近 90 天生效 ≥ 28 天的最近一个非限时价；没有时为空
 * @param wasDays 该价格 90 天内的生效天数
 * @param saleDays90 近 90 天处于限时价的天数
 * @param wasEligible wasDays ≥ 28 且非“永久促销”（saleDays90 &gt; 45）
 */
public record ReferencePrice(Money wasPrice, int wasDays, int saleDays90, boolean wasEligible) {}
