package com.yuanyuan.events.chat;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/**
 * 会话总结生成了新版本（chat-events，步 4 发布）。bizNo = 会话 id。不带总结内容，消费方经 chat.api 取。
 *
 * @param versionNo 总结版本号，从 1 起
 * @param uptoSeq 总结覆盖到的消息序号
 * @param opportunityNo 由该会话生成的商机号；没有为 null
 * @param bizCode 业务身份编码
 */
public record ChatSummaryReady(
        String eventId,
        String bizNo,
        Instant occurredAt,
        int versionNo,
        int uptoSeq,
        String opportunityNo,
        String bizCode)
        implements DomainEvent, BizCoded {

    public ChatSummaryReady {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
