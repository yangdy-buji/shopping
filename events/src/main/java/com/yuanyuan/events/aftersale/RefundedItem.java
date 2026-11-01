package com.yuanyuan.events.aftersale;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import java.util.List;

/**
 * 退款的订单行；GIFT 行 amount 为 0，退回的赠品 restock 按验收结果。
 *
 * @param itemType GOODS / GIFT / SERVICE
 */
public record RefundedItem(
        long itemId,
        long offerId,
        long productId,
        String itemType,
        Quantity quantity,
        Money amount,
        boolean restock,
        List<RefundSplitBrief> splits) {}
