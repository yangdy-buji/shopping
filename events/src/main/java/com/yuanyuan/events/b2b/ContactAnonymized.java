package com.yuanyuan.events.b2b;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;
import java.util.List;

/**
 * 采购商联系人已匿名化（b2b-events，设计 22-B2B 贸易站 §6.4）。bizNo = 联系人 id。消费方 chat（清会话原文与译文，步 3）。可能重复发布（匿名化可重跑）。
 *
 * @param contactId 联系人 id
 * @param chatSessionIds 该联系人的询盘与商机关联的聊天会话（未登录时提交的会话没有联系人 id，靠它清）；旧事件为空
 * @param trigger MANUAL（后台一键匿名化）/ RETENTION（留存到期）；旧事件为空按 MANUAL。留存到期时 chatSessionIds 不含仍有其他未匿名联系人的会话
 * @param bizCode 业务身份编码
 */
public record ContactAnonymized(
        String eventId,
        String bizNo,
        Instant occurredAt,
        long contactId,
        List<Long> chatSessionIds,
        String trigger,
        String bizCode)
        implements DomainEvent, BizCoded {

    public static final String MANUAL = "MANUAL";
    public static final String RETENTION = "RETENTION";

    public ContactAnonymized {
        chatSessionIds = chatSessionIds == null ? List.of() : List.copyOf(chatSessionIds);
        trigger = trigger == null ? MANUAL : trigger;
        bizCode = bizCode == null ? "" : bizCode;
    }
}
