package com.yuanyuan.chat.api;

import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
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

    /** 各会话里买家、AI、坐席说的话的条数（不含系统消息）；没有的不在结果里。 */
    Map<Long, Integer> messageCounts(Collection<Long> sessionIds);

    /** 该员工是否正在接待这个会话，或会话已关闭且最后接待人是他（历史列表的“我的”同一口径）。转走、被 AI 接回、重开由别人接待后不再算。 */
    boolean served(long sessionId, long agentId);

    List<SessionEvent> events(long sessionId);

    /** 最新的总结；没有为空。 */
    Optional<Summary> latestSummary(long sessionId);

    /** 全部版本的总结，新的在前。 */
    List<Summary> summaries(long sessionId);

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
     * @param agentId 该员工接待的，口径同 {@link #served}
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

    /**
     * AI 生成的总结，页面须标注“AI 生成，以原文为准”。
     *
     * @param uptoSeq 覆盖到的消息序号
     * @param content 结构化总结 JSON：companyRole、items、quantity、market、useCase、customization、timing、budget、nextStep（字符串，没提到为空）、
     *     concerns、unresolved、aiAnswered（字符串数组）、messageRefs（原文消息序号数组）
     */
    record Summary(int versionNo, int uptoSeq, String content, Instant createdAt) {

        @Override
        public String toString() {
            return "Summary[versionNo=" + versionNo + ", uptoSeq=" + uptoSeq + "]";
        }
    }
}
