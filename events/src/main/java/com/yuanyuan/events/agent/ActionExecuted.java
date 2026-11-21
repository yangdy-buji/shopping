package com.yuanyuan.events.agent;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/**
 * AI 动作已生效（agent-events，平台 SPI 计划 N2，设计变更 platform-spi #520–#539）。bizNo = 动作记录 id（agt_action_run.id）。
 * 自动执行（L2 / L3 在限额内）与收件箱里人批准后执行都发；不带动作输入与依据原文（可能含商品文案，按需经收件箱接口查）。
 *
 * @param actionCode 动作编码，如 {@code product.title.update}
 * @param level 实际按哪个级别处理（L1 = 人批准后执行）
 * @param auto 是否不经人直接生效
 * @param target 动作对象（如 {@code product:123}）
 * @param operatorId 批准人员工 id；自动执行为 0
 * @param bizCode 业务身份编码
 */
public record ActionExecuted(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String actionCode,
        String level,
        boolean auto,
        String target,
        long operatorId,
        String bizCode)
        implements DomainEvent, BizCoded {

    public ActionExecuted {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
