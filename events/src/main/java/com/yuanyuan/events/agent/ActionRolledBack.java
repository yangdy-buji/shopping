package com.yuanyuan.events.agent;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/**
 * 已生效的 AI 动作被撤销（agent-events，平台 SPI 计划 N2）。bizNo = 动作记录 id（agt_action_run.id）。
 *
 * @param actionCode 动作编码
 * @param target 动作对象（如 {@code product:123}）
 * @param operatorId 撤销人员工 id
 * @param bizCode 业务身份编码
 */
public record ActionRolledBack(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String actionCode,
        String target,
        long operatorId,
        String bizCode)
        implements DomainEvent, BizCoded {

    public ActionRolledBack {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
