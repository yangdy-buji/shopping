package com.yuanyuan.aftersale.api;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.pricing.core.ItemType;
import java.util.List;

/**
 * 售后行：maxRefundable 为申请时按件上限快照。
 */
public record AftersaleItemView(
        long itemId,
        long offerId,
        String title,
        ItemType itemType,
        Long parentItemId,
        Quantity quantity,
        Money maxRefundable,
        Money applyAmount,
        Money approvedAmount,
        Money inspectedAmount,
        List<RefundSplit> splits,
        String image) {

    /** 旧签名：没有商品图（小程序审计 S2，cn-#58 追加）。 */
    public AftersaleItemView(
            long itemId,
            long offerId,
            String title,
            ItemType itemType,
            Long parentItemId,
            Quantity quantity,
            Money maxRefundable,
            Money applyAmount,
            Money approvedAmount,
            Money inspectedAmount,
            List<RefundSplit> splits) {
        this(
                itemId,
                offerId,
                title,
                itemType,
                parentItemId,
                quantity,
                maxRefundable,
                applyAmount,
                approvedAmount,
                inspectedAmount,
                splits,
                null);
    }
}
