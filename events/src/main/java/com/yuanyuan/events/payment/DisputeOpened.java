package com.yuanyuan.events.payment;

import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import java.time.Instant;

/**
 * 拒付发生（payment-events；支付“拒付”，系统交互 §5）：该笔交易 refund_hold = 1 暂停新退款。订阅：交易（父单下全部子单记拒付暂停）、
 * 履约（拦截未出库发货单）、售后（进行中的售后单 dispute_hold = 1 转人工）、通知（运营待办与举证截止提醒）、用户（按账号记拒付风险，付款风控提高风险分）。bizNo = disputeNo。
 *
 * <p>只对正式拒付（chargeback）发出；发卡行问询（Stripe warning_* inquiry）不扣款、不发本事件（变更 iteration-4 #41）。
 *
 * @param reason 渠道拒付原因，如 fraudulent / product_not_received
 * @param evidenceDueBy 举证截止，可空
 * @param userId 付款买家（pay_order.user_id；迭代 4 收尾追加，用户模块据此记拒付风险，变更 iteration-4 #133），非买家付款为空
 * @param bizCode 支付单的业务身份（父单身份：各子单身份的最近公共祖先，平台 SPI A4，platform-spi #20）；与订单无关或旧事件为空串
 */
public record DisputeOpened(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String disputeNo,
        String payNo,
        String parentOrderNo,
        String txnNo,
        Money amount,
        String reason,
        Instant evidenceDueBy,
        Long userId,
        String bizCode)
        implements DomainEvent {
    /** 缺失的 bizCode（平台 SPI A4 之前登记的事件反序列化得到 null）归一为空串。 */
    public DisputeOpened {
        bizCode = bizCode == null ? "" : bizCode;
    }

    /** 平台 SPI A4 之前的签名（bizCode 空串，A7 删除）。 */
    public DisputeOpened(
            String eventId,
            String bizNo,
            Instant occurredAt,
            String disputeNo,
            String payNo,
            String parentOrderNo,
            String txnNo,
            Money amount,
            String reason,
            Instant evidenceDueBy,
            Long userId) {
        this(
                eventId,
                bizNo,
                occurredAt,
                disputeNo,
                payNo,
                parentOrderNo,
                txnNo,
                amount,
                reason,
                evidenceDueBy,
                userId,
                "");
    }

    /** 迭代 4 切片 2 的构造（无 userId）。 */
    public DisputeOpened(
            String eventId,
            String bizNo,
            Instant occurredAt,
            String disputeNo,
            String payNo,
            String parentOrderNo,
            String txnNo,
            Money amount,
            String reason,
            Instant evidenceDueBy) {
        this(eventId, bizNo, occurredAt, disputeNo, payNo, parentOrderNo, txnNo, amount, reason, evidenceDueBy, null);
    }
}
