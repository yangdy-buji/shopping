package com.yuanyuan.chat.api;

import java.time.Instant;

/**
 * 买家看到的会话。
 *
 * @param aiPending AI 正在准备回答（步 4；没有 AI 恒为 false）
 * @param agentName 接待员工的名字；没有人工接待为 null
 * @param showContactCard 现在应弹联系方式卡片：从触发那一轮起，到买家再发一条消息或提交为止
 * @param reopenUntil 已关闭会话可以继续的截止时间；其他为 null
 */
public record ChatSessionView(
        long id,
        ChatSessionStatus status,
        String language,
        boolean aiPending,
        String agentName,
        boolean contactSubmitted,
        boolean showContactCard,
        int lastSeq,
        Instant reopenUntil) {

    /** 除消息序号外是否相同（消息另有事件，不必为它再推一次会话）。 */
    public boolean sameState(ChatSessionView o) {
        return o != null && withLastSeq(0).equals(o.withLastSeq(0));
    }

    private ChatSessionView withLastSeq(int seq) {
        return new ChatSessionView(
                id, status, language, aiPending, agentName, contactSubmitted, showContactCard, seq, reopenUntil);
    }
}
