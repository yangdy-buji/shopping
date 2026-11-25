package com.yuanyuan.chat.infrastructure;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** chat_session 的读写。买家在线、邮件去重、AI 认领、总结与译文标记的列不在整行更新里（各有条件更新）。 */
@Repository
public class ChatSessionRepository {

    private static final String COLS =
            "id, biz_code, visitor_id, contact_id, status, language, page, listing_slug, list_slugs, agent_id, agent_name,"
                    + " last_seq, buyer_msg_count, last_buyer_seq, last_agent_seq, last_reply_seq, last_buyer_at, last_agent_at,"
                    + " last_activity_at, activity_on, unanswered_since, wait_deadline_at, auto_hold_until, unresolved_count, handoff_round, card_round,"
                    + " contact_submitted, linked_contact_id, opportunity_no, needs_followup, followup_reason, followup_at, followup_mail_due,"
                    + " followup_mailed_at, buyer_seen_at, buyer_seen_seq, offline_mail_seq, offline_mailed_at, closed_at,"
                    + " close_reason, reopen_until, anonymized_at, ai_claim_seq, ai_claim_try, ai_claim_until, ai_turns, ai_blocked_until,"
                    + " summary_seq, summary_due_at, summary_req, summary_tries, translation_rev, version, created_at, updated_at";

    /**
     * 某员工接待的会话：正在接待，或已关闭且最后接待人是他。参数：员工 id 三次。
     * 先按 idx_chat_event_actor 收窄，再核对最后一次。
     */
    public static final String SERVED_BY = "((status = 'HUMAN_ACTIVE' AND agent_id = ?) OR (status = 'CLOSED'"
            + " AND id IN (SELECT a.session_id FROM chat_event a WHERE a.actor_type = 'AGENT' AND a.actor_id = ?)"
            + " AND ? = (" + ChatMessageRepository.LAST_AGENT.formatted("chat_session.id") + ")))";

    private final JdbcClient jdbc;

    public ChatSessionRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<ChatSessionRow> find(long id) {
        return jdbc.sql("SELECT " + COLS + " FROM chat_session WHERE id = ?")
                .param(id)
                .query(ChatSessionRow.class)
                .optional();
    }

    public Optional<ChatSessionRow> lock(long id) {
        return jdbc.sql("SELECT " + COLS + " FROM chat_session WHERE id = ? FOR UPDATE")
                .param(id)
                .query(ChatSessionRow.class)
                .optional();
    }

    public void insert(ChatSessionRow r) {
        jdbc.sql("INSERT INTO chat_session (id, biz_code, visitor_id, contact_id, status, language, page, listing_slug,"
                        + " list_slugs, last_activity_at, created_at, updated_at)"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")
                .params(
                        r.id,
                        r.bizCode,
                        r.visitorId,
                        r.contactId,
                        r.status,
                        r.language,
                        r.page,
                        r.listingSlug,
                        r.listSlugs,
                        r.lastActivityAt,
                        r.createdAt,
                        r.createdAt)
                .update();
    }

    /** 整行写回（须已持有行锁）；返回 0 说明没有先锁行。 */
    public int update(ChatSessionRow r, LocalDateTime now) {
        int n = jdbc.sql(
                        "UPDATE chat_session SET visitor_id = ?, contact_id = ?, status = ?, page = ?, listing_slug = ?,"
                                + " list_slugs = ?, agent_id = ?, agent_name = ?, last_seq = ?, buyer_msg_count = ?,"
                                + " last_buyer_seq = ?, last_agent_seq = ?, last_reply_seq = ?, last_buyer_at = ?,"
                                + " last_agent_at = ?, last_activity_at = ?, activity_on = ?, unanswered_since = ?, wait_deadline_at = ?,"
                                + " auto_hold_until = ?, unresolved_count = ?, handoff_round = ?, card_round = ?, contact_submitted = ?,"
                                + " linked_contact_id = ?, opportunity_no = ?, needs_followup = ?, followup_reason = ?, followup_at = ?,"
                                + " followup_mail_due = ?, closed_at = ?, close_reason = ?, reopen_until = ?, anonymized_at = ?,"
                                + " version = version + 1, updated_at = ? WHERE id = ? AND version = ?")
                .params(
                        r.visitorId,
                        r.contactId,
                        r.status,
                        r.page,
                        r.listingSlug,
                        r.listSlugs,
                        r.agentId,
                        r.agentName,
                        r.lastSeq,
                        r.buyerMsgCount,
                        r.lastBuyerSeq,
                        r.lastAgentSeq,
                        r.lastReplySeq,
                        r.lastBuyerAt,
                        r.lastAgentAt,
                        r.lastActivityAt,
                        r.activityOn,
                        r.unansweredSince,
                        r.waitDeadlineAt,
                        r.autoHoldUntil,
                        r.unresolvedCount,
                        r.handoffRound,
                        r.cardRound,
                        r.contactSubmitted,
                        r.linkedContactId,
                        r.opportunityNo,
                        r.needsFollowup,
                        r.followupReason,
                        r.followupAt,
                        r.followupMailDue,
                        r.closedAt,
                        r.closeReason,
                        r.reopenUntil,
                        r.anonymizedAt,
                        now,
                        r.id,
                        r.version)
                .update();
        r.version++;
        return n;
    }

    // ---------------------------------------------------------------- 归属

    /** 调用方最近的会话：已登录只按联系人，匿名只取该访客还没绑定联系人的。open 为 false 取已关闭而仍可继续的。 */
    public Optional<ChatSessionRow> latest(Long visitorId, Long contactId, boolean open, LocalDateTime now) {
        return latest(
                visitorId,
                contactId,
                open ? "status <> 'CLOSED'" : "status = 'CLOSED' AND reopen_until > ?",
                open ? List.of() : List.of(now));
    }

    /** 最近一次说过话的（未关闭或仍可继续）。 */
    public Optional<ChatSessionRow> latestSpoken(Long visitorId, Long contactId, LocalDateTime now) {
        return latest(
                visitorId, contactId, "buyer_msg_count > 0 AND (status <> 'CLOSED' OR reopen_until > ?)", List.of(now));
    }

    private Optional<ChatSessionRow> latest(
            Long visitorId, Long contactId, String state, List<LocalDateTime> stateParams) {
        List<Object> params = new ArrayList<>();
        String owner;
        if (contactId != null) {
            owner = "contact_id = ?";
            params.add(contactId);
        } else if (visitorId != null) {
            owner = "visitor_id = ? AND contact_id IS NULL";
            params.add(visitorId);
        } else {
            return Optional.empty();
        }
        params.addAll(stateParams);
        return jdbc.sql("SELECT " + COLS + " FROM chat_session WHERE " + owner + " AND " + state
                        + " AND anonymized_at IS NULL ORDER BY last_activity_at DESC, id DESC LIMIT 1")
                .params(params)
                .query(ChatSessionRow.class)
                .optional();
    }

    /**
     * 备好联系人的锁行（事务外、单独提交）。不在锁它的事务里插入：并发首插遇到回滚或删除会互相死锁。锁行建了就不删，只有内部联系人 id。
     */
    public void ensureContactLock(long contactId, LocalDateTime now) {
        if (!hasContactLock(contactId)) {
            jdbc.sql("INSERT IGNORE INTO chat_contact_lock (contact_id, created_at) VALUES (?, ?)")
                    .params(contactId, now)
                    .update();
        }
    }

    /** 有没有锁行：绑定与建会话之前一定先建，没有就是从没聊过天。 */
    public boolean hasContactLock(long contactId) {
        return jdbc.sql("SELECT contact_id FROM chat_contact_lock WHERE contact_id = ?")
                .param(contactId)
                .query(Long.class)
                .optional()
                .isPresent();
    }

    /** 同一联系人的建会话、绑定与匿名化串行（持有到事务结束）；先 {@link #ensureContactLock}。 */
    public void lockContact(long contactId) {
        jdbc.sql("SELECT contact_id FROM chat_contact_lock WHERE contact_id = ? FOR UPDATE")
                .param(contactId)
                .query(Long.class)
                .single();
    }

    /** 访客还没绑定联系人的会话（普通读，绑定时逐个按主键锁住再核）。 */
    public List<Long> unboundOfVisitor(long visitorId) {
        return jdbc.sql("SELECT id FROM chat_session WHERE visitor_id = ? AND contact_id IS NULL"
                        + " AND anonymized_at IS NULL ORDER BY id")
                .param(visitorId)
                .query(Long.class)
                .list();
    }

    public List<Long> idsOfContact(long contactId) {
        return jdbc.sql("SELECT id FROM chat_session WHERE contact_id = ? AND anonymized_at IS NULL")
                .param(contactId)
                .query(Long.class)
                .list();
    }

    // ---------------------------------------------------------------- 买家在线

    /** 买家在线与已送达：只由 SSE 连接与 GET messages 记（收起面板时低频查的 current 不算）。不动 version：在线不是会话状态变化。 */
    public void touchSeen(long id, int seq, LocalDateTime now) {
        jdbc.sql(
                        "UPDATE chat_session SET buyer_seen_at = ?, buyer_seen_seq = GREATEST(buyer_seen_seq, LEAST(?, last_seq))"
                                + " WHERE id = ?")
                .params(now, seq, id)
                .update();
    }

    // ---------------------------------------------------------------- 路由扫描

    public List<Long> waiting(LocalDateTime deadline, boolean all, int limit) {
        return jdbc.sql(
                        "SELECT id FROM chat_session WHERE status = 'WAITING_HUMAN' AND (? = 1 OR wait_deadline_at <= ?)"
                                + " ORDER BY wait_deadline_at LIMIT ?")
                .params(all ? 1 : 0, deadline, limit)
                .query(Long.class)
                .list();
    }

    public List<Long> unansweredHuman(LocalDateTime since, int limit) {
        return jdbc.sql("SELECT id FROM chat_session WHERE status = 'HUMAN_ACTIVE' AND unanswered_since <= ?"
                        + " ORDER BY unanswered_since LIMIT ?")
                .params(since, limit)
                .query(Long.class)
                .list();
    }

    public List<Long> idle(LocalDateTime since, int limit) {
        return jdbc.sql("SELECT id FROM chat_session WHERE status IN ('NEW','WAITING_HUMAN','HUMAN_ACTIVE','AI_ACTIVE',"
                        + "'MESSAGE_ONLY') AND last_activity_at <= ? ORDER BY last_activity_at LIMIT ?")
                .params(since, limit)
                .query(Long.class)
                .list();
    }

    // ---------------------------------------------------------------- AI 接待

    /**
     * 认领一轮回答：会话仍由 AI 接待、这条买家消息是最新的且没人回、没有别的有效认领（更早消息的认领可以取代）。同时计一轮；轮数到上限不认领。
     */
    public boolean claimAi(
            long id, int buyerSeq, int expectSeq, int expectTry, int turns, LocalDateTime now, LocalDateTime until) {
        return jdbc.sql(
                                "UPDATE chat_session SET ai_claim_try = IF(ai_claim_seq = ?, ai_claim_try + 1, 1), ai_claim_seq = ?,"
                                        + " ai_claim_until = ?, ai_turns = ai_turns + 1 WHERE id = ? AND status = 'AI_ACTIVE'"
                                        + " AND anonymized_at IS NULL AND last_buyer_seq = ? AND last_reply_seq < ?"
                                        + " AND ai_claim_seq = ? AND ai_claim_try = ? AND ai_turns < ?"
                                        + " AND (ai_claim_seq < ? OR ai_claim_until IS NULL OR ai_claim_until <= ?)")
                        .params(
                                buyerSeq, buyerSeq, until, id, buyerSeq, buyerSeq, expectSeq, expectTry, turns,
                                buyerSeq, now)
                        .update()
                == 1;
    }

    /** 访客当日轮数用完：这之前路由不再给 AI。 */
    public void blockAi(long id, LocalDateTime until) {
        jdbc.sql("UPDATE chat_session SET ai_blocked_until = ? WHERE id = ?")
                .params(until, id)
                .update();
    }

    /** AI 该答而没人在答：触发丢了、实例退出或超时没写回。 */
    public List<Long> aiStuck(LocalDateTime buyerBefore, LocalDateTime now, int limit) {
        return jdbc.sql("SELECT id FROM chat_session WHERE status = 'AI_ACTIVE' AND last_buyer_seq > last_reply_seq"
                        + " AND last_buyer_at <= ? AND (ai_claim_until IS NULL OR ai_claim_until <= ?"
                        + " OR ai_claim_seq < last_buyer_seq) ORDER BY last_buyer_at LIMIT ?")
                .params(buyerBefore, now, limit)
                .query(Long.class)
                .list();
    }

    // ---------------------------------------------------------------- 总结

    public void requestSummary(long id, LocalDateTime due) {
        jdbc.sql(
                        "UPDATE chat_session SET summary_due_at = COALESCE(summary_due_at, ?), summary_req = summary_req + 1, summary_tries = 0 WHERE id = ?")
                .params(due, id)
                .update();
    }

    /** 到期的，以及闲置而还没总结过新消息的（失败放弃后等新消息或新的触发）。 */
    public List<Long> summaryDue(
            LocalDateTime now, LocalDateTime idleSince, LocalDateTime idleAfter, int tries, int limit) {
        return jdbc.sql("SELECT id FROM chat_session WHERE summary_due_at <= ? AND anonymized_at IS NULL"
                        + " UNION SELECT id FROM chat_session WHERE status IN ('WAITING_HUMAN','HUMAN_ACTIVE','AI_ACTIVE','MESSAGE_ONLY')"
                        + " AND last_activity_at <= ? AND last_activity_at > ? AND summary_due_at IS NULL AND summary_tries < ?"
                        + " AND GREATEST(last_buyer_seq, last_reply_seq) > summary_seq AND buyer_msg_count > 0"
                        + " AND anonymized_at IS NULL ORDER BY id LIMIT ?")
                .params(now, idleSince, idleAfter, tries, limit)
                .query(Long.class)
                .list();
    }

    /** 认领：把到期时间挪到处理时限之后，同一条不会被两边同时做；处理完另行清除。 */
    public boolean claimSummary(long id, LocalDateTime expectedDue, LocalDateTime until) {
        return jdbc.sql("UPDATE chat_session SET summary_due_at = ? WHERE id = ? AND summary_due_at <=> ?")
                        .params(until, id, expectedDue)
                        .update()
                == 1;
    }

    /** 做完：途中又登记过（req 变了）的马上再到期，没有新消息时下一轮会发现而放下。 */
    public void finishSummary(long id, int uptoSeq, int req, LocalDateTime now) {
        jdbc.sql("UPDATE chat_session SET summary_seq = GREATEST(summary_seq, ?),"
                        + " summary_due_at = IF(summary_req = ?, NULL, ?), summary_tries = 0 WHERE id = ?")
                .params(uptoSeq, req, now, id)
                .update();
    }

    /** 失败：retryAt 为 null 表示放弃，等新的触发；途中又登记过的马上再到期。 */
    public void failSummary(long id, LocalDateTime retryAt, int req, LocalDateTime now) {
        jdbc.sql("UPDATE chat_session SET summary_tries = IF(summary_req = ?, summary_tries + 1, 0),"
                        + " summary_due_at = IF(summary_req = ?, ?, ?) WHERE id = ?")
                .params(req, req, retryAt, now, id)
                .update();
    }

    /** 没有要做的（没有新消息、没说过话）；刚又登记过的不清。 */
    public void dropSummary(long id, int req) {
        jdbc.sql("UPDATE chat_session SET summary_due_at = NULL WHERE id = ? AND summary_req = ?")
                .params(id, req)
                .update();
    }

    public int dropDueSummaries(LocalDateTime now) {
        return jdbc.sql("UPDATE chat_session SET summary_due_at = NULL WHERE summary_due_at <= ?")
                .param(now)
                .update();
    }

    // ---------------------------------------------------------------- 译文

    /** 须已持有行锁；返回新的 rev。 */
    public int nextTranslationRev(ChatSessionRow r) {
        r.translationRev++;
        jdbc.sql("UPDATE chat_session SET translation_rev = ? WHERE id = ?")
                .params(r.translationRev, r.id)
                .update();
        return r.translationRev;
    }

    // ---------------------------------------------------------------- 邮件

    public List<ChatSessionRow> followupMailDue(LocalDateTime now, LocalDateTime mailedBefore, int limit) {
        return jdbc.sql(
                        "SELECT " + COLS + " FROM chat_session WHERE followup_mail_due <= ? AND needs_followup = 1"
                                + " AND (followup_mailed_at IS NULL OR followup_mailed_at <= ?) ORDER BY followup_mail_due LIMIT ?")
                .params(now, mailedBefore, limit)
                .query(ChatSessionRow.class)
                .list();
    }

    public boolean claimFollowupMail(long id, LocalDateTime due, LocalDateTime now) {
        return jdbc.sql(
                                "UPDATE chat_session SET followup_mail_due = NULL, followup_mailed_at = ?, version = version + 1"
                                        + " WHERE id = ? AND followup_mail_due = ?")
                        .params(now, id, due)
                        .update()
                == 1;
    }

    /** 已登录联系人的会话：有没送达的坐席消息，买家离开够久，且不在去重间隔内。 */
    public List<ChatSessionRow> offlineReplies(
            LocalDateTime seenBefore, LocalDateTime mailedBefore, LocalDateTime repliedAfter, int limit) {
        return jdbc.sql("SELECT " + COLS + " FROM chat_session WHERE last_agent_at >= ? AND contact_id IS NOT NULL"
                        + " AND anonymized_at IS NULL AND last_agent_seq > buyer_seen_seq"
                        + " AND last_agent_seq > offline_mail_seq AND COALESCE(buyer_seen_at, created_at) <= ?"
                        + " AND (offline_mailed_at IS NULL OR offline_mailed_at <= ?) ORDER BY last_agent_at LIMIT ?")
                .params(repliedAfter, seenBefore, mailedBefore, limit)
                .query(ChatSessionRow.class)
                .list();
    }

    /** mailedAt 为 null 表示只记“已看过”，不占去重间隔（联系人没有可用邮箱）。 */
    public boolean claimOfflineMail(long id, int fromSeq, int toSeq, LocalDateTime mailedAt) {
        return jdbc.sql("UPDATE chat_session SET offline_mail_seq = ?,"
                                + " offline_mailed_at = COALESCE(?, offline_mailed_at), version = version + 1"
                                + " WHERE id = ? AND offline_mail_seq = ?")
                        .params(toSeq, mailedAt, id, fromSeq)
                        .update()
                == 1;
    }

    public long countFollowup() {
        return jdbc.sql("SELECT COUNT(*) FROM chat_session WHERE needs_followup = 1")
                .query(Long.class)
                .single();
    }

    /** @param oldest 其中最早置待跟进的时间；没有为 null */
    public record PendingRow(long sessions, LocalDateTime oldest) {}

    /** 待跟进从置上算起早于 before 的：followup_at 每来一条留言就顺延，所以按会话事件里最近一次置上的时间算。 */
    public PendingRow pendingSince(LocalDateTime before) {
        return jdbc.sql("SELECT COUNT(*) AS sessions, MIN(t.since) AS oldest FROM (SELECT (SELECT MAX(e.created_at)"
                        + " FROM chat_event e WHERE e.session_id = s.id AND e.type = 'FOLLOWUP' AND e.reason <> 'CLEARED')"
                        + " AS since FROM chat_session s WHERE s.needs_followup = 1 AND s.anonymized_at IS NULL) t"
                        + " WHERE t.since <= ?")
                .param(before)
                .query(PendingRow.class)
                .single();
    }

    // ---------------------------------------------------------------- 留存

    /** 没有商机、没有联系人的会话；匿名化过的（联系人已清空）留作统计，不在内。 */
    public List<Long> anonymousBefore(LocalDateTime cutoff, int limit) {
        return jdbc.sql("SELECT id FROM chat_session WHERE anonymized_at IS NULL AND opportunity_no IS NULL"
                        + " AND contact_id IS NULL AND last_activity_at < ? ORDER BY last_activity_at LIMIT ?")
                .params(cutoff, limit)
                .query(Long.class)
                .list();
    }

    /** 登录过、没有商机、还没匿名化的会话；有商机的随商机，由 b2b 调匿名化接口。 */
    public List<Long> contactOnlyBefore(LocalDateTime cutoff, int limit) {
        return jdbc.sql("SELECT id FROM chat_session WHERE anonymized_at IS NULL AND opportunity_no IS NULL"
                        + " AND contact_id IS NOT NULL AND last_activity_at < ? ORDER BY last_activity_at LIMIT ?")
                .params(cutoff, limit)
                .query(Long.class)
                .list();
    }

    public void delete(long id) {
        jdbc.sql("DELETE FROM chat_session WHERE id = ?").param(id).update();
    }

    // ---------------------------------------------------------------- 后台查询

    public List<ChatSessionRow> list(String where, List<Object> params, String order, int size, long offset) {
        List<Object> all = new ArrayList<>(params);
        all.add(size);
        all.add(offset);
        return jdbc.sql("SELECT " + COLS + " FROM chat_session WHERE " + where + " ORDER BY " + order
                        + " LIMIT ? OFFSET ?")
                .params(all)
                .query(ChatSessionRow.class)
                .list();
    }

    public long count(String where, List<Object> params) {
        return jdbc.sql("SELECT COUNT(*) FROM chat_session WHERE " + where)
                .params(params)
                .query(Long.class)
                .single();
    }
}
