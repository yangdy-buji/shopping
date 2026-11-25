package com.yuanyuan.events.b2b;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/**
 * OTHER 队列的商机因并入销售类询盘升为 SALES（b2b-events）。bizNo = 商机号。消费方 b2b（给负责人或主管的内部邮件）。
 *
 * @param type 升级后的类型编码
 * @param ownerId 负责人员工 id；未分派为 null
 * @param bizCode 业务身份编码
 */
public record OpportunityMovedToSales(
        String eventId, String bizNo, Instant occurredAt, String type, Long ownerId, String bizCode)
        implements DomainEvent, BizCoded {

    public OpportunityMovedToSales {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
