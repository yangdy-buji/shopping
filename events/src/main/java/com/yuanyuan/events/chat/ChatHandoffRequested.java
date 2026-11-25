package com.yuanyuan.events.chat;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/**
 * 会话需要人工（chat-events）：买家要求、AI 转人工，或新会话直接进人工队列。bizNo = 会话 id。
 *
 * @param reason NEW_SESSION / BUYER_REQUEST / UNRESOLVED / COMMERCIAL_TERMS / AI_NEEDS_HUMAN / KEYWORD / AI_UNAVAILABLE / AGENT_LEFT
 * @param queued 是否已进入人工队列（有可接待的坐席）
 * @param opportunityNo 由该会话生成的商机号；没有为 null
 * @param bizCode 业务身份编码
 */
public record ChatHandoffRequested(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String reason,
        boolean queued,
        String opportunityNo,
        String bizCode)
        implements DomainEvent, BizCoded {

    public ChatHandoffRequested {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
