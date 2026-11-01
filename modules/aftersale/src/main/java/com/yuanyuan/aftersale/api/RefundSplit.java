package com.yuanyuan.aftersale.api;

import com.yuanyuan.common.Money;
import com.yuanyuan.pricing.core.AmountComponent;

/**
 * 退款拆分：同一行各组件之和 = 该行同意金额；sourceId 为字符串（活动 / 券 ID，同 ComponentBalance；设计为 promotionId + couponId 两个 Long，变更 iteration-3 #25）。
 *
 * @param itemId 子单级（运费、运费税）为 0
 */
public record RefundSplit(long itemId, AmountComponent component, String sourceId, String bearer, Money amount) {}
