package com.yuanyuan.events.b2b;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/**
 * 新商机（b2b-events）。bizNo = 商机号。消费方 b2b（给负责人或主管的内部邮件）。
 *
 * @param queue SALES / OTHER
 * @param source FORM / CHAT / MANUAL
 * @param type 首条询盘的类型编码
 * @param ownerId 负责人员工 id；未分派为 null
 * @param bizCode 业务身份编码
 */
public record OpportunityCreated(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String queue,
        String source,
        String type,
        Long ownerId,
        String bizCode)
        implements DomainEvent, BizCoded {

    public OpportunityCreated {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
