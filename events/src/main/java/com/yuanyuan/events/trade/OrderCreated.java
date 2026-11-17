package com.yuanyuan.events.trade;

import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * 落单事务提交后发出（trade-events）。订阅：promotion、report；交易自身（删除本次结算的购物车行）；二期拆分后 inventory 核对锁定。bizNo = parentOrderNo。
 *
 * @param source CART / BUY_NOW / RENEWAL
 * @param discounts 营销据此核对锁券
 * @param parentExtAttrs 父单参数快照（一期为空）
 * @param orderExtAttrs orderNo → 子单参数快照（一期为空）
 * @param bizCode 父单内各子单业务身份的最近公共祖先（各子单相同时即为该身份；子单的身份见 OrderPaid 等子单级事件，平台 SPI 计划 A3，变更 platform-spi #11）
 */
public record OrderCreated(
        String eventId,
        String bizNo,
        Instant occurredAt,
        long userId,
        String source,
        List<Long> cartItemIds,
        List<String> orderNos,
        List<OrderLineBrief> lines,
        List<AppliedDiscount> discounts,
        Money payAmount,
        Instant payDeadline,
        Map<String, String> parentExtAttrs,
        Map<String, Map<String, String>> orderExtAttrs,
        String bizCode)
        implements DomainEvent {

    /** 旧格式（A3 之前未带 bizCode）的事件反序列化时缺失的业务身份按空串处理，不抛异常（平台 SPI 计划“风险与应对”）。 */
    public OrderCreated {
        bizCode = bizCode == null ? "" : bizCode;
    }

    /** A3 之前的签名（bizCode 为空串）：过渡用，只给其他模块的测试；交易模块发事件一律传真实业务身份。A7 删除。 */
    public OrderCreated(
            String eventId,
            String bizNo,
            Instant occurredAt,
            long userId,
            String source,
            List<Long> cartItemIds,
            List<String> orderNos,
            List<OrderLineBrief> lines,
            List<AppliedDiscount> discounts,
            Money payAmount,
            Instant payDeadline,
            Map<String, String> parentExtAttrs,
            Map<String, Map<String, String>> orderExtAttrs) {
        this(
                eventId,
                bizNo,
                occurredAt,
                userId,
                source,
                cartItemIds,
                orderNos,
                lines,
                discounts,
                payAmount,
                payDeadline,
                parentExtAttrs,
                orderExtAttrs,
                "");
    }

    /**
     * @param component AmountComponent 名称（ORDER_PROMO / COUPON / GIFT_PROMO / SHIPPING_PROMO）
     * @param sourceId 活动 ID、券 ID
     */
    public record AppliedDiscount(String orderNo, String component, String sourceId, Money amount) {}
}
