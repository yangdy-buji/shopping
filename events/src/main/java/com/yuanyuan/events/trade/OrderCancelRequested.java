package com.yuanyuan.events.trade;

import com.yuanyuan.common.DomainEvent;
import java.time.Instant;
import java.util.List;

/**
 * 付款后取消请求（事件目录 trade-events）：冷静期内一键取消（BUYER_CANCEL_IN_COOLING，免审）、冷静期后申请取消（BUYER_CANCEL_REQUEST）、早期欺诈预警（EARLY_FRAUD_WARNING）、
 * 客服代取消（OPS_CANCEL）。售后建系统“仅退款（未发货）”，先拦截后退款。bizNo = orderNo。
 *
 * @param reason CancelRequestReason 名称
 * @param requestNo 幂等：同一子单同一请求号只建一张售后单
 * @param bizCode 子单的业务身份编码（trade_order.biz_code，如 self.vsmall.2c；平台 SPI 计划 A3）。A3 之前登记的事件反序列化为空串
 */
public record OrderCancelRequested(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String orderNo,
        String parentOrderNo,
        long userId,
        long sellerId,
        List<Long> itemIds,
        String reason,
        String requestNo,
        String bizCode)
        implements DomainEvent {

    /** 旧格式（A3 之前未带 bizCode）的事件反序列化时缺失的业务身份按空串处理，不抛异常（平台 SPI 计划“风险与应对”）。 */
    public OrderCancelRequested {
        bizCode = bizCode == null ? "" : bizCode;
    }

    /** A3 之前的签名（bizCode 为空串）：过渡用，只给其他模块的测试；交易模块发事件一律传真实业务身份。A7 删除。 */
    public OrderCancelRequested(
            String eventId,
            String bizNo,
            Instant occurredAt,
            String orderNo,
            String parentOrderNo,
            long userId,
            long sellerId,
            List<Long> itemIds,
            String reason,
            String requestNo) {
        this(eventId, bizNo, occurredAt, orderNo, parentOrderNo, userId, sellerId, itemIds, reason, requestNo, "");
    }
}
