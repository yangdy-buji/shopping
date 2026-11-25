package com.yuanyuan.events.b2b;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/**
 * 商机转交给了新负责人（b2b-events）。bizNo = 商机号。新商机的首次分派在 OpportunityCreated 里，不发本事件；领取与转给自己不发。
 * 消费方 b2b（给新负责人的内部邮件）。
 *
 * @param ownerId 新负责人员工 id
 * @param operatorId 转交的员工 id
 * @param bizCode 业务身份编码
 */
public record OpportunityAssigned(
        String eventId, String bizNo, Instant occurredAt, long ownerId, long operatorId, String bizCode)
        implements DomainEvent, BizCoded {

    public OpportunityAssigned {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
