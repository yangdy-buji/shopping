package com.yuanyuan.events.payment;

import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import java.time.Instant;

/**
 * 拒付关闭（payment-events）。订阅：交易（解除拒付暂停；败诉或接受时按拒付金额 TaxProvider.reverse，幂等键拒付号，按子单实付比例拆分）、
 * 履约（胜诉解除发货拦截，变更 iteration-4 #45）、售后（解除 dispute_hold）、结算（败诉或接受：借 DISPUTE_LOSS 与 SALES_TAX_PAYABLE 贷 DISPUTE_HOLD）。
 * bizNo = disputeNo。
 *
 * @param outcome DisputeStatus 名称：WON / LOST / ACCEPTED；发卡行问询关闭（未形成拒付）不发本事件
 * @param amount 拒付金额（败诉时为被扣回金额）
 * @param bizCode 支付单的业务身份（父单身份：各子单身份的最近公共祖先，平台 SPI A4，platform-spi #20）；与订单无关或旧事件为空串
 */
public record DisputeClosed(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String disputeNo,
        String payNo,
        String parentOrderNo,
        String txnNo,
        String outcome,
        Money amount,
        String bizCode)
        implements DomainEvent {
    /** 缺失的 bizCode（平台 SPI A4 之前登记的事件反序列化得到 null）归一为空串。 */
    public DisputeClosed {
        bizCode = bizCode == null ? "" : bizCode;
    }

    /** 平台 SPI A4 之前的签名（bizCode 空串，A7 删除）。 */
    public DisputeClosed(
            String eventId,
            String bizNo,
            Instant occurredAt,
            String disputeNo,
            String payNo,
            String parentOrderNo,
            String txnNo,
            String outcome,
            Money amount) {
        this(eventId, bizNo, occurredAt, disputeNo, payNo, parentOrderNo, txnNo, outcome, amount, "");
    }
}
