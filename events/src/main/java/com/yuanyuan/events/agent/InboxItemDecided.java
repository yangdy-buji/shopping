package com.yuanyuan.events.agent;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/**
 * 收件箱条目被人处理（agent-events，平台 SPI 计划 AI1，设计变更 platform-spi #565；AGW 遗留 #544 ①）。bizNo = 收件箱条目 id。
 * 业务模块据此收尾自己的中间状态：例如在「待我处理」里驳回 {@code post.publish}，引流把帖子从审核中退回草稿。批准另有 {@code ActionExecuted}
 * （执行与本事件同一事务）。不带输入、依据与驳回说明原文；订阅方需要输入时按条目 id 经 {@code InboxApi.get} 取。
 *
 * @param runId 动作记录 id
 * @param actionCode 动作编码
 * @param target 动作对象（试运行给出，如 {@code post:123}）
 * @param decision APPROVED / REJECTED
 * @param rejectReason 驳回原因 WRONG / NOT_NOW / POLICY / OTHER；批准为空
 * @param operatorId 处理人员工 id
 * @param bizCode 业务身份编码
 */
public record InboxItemDecided(
        String eventId,
        String bizNo,
        Instant occurredAt,
        long runId,
        String actionCode,
        String target,
        String decision,
        String rejectReason,
        long operatorId,
        String bizCode)
        implements DomainEvent, BizCoded {

    public InboxItemDecided {
        bizCode = bizCode == null ? "" : bizCode;
        target = target == null ? "" : target;
    }
}
