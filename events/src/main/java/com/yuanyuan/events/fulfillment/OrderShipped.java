package com.yuanyuan.events.fulfillment;

import com.yuanyuan.common.DomainEvent;
import java.time.Instant;
import java.util.List;

/**
 * 子单发货：全部发货单处于 SHIPPED / DELIVERED / INTERCEPTED / CANCELLED 且至少一张已发出时发出（allShipped = true）；拦截或取消后重算，满足即补发。
 * 订阅：trade（WAIT_SHIP → SHIPPED，平台配送设 auto_complete_at）、settlement（默认发货时自营收入由合同负债转入，用户决定 #2）、aftersale（撤销迟发免审资格）、notification。bizNo = orderNo。
 *
 * @param deliveryBy PLATFORM / SELLER（DeliveryBy 不在 shop-common，用字符串）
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
        String deliveryBy)
        implements DomainEvent {}
