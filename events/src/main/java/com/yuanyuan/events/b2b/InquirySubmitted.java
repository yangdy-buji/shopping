package com.yuanyuan.events.b2b;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/**
 * 收到一条询盘（b2b-events，设计 22-B2B 贸易站 §5.2、§8）。bizNo = 询盘号。消费方 b2b（给采购商的确认信）、chat（补挂会话的商机号）。
 *
 * @param opportunityNo 所属商机
 * @param contactId 联系人 id（不带联系方式）
 * @param source FORM / CHAT / MANUAL
 * @param type 询盘类型编码
 * @param newOpportunity 是否新建了商机（false = 并入同一会话已有的）
 * @param chatSessionId 提交时关联的聊天会话；没有为 null
 * @param bizCode 业务身份编码
 */
public record InquirySubmitted(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String opportunityNo,
        long contactId,
        String source,
        String type,
        boolean newOpportunity,
        Long chatSessionId,
        String bizCode)
        implements DomainEvent, BizCoded {

    public InquirySubmitted {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
