package com.yuanyuan.events.agent;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;

/**
 * AI 批量批次结束（agent-events，平台 SPI 计划 N1 步骤 6）。bizNo = 平台批次 id（agt_ai_batch.id）。订阅方按 {@code purpose} 认领自己提交的批次，
 * 再经 {@code AiCompletionApi.batchResults(batchId)} 按 customId 取结果；事件本身不带提示词与输出（不进事件发布登记表）。
 *
 * @param purpose 提交时调用方给的用途标记
 * @param skill 技能
 * @param succeeded 成功条数（含拒答与输出不合法，各条的结果看 batchResults）
 * @param failed 失败、取消与过期条数
 * @param bizCode 提交时的业务身份编码；旧格式缺失时为空串
 */
public record AiBatchCompleted(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String purpose,
        String skill,
        int succeeded,
        int failed,
        String bizCode)
        implements DomainEvent, BizCoded {

    public AiBatchCompleted {
        bizCode = bizCode == null ? "" : bizCode;
    }
}
