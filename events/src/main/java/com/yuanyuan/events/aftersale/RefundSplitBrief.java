package com.yuanyuan.events.aftersale;

import com.yuanyuan.common.Money;

/**
 * 退款拆分（与 order_amount_detail 同号，优惠为负）；同一行各组件之和 = 该行退款金额。sourceId 为字符串（同 ComponentBalance，变更 #25）。
 *
 * @param itemId 子单级（运费、运费税）为 0
 * @param component AmountComponent 名称
 */
public record RefundSplitBrief(long itemId, String component, String sourceId, String bearer, Money amount) {}
