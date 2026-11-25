package com.yuanyuan.chat.api;

import java.time.Instant;

/** 聊天的统计（调用方 web-admin 的 B2B 报表）。 */
public interface ChatReportApi {

    /** 在 [from, to) 内建立、买家说过话的会话，按现在的状态统计。 */
    ChatStats stats(Instant from, Instant to);

    /**
     * @param sessions 会话数
     * @param aiSessions AI 接待过的（进过 AI_ACTIVE）
     * @param aiAnswered AI 给过至少一次真正回答的（固定文案不算）
     * @param aiResolved 有 AI 回答、已关闭、从没转人工、没有坐席说过话、从没置过待跟进的
     * @param handedOff AI 接待过而转了人工的：买家或规则触发过转人工（没有坐席而没排上也算），或从 AI 转去排队、人工、留言
     * @param messagesLeft 买家留过言的：没人能回而留言，或关闭时还没回完
     * @param reviewFlagged 这些会话里被模型复核判定不能发的稿数（同一轮可能两稿）
     * @param reviewNoVerdict 复核没拿到判定而按没过处理的稿数（超时、出错、拒答）
     * @param fixedReplies 发了固定文案的次数（没过检查、拒答、有个人信息、输出不合格）
     */
    record ChatStats(
            long sessions,
            long aiSessions,
            long aiAnswered,
            long aiResolved,
            long handedOff,
            long messagesLeft,
            long reviewFlagged,
            long reviewNoVerdict,
            long fixedReplies) {}
}
