package com.yuanyuan.b2b.infrastructure;

import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** b2b_opportunity、b2b_opportunity_event 的读写。 */
@Repository("b2bOpportunityRepository")
public class OpportunityRepository {

    private static final String COLS =
            "id, opportunity_no, contact_id, company_id, status, queue, type, owner_id, source, market,"
                    + " category_id, chat_session_id, merged_into, version, created_at";

    public record OpportunityRow(
            long id,
            String opportunityNo,
            long contactId,
            long companyId,
            String status,
            String queue,
            String type,
            Long ownerId,
            String source,
            String market,
            Long categoryId,
            Long chatSessionId,
            Long mergedInto,
            int version,
            LocalDateTime createdAt) {}

    public record NewOpportunity(
            long id,
            String opportunityNo,
            long contactId,
            long companyId,
            String queue,
            String type,
            Long ownerId,
            String source,
            String market,
            Long categoryId,
            Long chatSessionId) {}

    private final JdbcClient jdbc;

    public OpportunityRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** 同一会话已有商机由唯一键抛 DuplicateKeyException。 */
    public void insert(NewOpportunity o, LocalDateTime now) {
        jdbc.sql(
                        "INSERT INTO b2b_opportunity (id, opportunity_no, contact_id, company_id, status, queue, type, owner_id,"
                                + " source, market, category_id, chat_session_id, last_activity_at, version, created_at, updated_at)"
                                + " VALUES (?, ?, ?, ?, 'NEW', ?, ?, ?, ?, ?, ?, ?, ?, 0, ?, ?)")
                .params(
                        o.id(),
                        o.opportunityNo(),
                        o.contactId(),
                        o.companyId(),
                        o.queue(),
                        o.type(),
                        o.ownerId(),
                        o.source(),
                        o.market(),
                        o.categoryId(),
                        o.chatSessionId(),
                        now,
                        now,
                        now)
                .update();
    }

    public Optional<Long> findIdByChatSession(long chatSessionId) {
        return jdbc.sql("SELECT id FROM b2b_opportunity WHERE chat_session_id = ?")
                .param(chatSessionId)
                .query(Long.class)
                .optional();
    }

    public Optional<OpportunityRow> lock(long id) {
        return jdbc.sql("SELECT " + COLS + " FROM b2b_opportunity WHERE id = ? FOR UPDATE")
                .param(id)
                .query(OpportunityRow.class)
                .optional();
    }

    public Optional<OpportunityRow> findByNo(String opportunityNo) {
        return jdbc.sql("SELECT " + COLS + " FROM b2b_opportunity WHERE opportunity_no = ?")
                .param(opportunityNo)
                .query(OpportunityRow.class)
                .optional();
    }

    /** 同一会话的询盘所在、没被合并的商机（含没占用会话号的），新的在前。当前读并锁行，调用方已锁会话原来的那条。 */
    public List<OpportunityRow> lockByInquiryChat(long chatSessionId) {
        // 分两步：锁定读不作用于子查询，写成一条会读到事务开始时的快照
        List<Long> ids = jdbc.sql("SELECT opportunity_id FROM b2b_inquiry WHERE chat_session_id = ? FOR SHARE")
                .param(chatSessionId)
                .query(Long.class)
                .list();
        return ids.isEmpty()
                ? List.of()
                : jdbc.sql("SELECT " + COLS + " FROM b2b_opportunity WHERE id IN (:ids) AND merged_into IS NULL"
                                + " ORDER BY created_at DESC, id DESC FOR UPDATE")
                        .param("ids", new HashSet<>(ids))
                        .query(OpportunityRow.class)
                        .list();
    }

    /** OTHER 队列升为 SALES（销售类询盘并进来）；已有负责人、类目的不动。不在 OTHER 队列返回 0。 */
    public int moveToSales(long id, String type, Long ownerId, Long categoryId, LocalDateTime now) {
        return jdbc.sql("UPDATE b2b_opportunity SET queue = 'SALES', type = ?, owner_id = COALESCE(owner_id, ?),"
                        + " category_id = COALESCE(category_id, ?), version = version + 1, updated_at = ?"
                        + " WHERE id = ? AND queue = 'OTHER'")
                .params(type, ownerId, categoryId, now, id)
                .update();
    }

    /** 内部信的先后：按库里的毫秒时间，同一毫秒再按 id（新商机取商机行、升队列取时间线那一行）。 */
    public record MailPoint(LocalDateTime at, long id) {}

    /** 商机升队列那一刻；合并后时间线改挂到保留的商机，按原商机找。每条商机最多升一次。 */
    public Optional<MailPoint> movedToSalesAt(OpportunityRow o) {
        return jdbc.sql("SELECT created_at AS at, id FROM b2b_opportunity_event"
                        + " WHERE opportunity_id IN (?, ?) AND type = 'QUEUE'"
                        + " AND COALESCE(origin_opportunity_id, opportunity_id) = ? ORDER BY created_at, id LIMIT 1")
                .params(o.id(), o.mergedInto() == null ? o.id() : o.mergedInto(), o.id())
                .query(MailPoint.class)
                .optional();
    }

    /** 该联系人从 from 到 upTo（含它自己，不含排在它后面的）该发的内部信数：新商机与升队列各算一封。 */
    public long mailsOfContact(long contactId, LocalDateTime from, MailPoint upTo) {
        long created = jdbc.sql("SELECT COUNT(*) FROM b2b_opportunity WHERE contact_id = ? AND created_at >= ?"
                        + " AND (created_at < ? OR (created_at = ? AND id <= ?))")
                .params(contactId, from, upTo.at(), upTo.at(), upTo.id())
                .query(Long.class)
                .single();
        long moved = jdbc.sql(
                        "SELECT COUNT(*) FROM b2b_opportunity_event e JOIN b2b_opportunity o ON o.id = e.opportunity_id"
                                + " WHERE o.contact_id = ? AND e.type = 'QUEUE' AND e.created_at >= ?"
                                + " AND (e.created_at < ? OR (e.created_at = ? AND e.id <= ?))")
                .params(contactId, from, upTo.at(), upTo.at(), upTo.id())
                .query(Long.class)
                .single();
        return created + moved;
    }

    /** 同一类、同一对象只记一次（监听器补投时不重复）。 */
    public void insertEventOnce(long id, long opportunityId, String type, long refId, String meta, LocalDateTime now) {
        jdbc.sql("INSERT INTO b2b_opportunity_event (id, opportunity_id, type, actor_type, ref_id, meta, created_at)"
                        + " SELECT ?, ?, ?, 'SYSTEM', ?, ?, ? FROM DUAL WHERE NOT EXISTS (SELECT 1 FROM b2b_opportunity_event"
                        + " WHERE opportunity_id = ? AND type = ? AND ref_id = ? AND JSON_CONTAINS(meta, ?))")
                .params(id, opportunityId, type, refId, meta, now, opportunityId, type, refId, meta)
                .update();
    }

    /** 聊天时间线：同一会话同一动作每个整点小时只记一条（调用方已锁商机行）。 */
    public void insertChatEventHourly(
            long id, long opportunityId, long sessionId, String action, String meta, LocalDateTime at) {
        LocalDateTime hour = at.truncatedTo(ChronoUnit.HOURS);
        jdbc.sql(
                        "INSERT INTO b2b_opportunity_event (id, opportunity_id, type, actor_type, ref_id, meta, created_at)"
                                + " SELECT ?, ?, 'CHAT', 'SYSTEM', ?, ?, ? FROM DUAL WHERE NOT EXISTS (SELECT 1 FROM"
                                + " b2b_opportunity_event WHERE opportunity_id = ? AND type = 'CHAT' AND ref_id = ?"
                                + " AND JSON_UNQUOTE(JSON_EXTRACT(meta, '$.action')) = ? AND created_at >= ? AND created_at < ?)")
                .params(
                        id,
                        opportunityId,
                        sessionId,
                        meta,
                        at,
                        opportunityId,
                        sessionId,
                        action,
                        hour,
                        hour.plusHours(1))
                .update();
    }

    /** 记一次往来（不升版本：不与后台正在编辑的人冲突）。 */
    public void touch(long id, LocalDateTime now) {
        jdbc.sql(
                        "UPDATE b2b_opportunity SET last_activity_at = GREATEST(last_activity_at, ?), updated_at = ? WHERE id = ?")
                .params(now, now, id)
                .update();
    }

    /** 时间线。meta 不得含个人信息，文字一律放 note（密文）。 */
    public void insertEvent(
            long id,
            long opportunityId,
            String type,
            String actorType,
            Long actorId,
            Long refId,
            String fromStatus,
            String toStatus,
            String meta,
            byte[] note,
            LocalDateTime now) {
        jdbc.sql(
                        "INSERT INTO b2b_opportunity_event (id, opportunity_id, type, actor_type, actor_id, ref_id, from_status,"
                                + " to_status, meta, note_cipher, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")
                .params(id, opportunityId, type, actorType, actorId, refId, fromStatus, toStatus, meta, note, now)
                .update();
    }
}
