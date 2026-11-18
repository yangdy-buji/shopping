package com.yuanyuan.agent.api;

/** 一次 AI 调用的结果（审计 agt_ai_call.outcome）。 */
public enum AiOutcome {
    /** 成功；结构化输出已通过 schema 校验。 */
    OK,
    /** 模型拒答（结果里没有可用正文）。 */
    REFUSED,
    /** 结构化输出不符合 schema，或输出被截断（max_tokens）：作废，调用方不得使用正文。 */
    INVALID_OUTPUT,
    /** 预算预检不通过，未发请求。 */
    BUDGET_EXHAUSTED,
    /** 提示变量里有个人信息，未发请求。 */
    PII_BLOCKED,
    /** 提供方错误。 */
    FAILED,
    /** 批量条目处理中。 */
    PENDING
}
