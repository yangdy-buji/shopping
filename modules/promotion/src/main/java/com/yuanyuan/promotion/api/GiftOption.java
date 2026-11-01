package com.yuanyuan.promotion.api;

import com.yuanyuan.common.Quantity;

/**
 * 赠品池的一项；offer 可为 gift_only（仅作赠品、不单卖）。
 */
public record GiftOption(Long offerId, Quantity qtyPerSet) {}
