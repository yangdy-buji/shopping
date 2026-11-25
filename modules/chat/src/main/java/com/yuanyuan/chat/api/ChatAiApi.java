package com.yuanyuan.chat.api;

/** AI 接待的状态（调用方 web-b2b、web-admin，只用于展示）。 */
public interface ChatAiApi {

    /** AI 现在能不能接待：开关、预算、熔断都看；最多 30 秒前的值。单个会话的轮数上限不在内。 */
    boolean available();
}
