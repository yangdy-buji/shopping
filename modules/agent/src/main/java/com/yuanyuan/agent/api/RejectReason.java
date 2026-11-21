package com.yuanyuan.agent.api;

/** 驳回原因（收件箱「驳回（选原因）」）。 */
public enum RejectReason {
    /** AI 判断错了。 */
    WRONG,
    /** 现在不做。 */
    NOT_NOW,
    /** 不符合政策。 */
    POLICY,
    OTHER
}
