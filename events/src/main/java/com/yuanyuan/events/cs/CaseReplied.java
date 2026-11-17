package com.yuanyuan.events.cs;

import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/**
 * 客服对请求方可见的回复（visible_to = REQUESTER / ALL；内部备注不发）：通知给买家发“有新回复”邮件。§5 事件目录未列，迭代 3 切片 5 追加
 * （变更 iteration-3 #125）。不带回复正文（正文可能含个人信息），邮件只附工单链接。bizNo = caseNo。
 *
 * @param requesterType BUYER / SELLER / RIGHTS_HOLDER / GUEST
 * @param caseEventId 时间线记录 id（同一工单多次回复各发一封）
 * @param bizCode 关联订单的业务身份编码（如 self.vsmall.2c；平台 SPI 计划 A6，变更 platform-spi #52）；与订单无关为空串。A6 之前登记的事件反序列化为空串
 */
public record CaseReplied(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String caseNo,
        String requesterType,
        long requesterId,
        String channel,
        long caseEventId,
        String bizCode)
        implements DomainEvent {

    /** 旧格式（A6 之前未带 bizCode）的事件反序列化时缺失的业务身份按空串处理，不抛异常。 */
    public CaseReplied {
        bizCode = bizCode == null ? "" : bizCode;
    }

    /** A6 之前的签名（bizCode 为空串）：过渡用，只给其他模块的测试；客服模块发事件一律传真实业务身份。A7 删除。 */
    public CaseReplied(
            String eventId,
            String bizNo,
            Instant occurredAt,
            String caseNo,
            String requesterType,
            long requesterId,
            String channel,
            long caseEventId) {
        this(eventId, bizNo, occurredAt, caseNo, requesterType, requesterId, channel, caseEventId, "");
    }
}
