package com.yuanyuan.b2b.api;

/** 商机的可用动作（详情页与执行共用 domain 的 OpportunityActionPolicy）。 */
public enum OpportunityAction {
    /** 推进状态（可跳级，含 WON）。 */
    ADVANCE,
    /** 关闭为 LOST，必填原因。 */
    LOSE,
    /** 关闭为 INVALID，必填原因。 */
    INVALIDATE,
    /** 主管重开到 FOLLOWING。 */
    REOPEN,
    NOTE,
    /** 设置下次跟进时间。 */
    SCHEDULE_FOLLOW_UP,
    /** 转交。 */
    TRANSFER,
    /** 建、改、发送报价。 */
    QUOTE,
    /** 主管合并重复商机。 */
    MERGE,
    /** 领取未分派的。 */
    CLAIM
}
