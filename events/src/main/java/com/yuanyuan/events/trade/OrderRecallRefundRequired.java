package com.yuanyuan.events.trade;

import com.yuanyuan.common.BizCoded;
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
        String recallTitle,
        String bizCode)
        implements DomainEvent, BizCoded {
    /** 业务身份为该子单的 biz_code（平台 SPI A9，platform-spi #71）；紧凑构造器把 null（A9 之前登记的旧事件）归一为空串。 */
    public OrderRecallRefundRequired {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
