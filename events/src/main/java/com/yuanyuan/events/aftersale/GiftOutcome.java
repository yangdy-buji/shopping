package com.yuanyuan.events.aftersale;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;

/**
 * 赠品处理结果。
 *
 * @param result RETURNED / DEDUCTED
 */
public record GiftOutcome(long giftItemId, long offerId, Quantity quantity, String result, Money deducted) {}
