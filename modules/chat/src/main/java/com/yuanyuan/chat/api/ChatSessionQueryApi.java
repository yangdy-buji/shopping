package com.yuanyuan.chat.api;

import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** 会话查询（调用方 web-admin、b2b）。列表不含正文；看自己没接待过的会话原文由接口层写审计 {@code chat:transcript:view}。 */
public interface ChatSessionQueryApi {

    /** 坐席台：排队、我接待的、待跟进、AI 接待、留言，按最早等待在前。 */
    PageResult<ChatAgentSessionView> desk(DeskQueue queue, long agentId, PageQuery page);

    /** 后台全部会话（chat:manage）；各条件为 null 不限。keyword 只搜掩码文。 */
    PageResult<ChatAgentSessionView> search(SessionFilter filter, PageQuery page);

    Optional<ChatAgentSessionView> find(long sessionId);

    /** 由某商机关联的会话，新的在前。 */
    List<ChatAgentSessionView> byOpportunity(String opportunityNo);

    /** 原文（含 SYSTEM，按中文渲染）；序号大于 after，升序，最多 200 条。 */
    List<ChatMessageView> messages(long sessionId, int after, int limit);

    /** 该员工是否正在接待或接待过这个会话。 */
    boolean served(long sessionId, long agentId);

    List<SessionEvent> events(long sessionId);

    /** 最新的总结（步 4）；没有为空。 */
    Optional<Summary> latestSummary(long sessionId);

    enum DeskQueue {
        /** 等待接起。 */
        WAITING,
        /** 我正在接待的。 */
        MINE,
        /** 待跟进（含已关闭）。 */
        FOLLOWUP,
        /** AI 正在接待，可接管。 */
        AI,
        /** 只收留言。 */
        MESSAGE
    }

    /**
     * @param agentId 正在接待，或发过消息的员工
     * @param from 最后活动时间不早于；null 不限
     * @param to 最后活动时间早于；null 不限
     */
    record SessionFilter(
            ChatSessionStatus status, Boolean needsFollowup, Long agentId, String keyword, Instant from, Instant to) {

        public SessionFilter(ChatSessionStatus status, Boolean needsFollowup, Long agentId, String keyword) {
            this(status, needsFollowup, agentId, keyword, null, null);
        }
    }

    record SessionEvent(
            String type,
            ChatSessionStatus from,
            ChatSessionStatus to,
            String reason,
            ChatSender actor,
            Long actorId,
            Instant at) {}

    /** @param content 结构化总结 JSON */
    record Summary(int versionNo, int uptoSeq, String content, Instant createdAt) {

        @Override
        public String toString() {
            return "Summary[versionNo=" + versionNo + ", uptoSeq=" + uptoSeq + "]";
        }
    }
}
