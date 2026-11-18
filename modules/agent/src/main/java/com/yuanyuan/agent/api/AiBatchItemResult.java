package com.yuanyuan.agent.api;

/**
 * 批量里一条的结果（按 customId 对应）。只有 {@code outcome == OK} 时正文可用。
 *
 * @param customId 对应键
 * @param callId 该条的审计行 id
 * @param outcome 结果（OK / REFUSED / INVALID_OUTPUT / FAILED）
 * @param model 实际作答的模型（失败时为空串）
 * @param text 输出正文（失败时为空串）
 */
public record AiBatchItemResult(String customId, long callId, AiOutcome outcome, String model, String text) {

    @Override
    public String toString() {
        return "AiBatchItemResult[customId=" + customId + ", outcome=" + outcome + "]";
    }
}
