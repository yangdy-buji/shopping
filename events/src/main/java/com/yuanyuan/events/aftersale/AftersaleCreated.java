package com.yuanyuan.events.aftersale;

import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import java.time.Instant;
import java.util.List;

/**
 * 售后单创建。订阅：notification、report、settlement（二期 HELD）。bizNo = aftersaleNo。
 *
 * @param type AftersaleType 名称
 * @param initiator Initiator 名称
 * @param systemTrigger SYSTEM 发起时的来源，否则为空
 * @param linkedAftersaleNo 服务联动退款时非空
 */
public record AftersaleCreated(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String aftersaleNo,
        String orderNo,
        String parentOrderNo,
        long userId,
        long sellerId,
        String type,
        String initiator,
        String systemTrigger,
        String reasonCode,
        Money applyAmount,
        List<Long> itemIds,
        String linkedAftersaleNo,
        String bizCode)
        implements DomainEvent {
    /** 业务身份缺失（A5 之前登记的旧格式事件反序列化得到 null）归一为空串，不抛异常（平台 SPI 计划“风险与应对”）。 */
    public AftersaleCreated {
        bizCode = bizCode == null ? "" : bizCode;
    }

    /** A5 之前的签名（bizCode 为空串）：过渡用，只给其他模块的测试；本模块发事件一律传单据上的业务身份。A7 删除。 */
    public AftersaleCreated(
            String eventId,
            String bizNo,
            Instant occurredAt,
            String aftersaleNo,
            String orderNo,
            String parentOrderNo,
            long userId,
            long sellerId,
            String type,
            String initiator,
            String systemTrigger,
            String reasonCode,
            Money applyAmount,
            List<Long> itemIds,
            String linkedAftersaleNo) {
        this(
                eventId,
                bizNo,
                occurredAt,
                aftersaleNo,
                orderNo,
                parentOrderNo,
                userId,
                sellerId,
                type,
                initiator,
                systemTrigger,
                reasonCode,
                applyAmount,
                itemIds,
                linkedAftersaleNo,
                "");
    }
}
