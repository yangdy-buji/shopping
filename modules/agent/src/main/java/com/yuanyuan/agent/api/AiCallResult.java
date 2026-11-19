package com.yuanyuan.agent.api;

import java.math.BigDecimal;
import java.util.List;

/**
 * AI 调用结果。只有 {@code outcome == OK} 时 {@code text} 可用（结构化输出为已校验的 JSON）；原文由调用方按需存进自己的业务表，网关只存哈希。
 *
 * @param callId 审计行 id（agt_ai_call.id）
 * @param outcome 结果
 * @param model 实际作答的模型
 * @param text 输出正文（REFUSED / INVALID_OUTPUT 时仍返回原文供调用方记录原因，但不得据此执行动作）
 * @param stopReason 结束原因
 * @param costUsd 本次花费（美元，6 位小数；含服务端工具的按次费用）
 * @param citations 正文里的引用（服务端网页搜索；X1-1）
 * @param webSearchRequests 本次服务端网页搜索次数（X1-1）
 */
public record AiCallResult(
        long callId,
        AiOutcome outcome,
        String model,
        String text,
        String stopReason,
        BigDecimal costUsd,
        List<AiCitation> citations,
        long webSearchRequests) {

    public AiCallResult {
        citations = citations == null ? List.of() : List.copyOf(citations);
    }

    /** N1 的形状（没有引用）。 */
    public AiCallResult(
            long callId, AiOutcome outcome, String model, String text, String stopReason, BigDecimal costUsd) {
        this(callId, outcome, model, text, stopReason, costUsd, List.of(), 0);
    }

    public boolean ok() {
        return outcome == AiOutcome.OK;
    }

    @Override
    public String toString() {
        return "AiCallResult[callId=" + callId + ", outcome=" + outcome + ", model=" + model + ", length="
                + (text == null ? 0 : text.length()) + ", costUsd=" + costUsd + "]";
    }
}
