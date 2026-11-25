package com.yuanyuan.chat.api;

/** 会话状态（设计 22-B2B 贸易站 §6.1）。“待跟进”是会话上的标记，不是状态。 */
public enum ChatSessionStatus {
    /** 刚建，还没有买家消息，不进坐席队列。 */
    NEW,
    /** 有可接待的坐席，等待接起。 */
    WAITING_HUMAN,
    HUMAN_ACTIVE,
    AI_ACTIVE,
    /** 没有坐席也没有 AI：只收留言；买家下一条消息重新路由。 */
    MESSAGE_ONLY,
    /** 已关闭；期限内买家可以继续。 */
    CLOSED
}
