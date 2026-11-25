package com.yuanyuan.b2b.infrastructure;

import java.time.LocalDateTime;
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
