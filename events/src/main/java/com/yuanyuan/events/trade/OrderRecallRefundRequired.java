package com.yuanyuan.events.trade;

import com.yuanyuan.common.DomainEvent;
import java.time.Instant;
import java.util.List;

/**
 * 商品召回或封禁涉及的已付款子单（bizNo = orderNo）：售后对其中未出库的行建 initiator = SYSTEM 的 REFUND_ONLY_UNSHIPPED 并走拦截；
 * 召回（recallNo 非空）时已出库的行开放召回类售后资格（免退货，按补救方式），通知模块据此发 PRODUCT_RECALL（变更 iteration-5 #66）。
 *
 * @param itemIds 子单内涉及的订单行（召回时含已出库与未出库）
 * @param reason PRODUCT_RECALL / PRODUCT_BLOCKED
 * @param recallNo 召回单号；单纯封禁为空
 * @param remedy 召回补救方式 REFUND / REPLACE / REPAIR；单纯封禁为空
 * @param recallTitle 召回公告标题（买家可见，英文）；单纯封禁为空
 */
public record OrderRecallRefundRequired(
        String eventId,
        String bizNo,
        Instant occurredAt,
        long userId,
        long sellerId,
        List<Long> offerIds,
        List<Long> itemIds,
        String reason,
        String recallNo,
        String remedy,
        String recallTitle)
        implements DomainEvent {

    /** 迭代 4 的负载（无召回信息），前向兼容保留。 */
    public OrderRecallRefundRequired(
            String eventId,
            String bizNo,
            Instant occurredAt,
            long userId,
            long sellerId,
            List<Long> offerIds,
            List<Long> itemIds,
            String reason) {
        this(eventId, bizNo, occurredAt, userId, sellerId, offerIds, itemIds, reason, null, null, null);
    }
}
