package com.yuanyuan.events.payment;

import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import java.time.Instant;

/**
 * 拒付举证截止临近（payment-events；迭代 4 收尾追加，变更 iteration-4 #132）：支付任务 payment.dispute-evidence-reminder 在举证截止前 3 天内
 * 对尚未提交证据的拒付（含需回应的发卡行问询）发出一次。订阅：通知（运营邮件 DISPUTE_EVIDENCE_DUE，提醒在后台生成证据草稿、核对后提交）。
 * bizNo = disputeNo。不含买家个人信息。
 *
 * @param evidenceDraftReady 是否已有证据草稿
 * @param bizCode 支付单的业务身份（父单身份：各子单身份的最近公共祖先，平台 SPI A4，platform-spi #20）；与订单无关或旧事件为空串
 */
public record DisputeEvidenceDue(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String disputeNo,
        String parentOrderNo,
        Money amount,
        String reason,
        Instant evidenceDueBy,
        boolean evidenceDraftReady,
        String bizCode)
        implements DomainEvent {
    /** 缺失的 bizCode（平台 SPI A4 之前登记的事件反序列化得到 null）归一为空串。 */
    public DisputeEvidenceDue {
        bizCode = bizCode == null ? "" : bizCode;
    }

    /** 平台 SPI A4 之前的签名（bizCode 空串，A7 删除）。 */
    public DisputeEvidenceDue(
            String eventId,
            String bizNo,
            Instant occurredAt,
            String disputeNo,
            String parentOrderNo,
            Money amount,
            String reason,
            Instant evidenceDueBy,
            boolean evidenceDraftReady) {
        this(
                eventId,
                bizNo,
                occurredAt,
                disputeNo,
                parentOrderNo,
                amount,
                reason,
                evidenceDueBy,
                evidenceDraftReady,
                "");
    }
}
