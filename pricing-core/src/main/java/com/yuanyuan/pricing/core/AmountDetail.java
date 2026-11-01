package com.yuanyuan.pricing.core;

import com.yuanyuan.common.Money;

/**
 * 金额明细（落库为 order_amount_detail）：行级明细 lineKey 非空；子单级（FREIGHT、SHIPPING_PROMO、运费税、REGULATORY_FEE）lineKey 为空、groupKey 非空。
 * 金额带符号：优惠为负。
 *
 * @param bearer PLATFORM / SELLER，可空
 * @param sourceType 如 PROMOTION / COUPON / FREIGHT_TEMPLATE / TAX_CALCULATION
 * @param sourceId 活动 ID、券 ID、税务计算 ID；无来源为空串
 * @param purpose 仅 COUPON：MARKETING / COMPENSATION
 */
public record AmountDetail(
        String lineKey,
        String groupKey,
        AmountComponent component,
        Money amount,
        String bearer,
        String sourceType,
        String sourceId,
        String purpose) {}
