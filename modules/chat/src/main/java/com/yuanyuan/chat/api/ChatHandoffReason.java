package com.yuanyuan.chat.api;

/** 转人工的原因（设计 22-B2B 贸易站 §6.2）。 */
public enum ChatHandoffReason {
    /** 买家明确要求；不受“转人工超时后不再自动转”的限制。 */
    BUYER_REQUEST,
    /** 连续两次表示没解决。 */
    UNRESOLVED,
    /** 问具体报价、合同、付款、索赔。 */
    COMMERCIAL_TERMS,
    /** AI 给出 needsHuman。 */
    AI_NEEDS_HUMAN,
    /** 内容命中关键词。 */
    KEYWORD;

    public boolean byBuyer() {
        return this == BUYER_REQUEST;
    }
}
