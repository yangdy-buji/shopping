package com.yuanyuan.events.b2b;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/**
 * 商机状态变化（b2b-events）。bizNo = 商机号。不带关闭原因（可能有个人信息）。
 *
 * @param operatorId 员工 id；系统触发（发送报价）为 0
 * @param bizCode 业务身份编码
 */
public record OpportunityStatusChanged(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String fromStatus,
        String toStatus,
        long operatorId,
        String bizCode)
        implements DomainEvent, BizCoded {

    public OpportunityStatusChanged {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
