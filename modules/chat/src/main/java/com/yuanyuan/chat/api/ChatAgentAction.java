package com.yuanyuan.chat.api;

/** 坐席对一个会话能做的事；由 {@link ChatAgentApi#actions} 给出，页面按它显示按钮，执行时领域再判一次。 */
public enum ChatAgentAction {
    /** 接起排队中的会话。 */
    ACCEPT,
    /** 接管（不受接待上限约束）。 */
    TAKE_OVER,
    SEND,
    TRANSFER,
    END,
    /** 清除待跟进。 */
    CLEAR_FOLLOWUP
}
