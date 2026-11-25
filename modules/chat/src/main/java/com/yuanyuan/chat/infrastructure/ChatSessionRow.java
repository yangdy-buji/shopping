package com.yuanyuan.chat.infrastructure;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** chat_session 的一行；写路径先 {@link ChatSessionRepository#lock} 取得，改完整行写回。 */
public class ChatSessionRow {

    public long id;
    public String bizCode;
    public Long visitorId;
    public Long contactId;
    public String status;
    public String language;
    public String page;
    public String listingSlug;
    public String listSlugs;
    public Long agentId;
    public String agentName;
    public int lastSeq;
    public int buyerMsgCount;
    public int lastBuyerSeq;
    public int lastAgentSeq;
    public int lastReplySeq;
    public LocalDateTime lastBuyerAt;
    public LocalDateTime lastAgentAt;
    public LocalDateTime lastActivityAt;
    public LocalDate activityOn;
    public LocalDateTime unansweredSince;
    public LocalDateTime waitDeadlineAt;
    public LocalDateTime autoHoldUntil;
    public int unresolvedCount;
    public Integer handoffRound;
    public Integer cardRound;
    public boolean contactSubmitted;
    public Long linkedContactId;
    public String opportunityNo;
    public boolean needsFollowup;
    public String followupReason;
    public LocalDateTime followupAt;
    public LocalDateTime followupMailDue;
    public LocalDateTime followupMailedAt;
    public LocalDateTime buyerSeenAt;
    public int buyerSeenSeq;
    public int offlineMailSeq;
    public LocalDateTime offlineMailedAt;
    public LocalDateTime closedAt;
    public String closeReason;
    public LocalDateTime reopenUntil;
    public LocalDateTime anonymizedAt;
    public int aiClaimSeq;
    public int aiClaimTry;
    public LocalDateTime aiClaimUntil;
    public int aiTurns;
    public LocalDateTime aiBlockedUntil;
    public int summarySeq;
    public LocalDateTime summaryDueAt;
    public int summaryReq;
    public int summaryTries;
    public int translationRev;
    public int version;
    public LocalDateTime createdAt;
    public LocalDateTime updatedAt;

    public boolean closed() {
        return "CLOSED".equals(status);
    }

    /** 有买家消息还没有任何坐席或 AI 的回复。 */
    public boolean unanswered() {
        return lastBuyerSeq > lastReplySeq;
    }

    /** 最后一条有内容的消息（不含系统消息）。 */
    public int contentSeq() {
        return Math.max(lastBuyerSeq, lastReplySeq);
    }
}
