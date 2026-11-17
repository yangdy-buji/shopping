package com.yuanyuan.events.cs;

import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/**
 * 客服工单受理：通知发受理回执（在线对话渠道不发）、report。bizNo = caseNo。
 *
 * @param type CaseType 名称
 * @param requesterId 买家或商家 ID；权利人与访客为 0（联系方式不进事件）
 * @param bizCode 关联订单的业务身份编码（如 self.vsmall.2c；平台 SPI 计划 A6，变更 platform-spi #52）；与订单无关为空串。A6 之前登记的事件反序列化为空串
 */
public record CaseCreated(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String caseNo,
        String type,
        String subType,
        String channel,
        String requesterType,
        long requesterId,
        String orderNo,
        long sellerId,
        String priority,
        String bizCode)
        implements DomainEvent {

    /** 旧格式（A6 之前未带 bizCode）的事件反序列化时缺失的业务身份按空串处理，不抛异常。 */
    public CaseCreated {
        bizCode = bizCode == null ? "" : bizCode;
    }

    /** A6 之前的签名（bizCode 为空串）：过渡用，只给其他模块的测试；客服模块发事件一律传真实业务身份。A7 删除。 */
    public CaseCreated(
            String eventId,
            String bizNo,
            Instant occurredAt,
            String caseNo,
            String type,
            String subType,
            String channel,
            String requesterType,
            long requesterId,
            String orderNo,
            long sellerId,
            String priority) {
        this(
                eventId,
                bizNo,
                occurredAt,
                caseNo,
                type,
                subType,
                channel,
                requesterType,
                requesterId,
                orderNo,
                sellerId,
                priority,
                "");
    }
}
