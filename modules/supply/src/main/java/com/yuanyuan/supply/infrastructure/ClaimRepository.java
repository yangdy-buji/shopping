package com.yuanyuan.supply.infrastructure;

import static com.yuanyuan.supply.infrastructure.Db.instant;
import static com.yuanyuan.supply.infrastructure.Db.utc;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** 向供应商的索赔 supply_claim（S6 建草稿，S9 提交与跟踪）。claim_no 唯一（= 售后单号）。 */
@Repository
public class ClaimRepository {

    private final JdbcClient jdbc;

    public ClaimRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public record ClaimDraft(
            long id,
            String claimNo,
            long supplierId,
            long poId,
            String aftersaleNo,
            String type,
            String reasonCode,
            String lineItemsJson,
            BigDecimal requestedAmount,
            String currency) {}

    /** 插入草稿；claim_no 重复时什么也不做，返回是否新建。 */
    public boolean insertDraft(ClaimDraft c, Instant now) {
        return jdbc.sql("""
                        INSERT IGNORE INTO supply_claim (id, claim_no, supplier_id, po_id, aftersale_no, type, reason_code,
                          line_items, status, requested_amount, currency, version, created_at, updated_at)
                        VALUES (:id, :no, :sup, :po, :as, :type, :reason, :lines, 'DRAFT', :amount, :cur, 0, :now, :now)""")
                        .param("id", c.id())
                        .param("no", c.claimNo())
                        .param("sup", c.supplierId())
                        .param("po", c.poId())
                        .param("as", c.aftersaleNo())
                        .param("type", c.type())
                        .param("reason", c.reasonCode())
                        .param("lines", c.lineItemsJson())
                        .param("amount", c.requestedAmount())
                        .param("cur", c.currency())
                        .param("now", utc(now))
                        .update()
                > 0;
    }

    // ---------------------------------------------------------------- S9 提交与跟踪

    public record ClaimRow(
            long id,
            String claimNo,
            long supplierId,
            long poId,
            String aftersaleNo,
            String type,
            String reasonCode,
            String lineItemsJson,
            String extClaimId,
            String status,
            BigDecimal requestedAmount,
            BigDecimal settledAmount,
            String currency,
            Instant submittedAt,
            Instant deadlineAt,
            String extStatus,
            Instant extUpdatedAt,
            Instant lastSyncedAt,
            Instant settledAt,
            String settlementType,
            String evidenceJson,
            String note,
            boolean offline,
            int version,
            Instant createdAt) {}

    private static final String COLS = "id, claim_no, supplier_id, po_id, aftersale_no, type, reason_code, line_items,"
            + " ext_claim_id, status, requested_amount, settled_amount, currency, submitted_at, deadline_at, ext_status,"
            + " ext_updated_at, last_synced_at, settled_at, settlement_type, evidence, note, offline, version, created_at";

    private static ClaimRow row(java.sql.ResultSet rs, int i) throws java.sql.SQLException {
        return new ClaimRow(
                rs.getLong("id"),
                rs.getString("claim_no"),
                rs.getLong("supplier_id"),
                rs.getLong("po_id"),
                rs.getString("aftersale_no"),
                rs.getString("type"),
                rs.getString("reason_code"),
                rs.getString("line_items"),
                rs.getString("ext_claim_id"),
                rs.getString("status"),
                rs.getBigDecimal("requested_amount"),
                rs.getBigDecimal("settled_amount"),
                rs.getString("currency"),
                instant(rs, "submitted_at"),
                instant(rs, "deadline_at"),
                rs.getString("ext_status"),
                instant(rs, "ext_updated_at"),
                instant(rs, "last_synced_at"),
                instant(rs, "settled_at"),
                rs.getString("settlement_type"),
                rs.getString("evidence"),
                rs.getString("note"),
                rs.getInt("offline") == 1,
                rs.getInt("version"),
                instant(rs, "created_at"));
    }

    public Optional<ClaimRow> find(String claimNo) {
        return jdbc.sql("SELECT " + COLS + " FROM supply_claim WHERE claim_no = ?")
                .param(claimNo)
                .query(ClaimRepository::row)
                .optional();
    }

    public Optional<ClaimRow> findByExtId(long supplierId, String extClaimId) {
        return jdbc.sql("SELECT " + COLS + " FROM supply_claim WHERE supplier_id = ? AND ext_claim_id = ?")
                .params(supplierId, extClaimId)
                .query(ClaimRepository::row)
                .optional();
    }

    public List<ClaimRow> list(String status, int limit) {
        String where = status == null ? "" : " WHERE status = :status";
        JdbcClient.StatementSpec spec = jdbc.sql("SELECT " + COLS + " FROM supply_claim" + where
                        + " ORDER BY deadline_at IS NULL, deadline_at, created_at DESC LIMIT :limit")
                .param("limit", limit);
        if (status != null) {
            spec = spec.param("status", status);
        }
        return spec.query(ClaimRepository::row).list();
    }

    /** 补截止时间：草稿建立时间 + 时限（秒）；已有的不改。 */
    public int fillDeadlines(long withinSeconds) {
        return jdbc.sql("UPDATE supply_claim SET deadline_at = DATE_ADD(created_at, INTERVAL ? SECOND)"
                        + " WHERE deadline_at IS NULL")
                .param(withinSeconds)
                .update();
    }

    /** 截止前（at 之前截止）仍是草稿的索赔。 */
    public List<ClaimRow> draftsDueBefore(Instant at, int limit) {
        return jdbc.sql("SELECT " + COLS + " FROM supply_claim WHERE status = 'DRAFT' AND deadline_at IS NOT NULL"
                        + " AND deadline_at < ? ORDER BY deadline_at LIMIT ?")
                .params(utc(at), limit)
                .query(ClaimRepository::row)
                .list();
    }

    /** 需要同步的在途索赔：有供应商单号、未终结、从未同步或上次同步早于 before。 */
    public List<ClaimRow> dueForSync(Instant before, int limit) {
        return jdbc.sql("SELECT " + COLS + " FROM supply_claim WHERE status IN ('SUBMITTED', 'PROCESSING', 'APPROVED')"
                        + " AND ext_claim_id IS NOT NULL AND offline = 0 AND (last_synced_at IS NULL OR last_synced_at < ?)"
                        + " ORDER BY last_synced_at IS NOT NULL, last_synced_at LIMIT ?")
                .params(utc(before), limit)
                .query(ClaimRepository::row)
                .list();
    }

    /** 提交成功写回（DRAFT → SUBMITTED，version 条件）。 */
    public int markSubmitted(
            long id,
            int version,
            String type,
            String reasonCode,
            String extClaimId,
            String extStatus,
            BigDecimal requested,
            String evidenceJson,
            String note,
            Instant now) {
        return jdbc.sql("""
                        UPDATE supply_claim SET status = 'SUBMITTED', type = ?, reason_code = ?, ext_claim_id = ?, ext_status = ?,
                          requested_amount = ?, evidence = ?, note = ?, submitted_at = ?, last_synced_at = ?, version = version + 1,
                          updated_at = ?
                        WHERE id = ? AND version = ? AND status = 'DRAFT'""")
                .params(
                        type,
                        reasonCode,
                        extClaimId,
                        extStatus,
                        requested,
                        evidenceJson,
                        note,
                        utc(now),
                        utc(now),
                        utc(now),
                        id,
                        version)
                .update();
    }

    /** 状态推进（version 条件）；extUpdatedAt / settledAmount 可空。 */
    public int move(
            long id,
            int version,
            String status,
            String extStatus,
            Instant extUpdatedAt,
            BigDecimal settledAmount,
            Instant now) {
        return jdbc.sql("""
                        UPDATE supply_claim SET status = ?, ext_status = COALESCE(?, ext_status),
                          ext_updated_at = COALESCE(?, ext_updated_at), settled_amount = COALESCE(?, settled_amount),
                          last_synced_at = ?, version = version + 1, updated_at = ?
                        WHERE id = ? AND version = ?""")
                .params(status, extStatus, utc(extUpdatedAt), settledAmount, utc(now), utc(now), id, version)
                .update();
    }

    /** 只记同步时间（状态没变）；needsSync = true 时清空同步时间，下一轮立即同步（webhook 只带状态，要取金额）。 */
    public void touchSync(long id, Instant at, boolean needsSync) {
        jdbc.sql("UPDATE supply_claim SET last_synced_at = ?, updated_at = ? WHERE id = ?")
                .params(needsSync ? null : utc(at), utc(at), id)
                .update();
    }

    /** 记一次结算事件（只成功一次：settled_at 为空才写）。 */
    public int markSettled(long id, String settlementType, Instant now) {
        return jdbc.sql("UPDATE supply_claim SET settled_at = ?, settlement_type = ?, updated_at = ?"
                        + " WHERE id = ? AND settled_at IS NULL")
                .params(utc(now), settlementType, utc(now), id)
                .update();
    }

    /** 驳回后申诉再处理：清掉结算标记，以便最终结果再发一次。 */
    public void clearSettled(long id, Instant now) {
        jdbc.sql("UPDATE supply_claim SET settled_at = NULL, settlement_type = NULL, updated_at = ? WHERE id = ?"
                        + " AND settlement_type = 'REJECTED'")
                .params(utc(now), id)
                .update();
    }

    /** 线下登记结果（DRAFT / SUBMITTED → APPROVED / REJECTED）。 */
    public int recordOffline(long id, int version, String status, BigDecimal settled, String note, Instant now) {
        return jdbc.sql("""
                        UPDATE supply_claim SET status = ?, settled_amount = ?, note = ?, offline = 1,
                          submitted_at = COALESCE(submitted_at, ?), version = version + 1, updated_at = ?
                        WHERE id = ? AND version = ? AND status IN ('DRAFT', 'SUBMITTED')""")
                .params(status, settled, note, utc(now), utc(now), id, version)
                .update();
    }

    public long countByStatus(String status) {
        return jdbc.sql("SELECT COUNT(*) FROM supply_claim WHERE status = ?")
                .param(status)
                .query(Long.class)
                .single();
    }

    /** 某连接全部索赔的单号与供应商索赔单 id（对账判断 WALLET_ONLY）。 */
    public List<String[]> refsOfConnection(String connectionId) {
        return jdbc.sql(
                        "SELECT c.claim_no, c.ext_claim_id FROM supply_claim c JOIN supply_purchase_order p ON p.id = c.po_id"
                                + " WHERE p.connection_id = ?")
                .param(connectionId)
                .query((rs, i) -> new String[] {rs.getString(1), rs.getString(2)})
                .list();
    }

    /** 某连接在 [from, to) 结算、退回余额的索赔：claim_no、ext_claim_id、settled_amount。 */
    public List<ClaimRow> refundedToBalance(String connectionId, Instant from, Instant to) {
        return jdbc.sql("SELECT " + COLS.replace(", ", ", c.").replaceFirst("^id", "c.id")
                        + " FROM supply_claim c JOIN supply_purchase_order p ON p.id = c.po_id WHERE p.connection_id = ?"
                        + " AND c.settlement_type = 'REFUND_TO_BALANCE' AND c.settled_at >= ? AND c.settled_at < ?")
                .params(connectionId, utc(from), utc(to))
                .query(ClaimRepository::row)
                .list();
    }
}
