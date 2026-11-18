package com.yuanyuan.agent.api;

import java.util.List;

/**
 * 平台唯一的 AI 调用入口（平台 SPI 计划 N1）：其他模块只经它使用 AI 模型，不直接经 SpiInvoker 调用 AI 契约。
 *
 * <p>失败一律 {@code BizException(AgentError)}：开关关闭 {@code AGT_AI_DISABLED}、超预算 {@code AGT_AI_BUDGET_EXHAUSTED}、个人信息
 * {@code AGT_PII_IN_PROMPT}、提供方不可用 {@code AGT_AI_UNAVAILABLE}——调用方据此降级（AI 类动作停止，规则类照常）。拒答与输出不合法不抛异常，
 * 看 {@link AiCallResult#outcome()}。调用 AI 模型不在任何事务里，调用方不要在事务内调用本接口。
 */
public interface AiCompletionApi {

    /** 同步调用一次。 */
    AiCallResult complete(AiCallCommand command);

    /** 提交一批，返回平台批次 id（agt_ai_batch.id）；结束后发布 {@code AiBatchCompleted}。 */
    long submitBatch(AiBatchCommand command);

    /** 取已结束批次的结果（按 customId 对应，顺序不保证）。未结束抛 {@code AGT_AI_BATCH_NOT_ENDED}。 */
    List<AiBatchItemResult> batchResults(long batchId);
}
