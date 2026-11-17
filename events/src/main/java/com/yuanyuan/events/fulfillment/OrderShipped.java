package com.yuanyuan.events.fulfillment;

import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.model.DeliveryBy;
import java.time.Instant;
import java.util.List;

/**
 * 子单发货：全部发货单处于 SHIPPED / DELIVERED / INTERCEPTED / CANCELLED 且至少一张已发出时发出（allShipped = true）；拦截或取消后重算，满足即补发。
 * 订阅：trade（WAIT_SHIP → SHIPPED，平台配送设 auto_complete_at）、settlement（默认发货时自营收入由合同负债转入，用户决定 #2）、aftersale（撤销迟发免审资格）、notification。bizNo = orderNo。
 *
 * @param deliveryBy 配送方
 */
public record OrderShipped(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String orderNo,
        String parentOrderNo,
        long buyerId,
        long sellerId,
        List<String> deliveryNos,
        Instant shippedAt,
        boolean allShipped,
        DeliveryBy deliveryBy,
        String bizCode)
        implements DomainEvent {
    /** 业务身份缺失（A5 之前登记的旧格式事件反序列化得到 null）归一为空串，不抛异常（平台 SPI 计划“风险与应对”）。 */
    public OrderShipped {
        bizCode = bizCode == null ? "" : bizCode;
    }

    /** A5 之前的签名（bizCode 为空串）：过渡用，只给其他模块的测试；本模块发事件一律传单据上的业务身份。A7 删除。 */
    public OrderShipped(
            String eventId,
            String bizNo,
            Instant occurredAt,
            String orderNo,
            String parentOrderNo,
            long buyerId,
            long sellerId,
            List<String> deliveryNos,
            Instant shippedAt,
            boolean allShipped,
            DeliveryBy deliveryBy) {
        this(
                eventId,
                bizNo,
                occurredAt,
                orderNo,
                parentOrderNo,
                buyerId,
                sellerId,
                deliveryNos,
                shippedAt,
                allShipped,
                deliveryBy,
                "");
    }
}
