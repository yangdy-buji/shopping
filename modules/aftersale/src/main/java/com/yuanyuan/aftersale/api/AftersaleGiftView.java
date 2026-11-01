package com.yuanyuan.aftersale.api;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;

/**
 * 须退回的赠品与处理结果。
 */
public record AftersaleGiftView(
        long giftItemId,
        long offerId,
        String title,
        Quantity quantity,
        Money deductValue,
        GiftHandling handling,
        GiftResult result) {}
