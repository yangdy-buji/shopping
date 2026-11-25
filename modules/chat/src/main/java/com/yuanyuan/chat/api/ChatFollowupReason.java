package com.yuanyuan.chat.api;

/** 待跟进的原因。 */
public enum ChatFollowupReason {
    /** 没有坐席也没有 AI 时买家留言。 */
    MESSAGE_LEFT,
    /** 会话关闭时买家的话还没有人回。 */
    UNANSWERED,
    /** 买家提交了联系方式。 */
    CONTACT_SUBMITTED
}
