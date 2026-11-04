package com.yuanyuan.events.fulfillment;

import com.yuanyuan.common.DomainEvent;
import java.time.Instant;
import java.time.LocalDate;

/**
 * FTC 延迟通知已登记待发（delivery_delay_notice 新一条）：通知模块据此发邮件（同意等待 / 取消两个入口）。§5 未列，履约页“发货时效承诺与延迟”有（变更 #16）。bizNo = deliveryNo。
 *
 * @param respondToken 邮件免登录回复链接的签名令牌（只能回复这一次通知，不是个人信息，变更 iteration-5 #172）；更新前登记的事件为空，邮件回落到订单页
 */
public record DelayNoticeSent(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String orderNo,
        long buyerId,
        String deliveryNo,
        int seq,
        LocalDate originalShipBy,
        LocalDate newShipBy,
        boolean consentRequired,
        Instant consentDeadlineAt,
        String respondToken)
        implements DomainEvent {

    public DelayNoticeSent(
            String eventId,
            String bizNo,
            Instant occurredAt,
            String orderNo,
            long buyerId,
            String deliveryNo,
            int seq,
            LocalDate originalShipBy,
            LocalDate newShipBy,
            boolean consentRequired,
            Instant consentDeadlineAt) {
        this(
                eventId,
                bizNo,
                occurredAt,
                orderNo,
                buyerId,
                deliveryNo,
                seq,
                originalShipBy,
                newShipBy,
                consentRequired,
                consentDeadlineAt,
                null);
    }

    /** 令牌能代买家回复，不进日志。 */
    @Override
    public String toString() {
        return "DelayNoticeSent[eventId=" + eventId + ", deliveryNo=" + deliveryNo + ", seq=" + seq
                + ", respondToken=***]";
    }
}
