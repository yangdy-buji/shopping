package com.yuanyuan.chat.api;

import java.time.Instant;
import java.util.List;

/**
 * 后台看到的会话；不含联系方式与正文（正文经消息接口按权限取）。
 *
 * @param sessionNo 展示用会话号（也在员工邮件里）
 * @param contactId 已登录的采购商联系人 id；未登录为 null
 * @param opportunityNo 由该会话生成的商机号；没有为 null
 * @param unansweredSince 人工会话里最早一条还没回复的买家消息时间；没有为 null
 * @param buyerOnline 买家此刻有连接
 * @param reopenUntil 已关闭会话可以继续的截止时间；其他为 null
 * @param version 会话版本，变化即需要刷新
 */
public record ChatAgentSessionView(
        long id,
        String sessionNo,
        ChatSessionStatus status,
        String language,
        String page,
        String listingSlug,
        List<String> listSlugs,
        Long agentId,
        String agentName,
        Long contactId,
        boolean contactSubmitted,
        String opportunityNo,
        boolean needsFollowup,
        ChatFollowupReason followupReason,
        Instant followupAt,
        Instant waitDeadlineAt,
        Instant unansweredSince,
        boolean buyerOnline,
        int lastSeq,
        Instant lastActivityAt,
        Instant createdAt,
        Instant closedAt,
        Instant reopenUntil,
        int version) {

    public ChatAgentSessionView {
        listSlugs = listSlugs == null ? List.of() : List.copyOf(listSlugs);
    }

    /** 除消息序号、版本与活动时间外是否相同。 */
    public boolean sameState(ChatAgentSessionView o) {
        return o != null && normalized().equals(o.normalized());
    }

    private ChatAgentSessionView normalized() {
        return new ChatAgentSessionView(
                id,
                sessionNo,
                status,
                language,
                page,
                listingSlug,
                listSlugs,
                agentId,
                agentName,
                contactId,
                contactSubmitted,
                opportunityNo,
                needsFollowup,
                followupReason,
                followupAt,
                waitDeadlineAt,
                unansweredSince,
                buyerOnline,
                0,
                Instant.EPOCH,
                createdAt,
                closedAt,
                reopenUntil,
                0);
    }
}
