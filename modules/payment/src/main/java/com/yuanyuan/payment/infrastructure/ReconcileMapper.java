package com.yuanyuan.payment.infrastructure;

import com.yuanyuan.payment.infrastructure.RefundRows.PayFlowRow;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 渠道日对账（切片 P A18）：批次、明细、差异与 pay_flow 的对账标记。 */
@Mapper
public interface ReconcileMapper {

    /** 渠道日结算批次。 */
    class BatchRow {
        public Long id;
        public String provider;
        public LocalDate settleDate;
        public Integer lineCount;
        public String status;
        public Integer diffCount;
        public Integer autoCount;
        public String failCode;
        public LocalDateTime fetchedAt;
        public LocalDateTime reconciledAt;
        public LocalDateTime createdAt;
        public LocalDateTime updatedAt;
    }

    /** 渠道结算明细。 */
    class LineRow {
        public Long id;
        public Long batchId;
        public String provider;
        public String channelRef;
        public String balanceTxnId;
        public String type;
        public String category;
        public BigDecimal grossAmount;
        public BigDecimal feeAmount;
        public BigDecimal netAmount;
        public String currency;
        public String matchStatus;
        public LocalDateTime occurredAt;
        public LocalDateTime createdAt;
    }

    /** 对账差异。 */
    class DiffRow {
        public Long id;
        public String source;
        public String provider;
        public Long batchId;
        public LocalDate bizDate;
        public String diffType;
        public String flowType;
        public String channelRef;
        public String balanceTxnId;
        public String flowNo;
        public BigDecimal channelAmount;
        public BigDecimal localAmount;
        public String currency;
        public String status;
        public LocalDate recheckOn;
        public Long ownerId;
        public LocalDateTime dueAt;
        public String note;
        public String proposedStatus;
        public String resolution;
        public Long resolvedBy;
        public Long approvedBy;
        public LocalDateTime requestedAt;
        public LocalDateTime resolvedAt;
        public LocalDateTime createdAt;
        public LocalDateTime updatedAt;
        public Integer version;
    }

    // ---------------------------------------------------------------- 批次与明细

    @Insert("""
            INSERT IGNORE INTO settlement_batch (id, provider, settle_date, line_count, status, diff_count, auto_count,
              created_at, updated_at) VALUES (#{id}, #{provider}, #{day}, 0, 'FETCHING', 0, 0, #{now}, #{now})
            """)
    int insertBatchIgnore(
            @Param("id") long id,
            @Param("provider") String provider,
            @Param("day") LocalDate day,
            @Param("now") LocalDateTime now);

    @Select("SELECT * FROM settlement_batch WHERE provider = #{provider} AND settle_date = #{day}")
    BatchRow findBatch(@Param("provider") String provider, @Param("day") LocalDate day);

    @Select("SELECT * FROM settlement_batch WHERE provider = #{provider} AND settle_date = #{day} FOR UPDATE")
    BatchRow lockBatch(@Param("provider") String provider, @Param("day") LocalDate day);

    @Update("""
            UPDATE settlement_batch SET status = #{status}, line_count = #{lines}, diff_count = #{diffs}, auto_count = #{autos},
              fail_code = #{failCode}, fetched_at = COALESCE(#{fetchedAt}, fetched_at), reconciled_at = #{reconciledAt},
              updated_at = #{now} WHERE id = #{id}
            """)
    int updateBatch(
            @Param("id") long id,
            @Param("status") String status,
            @Param("lines") int lines,
            @Param("diffs") int diffs,
            @Param("autos") int autos,
            @Param("failCode") String failCode,
            @Param("fetchedAt") LocalDateTime fetchedAt,
            @Param("reconciledAt") LocalDateTime reconciledAt,
            @Param("now") LocalDateTime now);

    @Select("""
            <script>SELECT * FROM settlement_batch WHERE 1 = 1
            <if test='provider != null'> AND provider = #{provider}</if>
            ORDER BY settle_date DESC, id DESC LIMIT #{limit} OFFSET #{offset}</script>
            """)
    List<BatchRow> batches(@Param("provider") String provider, @Param("limit") int limit, @Param("offset") long offset);

    @Select("""
            <script>SELECT COUNT(*) FROM settlement_batch WHERE 1 = 1
            <if test='provider != null'> AND provider = #{provider}</if></script>
            """)
    long countBatches(@Param("provider") String provider);

    /** 重跑：清掉本批明细（差异按唯一键保留已处置的）。 */
    @Delete("DELETE FROM settlement_line WHERE batch_id = #{batchId}")
    int deleteLines(@Param("batchId") long batchId);

    @Insert("""
            INSERT IGNORE INTO settlement_line (id, batch_id, provider, channel_ref, balance_txn_id, type, category, gross_amount,
              fee_amount, net_amount, currency, match_status, occurred_at, created_at) VALUES (#{l.id}, #{l.batchId}, #{l.provider},
              #{l.channelRef}, #{l.balanceTxnId}, #{l.type}, #{l.category}, #{l.grossAmount}, #{l.feeAmount}, #{l.netAmount},
              #{l.currency}, #{l.matchStatus}, #{l.occurredAt}, #{l.createdAt})
            """)
    int insertLine(@Param("l") LineRow row);

    @Update("UPDATE settlement_line SET match_status = #{status} WHERE id = #{id}")
    int markLine(@Param("id") long id, @Param("status") String status);

    @Select("SELECT * FROM settlement_line WHERE batch_id = #{batchId} ORDER BY occurred_at, id")
    List<LineRow> lines(@Param("batchId") long batchId);

    // ---------------------------------------------------------------- 本地流水

    @Select("SELECT * FROM pay_flow WHERE provider = #{provider} AND channel_ref = #{ref} AND type = #{type}")
    PayFlowRow findFlow(
            @Param("provider") String provider, @Param("ref") String channelRef, @Param("type") String type);

    @Update("UPDATE pay_flow SET reconciled = 1 WHERE flow_no = #{flowNo} AND reconciled = 0")
    int markReconciled(@Param("flowNo") String flowNo);

    /** 对账日内写入、仍未对平的本地流水（线下退款等非渠道流水不在此 provider 下）。收付通的分账不在微信交易账单里，不参与。 */
    @Select("""
            SELECT * FROM pay_flow WHERE provider = #{provider} AND reconciled = 0
              AND occurred_at >= #{from} AND occurred_at < #{to}
              AND NOT (type = 'SELLER_TRANSFER' AND provider = 'wechatpay-ecommerce') ORDER BY id
            """)
    List<PayFlowRow> unreconciledFlows(
            @Param("provider") String provider, @Param("from") LocalDateTime from, @Param("to") LocalDateTime to);

    // ---------------------------------------------------------------- 差异

    @Insert("""
            INSERT IGNORE INTO reconcile_diff (id, source, provider, batch_id, biz_date, diff_type, flow_type, channel_ref,
              balance_txn_id, flow_no, channel_amount, local_amount, currency, status, recheck_on, due_at, note, resolved_at,
              created_at, updated_at, version) VALUES (#{d.id}, 'CHANNEL', #{d.provider}, #{d.batchId}, #{d.bizDate}, #{d.diffType},
              #{d.flowType}, #{d.channelRef}, #{d.balanceTxnId}, #{d.flowNo}, #{d.channelAmount}, #{d.localAmount}, #{d.currency},
              #{d.status}, #{d.recheckOn}, #{d.dueAt}, #{d.note}, #{d.resolvedAt}, #{d.createdAt}, #{d.createdAt}, 0)
            """)
    int insertDiffIgnore(@Param("d") DiffRow row);

    /** 重跑同一天：未处置的差异（待次日复核、待处理）先删除再重算；已自动补单、待复核与已处置的保留。 */
    @Delete("""
            DELETE FROM reconcile_diff WHERE provider = #{provider} AND biz_date = #{day}
              AND status IN ('PENDING_NEXT_DAY', 'OPEN') AND resolved_by IS NULL
            """)
    int deleteOpenDiffs(@Param("provider") String provider, @Param("day") LocalDate day);

    @Select("""
            SELECT * FROM reconcile_diff WHERE provider = #{provider} AND status = 'PENDING_NEXT_DAY'
              AND recheck_on <= #{day} ORDER BY id
            """)
    List<DiffRow> dueRechecks(@Param("provider") String provider, @Param("day") LocalDate day);

    @Update("""
            UPDATE reconcile_diff SET status = #{status}, note = #{note}, due_at = #{dueAt}, resolved_at = #{resolvedAt},
              updated_at = #{now}, version = version + 1 WHERE id = #{id} AND status = 'PENDING_NEXT_DAY'
            """)
    int settleRecheck(
            @Param("id") long id,
            @Param("status") String status,
            @Param("note") String note,
            @Param("dueAt") LocalDateTime dueAt,
            @Param("resolvedAt") LocalDateTime resolvedAt,
            @Param("now") LocalDateTime now);

    @Select("SELECT * FROM reconcile_diff WHERE id = #{id}")
    DiffRow findDiff(@Param("id") long id);

    @Select("SELECT * FROM reconcile_diff WHERE id = #{id} FOR UPDATE")
    DiffRow lockDiff(@Param("id") long id);

    /** 手工处置发起：OPEN → RESOLVING。 */
    @Update("""
            UPDATE reconcile_diff SET status = 'RESOLVING', proposed_status = #{proposed}, resolution = #{resolution},
              resolved_by = #{operator}, requested_at = #{now}, approved_by = NULL, updated_at = #{now}, version = version + 1
            WHERE id = #{id} AND status = 'OPEN'
            """)
    int requestResolve(
            @Param("id") long id,
            @Param("proposed") String proposed,
            @Param("resolution") String resolution,
            @Param("operator") long operator,
            @Param("now") LocalDateTime now);

    /** 复核：通过 → 提议状态（RESOLVED / IGNORED）；驳回 → 回到 OPEN（处置记录清空，发起人留在 note）。 */
    @Update("""
            UPDATE reconcile_diff SET status = #{status}, approved_by = #{approver}, resolved_at = #{resolvedAt}, note = #{note},
              resolved_by = CASE WHEN #{status} = 'OPEN' THEN NULL ELSE resolved_by END,
              updated_at = #{now}, version = version + 1
            WHERE id = #{id} AND status = 'RESOLVING' AND resolved_by <> #{reviewer}
            """)
    int review(
            @Param("id") long id,
            @Param("status") String status,
            @Param("approver") Long approver,
            @Param("reviewer") long reviewer,
            @Param("resolvedAt") LocalDateTime resolvedAt,
            @Param("note") String note,
            @Param("now") LocalDateTime now);

    @Update("UPDATE reconcile_diff SET owner_id = #{owner}, updated_at = #{now} WHERE id = #{id}")
    int assign(@Param("id") long id, @Param("owner") Long owner, @Param("now") LocalDateTime now);

    @Select("""
            <script>SELECT * FROM reconcile_diff WHERE 1 = 1
            <if test='provider != null'> AND provider = #{provider}</if>
            <if test='day != null'> AND biz_date = #{day}</if>
            <if test='status != null'> AND status = #{status}</if>
            ORDER BY created_at DESC, id DESC LIMIT #{limit} OFFSET #{offset}</script>
            """)
    List<DiffRow> diffs(
            @Param("provider") String provider,
            @Param("day") LocalDate day,
            @Param("status") String status,
            @Param("limit") int limit,
            @Param("offset") long offset);

    @Select("""
            <script>SELECT COUNT(*) FROM reconcile_diff WHERE 1 = 1
            <if test='provider != null'> AND provider = #{provider}</if>
            <if test='day != null'> AND biz_date = #{day}</if>
            <if test='status != null'> AND status = #{status}</if></script>
            """)
    long countDiffs(@Param("provider") String provider, @Param("day") LocalDate day, @Param("status") String status);
}
