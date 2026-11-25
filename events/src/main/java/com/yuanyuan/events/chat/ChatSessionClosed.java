package com.yuanyuan.events.chat;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/**
 * 聊天会话关闭（chat-events）。bizNo = 会话 id。买家 7 天内可以继续，同一会话可能关闭多次，每次一个事件。
 *
 * @param reason BUYER / AGENT / IDLE
 * @param lastSeq 关闭时最后一条消息的序号
 * @param opportunityNo 由该会话生成的商机号；没有为 null
 * @param bizCode 业务身份编码
 */
public record ChatSessionClosed(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String reason,
        int lastSeq,
        String opportunityNo,
        String bizCode)
        implements DomainEvent, BizCoded {

    public ChatSessionClosed {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
