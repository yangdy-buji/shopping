package com.yuanyuan.chat.infrastructure;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** chat_session 的读写。买家在线与邮件去重列不在整行更新里（各有条件更新）。 */
@Repository
public class ChatSessionRepository {

    private static final String COLS =
            "id, biz_code, visitor_id, contact_id, status, language, page, listing_slug, list_slugs, agent_id, agent_name,"
                    + " last_seq, buyer_msg_count, last_buyer_seq, last_agent_seq, last_reply_seq, last_buyer_at, last_agent_at,"
                    + " last_activity_at, unanswered_since, wait_deadline_at, auto_hold_until, unresolved_count, card_round,"
                    + " contact_submitted, opportunity_no, needs_followup, followup_reason, followup_at, followup_mail_due,"
                    + " followup_mailed_at, buyer_seen_at, buyer_seen_seq, offline_mail_seq, offline_mailed_at, closed_at,"
                    + " close_reason, reopen_until, anonymized_at, version, created_at, updated_at";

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
                        + " list_slugs, last_activity_at, buyer_seen_at, created_at, updated_at)"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")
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
                        r.buyerSeenAt,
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
                                + " last_agent_at = ?, last_activity_at = ?, unanswered_since = ?, wait_deadline_at = ?,"
                                + " auto_hold_until = ?, unresolved_count = ?, card_round = ?, contact_submitted = ?,"
                                + " opportunity_no = ?, needs_followup = ?, followup_reason = ?, followup_at = ?,"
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
                        r.unansweredSince,
                        r.waitDeadlineAt,
                        r.autoHoldUntil,
                        r.unresolvedCount,
                        r.cardRound,
                        r.contactSubmitted,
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

    /** 访客或联系人最近的会话；已登录时，访客的会话只取没绑定联系人或绑定的就是该联系人的。open 为 false 取已关闭而仍可继续的。 */
    public Optional<ChatSessionRow> latest(Long visitorId, Long contactId, boolean open, LocalDateTime now) {
        List<String> owner = new ArrayList<>();
        List<Object> params = new ArrayList<>();
        if (visitorId != null) {
            if (contactId == null) {
                owner.add("visitor_id = ?");
                params.add(visitorId);
            } else {
                owner.add("(visitor_id = ? AND (contact_id IS NULL OR contact_id = ?))");
                params.add(visitorId);
                params.add(contactId);
            }
        }
        if (contactId != null) {
            owner.add("contact_id = ?");
            params.add(contactId);
        }
        if (owner.isEmpty()) {
            return Optional.empty();
        }
        String state = "status <> 'CLOSED'";
        if (!open) {
            state = "status = 'CLOSED' AND reopen_until > ?";
            params.add(now);
        }
        return jdbc.sql("SELECT " + COLS + " FROM chat_session WHERE (" + String.join(" OR ", owner) + ") AND " + state
                        + " AND anonymized_at IS NULL ORDER BY last_activity_at DESC, id DESC LIMIT 1")
                .params(params)
                .query(ChatSessionRow.class)
                .optional();
    }

    public int bindVisitorSessions(long visitorId, long contactId, LocalDateTime now) {
        return jdbc.sql("UPDATE chat_session SET contact_id = ?, version = version + 1, updated_at = ?"
                        + " WHERE visitor_id = ? AND contact_id IS NULL AND anonymized_at IS NULL")
                .params(contactId, now, visitorId)
                .update();
    }

    /** 联系人名下的会话，以及这些访客还没绑定联系人的会话。 */
    public List<Long> idsOfContact(long contactId, List<Long> visitorIds) {
        return jdbc.sql("SELECT id FROM chat_session WHERE anonymized_at IS NULL AND (contact_id = :c"
                        + " OR (contact_id IS NULL AND visitor_id IN (:v)))")
                .param("c", contactId)
                .param("v", visitorIds.isEmpty() ? List.of(-1L) : visitorIds)
                .query(Long.class)
                .list();
    }

    // ---------------------------------------------------------------- 买家在线

    /** 不动 version：在线不是会话状态变化。 */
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

    // ---------------------------------------------------------------- 留存

    /** 没有商机、没有联系人的会话；匿名化过的（联系人已清空）留作统计，不在内。 */
    public List<Long> anonymousBefore(LocalDateTime cutoff, int limit) {
        return jdbc.sql("SELECT id FROM chat_session WHERE anonymized_at IS NULL AND opportunity_no IS NULL"
                        + " AND contact_id IS NULL AND last_activity_at < ? ORDER BY last_activity_at LIMIT ?")
                .params(cutoff, limit)
                .query(Long.class)
                .list();
    }

    /** 有商机或有联系人、还没匿名化的会话。 */
    public List<Long> retainedBefore(LocalDateTime cutoff, int limit) {
        return jdbc.sql("SELECT id FROM chat_session WHERE anonymized_at IS NULL"
                        + " AND (opportunity_no IS NOT NULL OR contact_id IS NOT NULL) AND last_activity_at < ?"
                        + " ORDER BY last_activity_at LIMIT ?")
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
