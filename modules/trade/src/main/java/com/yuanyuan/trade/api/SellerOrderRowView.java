package com.yuanyuan.trade.api;

import com.yuanyuan.common.Money;
import java.time.Instant;

/**
 * 管理后台订单列表行（卖家视角与运营视角共用）。
 *
 * @param buyerMasked 掩码后的买家标识（如 j***@gmail.com），不返回明文
 * @param promisedShipBy 承诺发货时间（迭代 3 起有值）
 * @param bizCode 子单业务身份编码（平台 SPI 计划 A3）
 */
public record SellerOrderRowView(
        String orderNo,
        String parentOrderNo,
        OrderStatus status,
        String buyerMasked,
        int itemCount,
        Money payAmount,
        Instant createdAt,
        Instant paidAt,
        Instant promisedShipBy,
        String bizCode) {

    /** 追加业务身份前的构造器（bizCode 为空串；平台 SPI 计划 A3）。 */
    public SellerOrderRowView(
            String orderNo,
            String parentOrderNo,
            OrderStatus status,
            String buyerMasked,
            int itemCount,
            Money payAmount,
            Instant createdAt,
            Instant paidAt,
            Instant promisedShipBy) {
        this(orderNo, parentOrderNo, status, buyerMasked, itemCount, payAmount, createdAt, paidAt, promisedShipBy, "");
    }
}
