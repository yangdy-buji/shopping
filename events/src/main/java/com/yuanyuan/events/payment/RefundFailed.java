package com.yuanyuan.events.payment;

import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import java.time.Instant;

/**
 * 退款失败（payment-events）。订阅：售后、通知（运营待办 REFUND_FAILED）。bizNo = 业务单号。
 *
 * @param refundBizType RefundBizType 名称
 * @param permanent 卡已注销、账户关闭等永久失败，转线下退款
 * @param bizCode 支付单的业务身份（父单身份：各子单身份的最近公共祖先，平台 SPI A4，platform-spi #20）；与订单无关或旧事件为空串
 */
public record RefundFailed(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String refundNo,
        String refundBizType,
        String payNo,
        String parentOrderNo,
        Money amount,
        String failCode,
        boolean permanent,
        String bizCode)
        implements DomainEvent {
    /** 缺失的 bizCode（平台 SPI A4 之前登记的事件反序列化得到 null）归一为空串。 */
    public RefundFailed {
        bizCode = bizCode == null ? "" : bizCode;
    }

    /** 平台 SPI A4 之前的签名（bizCode 空串，A7 删除）。 */
    public RefundFailed(
            String eventId,
            String bizNo,
            Instant occurredAt,
            String refundNo,
            String refundBizType,
            String payNo,
            String parentOrderNo,
            Money amount,
            String failCode,
            boolean permanent) {
        this(
                eventId,
                bizNo,
                occurredAt,
                refundNo,
                refundBizType,
                payNo,
                parentOrderNo,
                amount,
                failCode,
                permanent,
                "");
    }
}
