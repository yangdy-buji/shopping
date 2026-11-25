package com.yuanyuan.events.chat;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/**
 * 已登录或已有商机的会话有往来（chat-events）：每个会话每个 UTC 日最多一次。bizNo = 会话 id。消费方 b2b（顺延联系人与商机的最后往来，留存按它算）。
 *
 * @param contactId 已登录的采购商联系人 id；没有为 null
 * @param opportunityNo 由该会话生成的商机号；没有为 null
 * @param bizCode 业务身份编码
 */
public record ChatActivity(
        String eventId, String bizNo, Instant occurredAt, Long contactId, String opportunityNo, String bizCode)
        implements DomainEvent, BizCoded {

    public ChatActivity {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
