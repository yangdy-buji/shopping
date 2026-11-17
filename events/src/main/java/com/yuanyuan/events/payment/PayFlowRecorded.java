package com.yuanyuan.events.payment;

import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import java.time.Instant;

/**
 * 每条 pay_flow 写入后发出（payment-events）：账本现金侧（收款、退款、手续费、拒付、拒付返还、提现）的唯一来源。订阅：结算。bizNo = flowNo。
 *
 * @param type COLLECT / REFUND / FEE / DISPUTE / DISPUTE_REVERSAL / PAYOUT
 * @param direction 1 流入平台渠道余额，-1 流出
 * @param amount 正数
 * @param refBizType 关联业务：PAY / REFUND / DISPUTE / PAYOUT
 * @param refBizNo 支付单号、退款单号、拒付号或提现号
 * @param bizCode 支付单的业务身份（父单身份：各子单身份的最近公共祖先，平台 SPI A4，platform-spi #20）；提现（PAYOUT）等与订单无关的流水或旧事件为空串
 */
public record PayFlowRecorded(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String flowNo,
        String type,
        int direction,
        Money amount,
        String provider,
        String channelRef,
        String balanceTxnId,
        String payNo,
        String parentOrderNo,
        String refBizType,
        String refBizNo,
        String bizCode)
        implements DomainEvent {
    /** 缺失的 bizCode（平台 SPI A4 之前登记的事件反序列化得到 null）归一为空串。 */
    public PayFlowRecorded {
        bizCode = bizCode == null ? "" : bizCode;
    }

    /** 平台 SPI A4 之前的签名（bizCode 空串，A7 删除）。 */
    public PayFlowRecorded(
            String eventId,
            String bizNo,
            Instant occurredAt,
            String flowNo,
            String type,
            int direction,
            Money amount,
            String provider,
            String channelRef,
            String balanceTxnId,
            String payNo,
            String parentOrderNo,
            String refBizType,
            String refBizNo) {
        this(
                eventId,
                bizNo,
                occurredAt,
                flowNo,
                type,
                direction,
                amount,
                provider,
                channelRef,
                balanceTxnId,
                payNo,
                parentOrderNo,
                refBizType,
                refBizNo,
                "");
    }
}
