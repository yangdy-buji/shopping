package com.yuanyuan.events.aftersale;

import com.yuanyuan.common.Money;

/**
 * 退款拆分（与 order_amount_detail 同号，优惠为负）；同一行各组件之和 = 该行退款金额。sourceId 为字符串（同 ComponentBalance，变更 #25）。
 *
 * @param itemId 子单级（运费、运费税）为 0
 * @param component AmountComponent 名称
 * @param purpose 券用途（COUPON：MARKETING / COMPENSATION）；切片 P 追加（变更 iteration-4 #360），旧事件与其余组件为空（按营销券处理）。
 *     结算据此把赔付券部分冲回 COMPENSATION_COUPON_LIABILITY，而不是冲减收入
 */
public record RefundSplitBrief(
        long itemId, String component, String sourceId, String bearer, Money amount, String purpose) {

    /** 迭代 3 的构造器（无券用途），保持源码兼容。 */
    public RefundSplitBrief(long itemId, String component, String sourceId, String bearer, Money amount) {
        this(itemId, component, sourceId, bearer, amount, null);
    }
}
