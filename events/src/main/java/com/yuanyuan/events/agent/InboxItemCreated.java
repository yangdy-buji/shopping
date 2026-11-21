package com.yuanyuan.events.agent;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/**
 * 收件箱新增一条（agent-events，平台 SPI 计划 N2）。bizNo = 收件箱条目 id（agt_inbox_item.id）。供日报（N3）与将来的推送订阅。
 *
 * @param runId 动作记录 id
 * @param actionCode 动作编码
 * @param type SUGGESTION（只建议）/ PREPARED（待批准）/ EXECUTED（已自动执行的通知）
 * @param flags 降级原因等标记（KILL_SWITCH、TAINTED、OVER_LIMIT、SHADOW、EXECUTION_FAILED，逗号分隔）
 * @param bizCode 业务身份编码
 */
public record InboxItemCreated(
        String eventId,
        String bizNo,
        Instant occurredAt,
        long runId,
        String actionCode,
        String type,
        String flags,
        String bizCode)
        implements DomainEvent, BizCoded {

    public InboxItemCreated {
        bizCode = bizCode == null ? "" : bizCode;
        flags = flags == null ? "" : flags;
    }
}
