package com.yuanyuan.pricing.core;

import com.yuanyuan.common.Money;

/**
 * 一行某个组件的原值、已退与余额（交易 RefundableView 提供；专题“价格与金额一致性”§6.1）。
 *
 * @param sourceId 活动 ID、券 ID，与 order_amount_detail.source_id 对应；无来源为空串（设计为 Long，表结构为 VARCHAR，取字符串，变更 #11）
 * @param bearer PLATFORM / SELLER，可空
 * @param purpose 券用途（COUPON 组件：MARKETING / COMPENSATION），取自 order_amount_detail.purpose；其余组件与旧数据为空
 */
public record ComponentBalance(
        AmountComponent component, String sourceId, String bearer, Money original, Money refunded, String purpose) {

    /** 无券用途的构造器（purpose = null，按营销券处理），保持源码兼容（切片 P A19，变更 iteration-4 #360）。 */
    public ComponentBalance(AmountComponent component, String sourceId, String bearer, Money original, Money refunded) {
        this(component, sourceId, bearer, original, refunded, null);
    }

    public Money balance() {
        return original.minus(refunded);
    }
}
