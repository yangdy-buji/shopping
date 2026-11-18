package com.yuanyuan.payment.infrastructure;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/**
 * 拒付 pay_dispute、证据提交记录 pay_dispute_evidence、早期欺诈预警 pay_fraud_warning（迭代 4）。
 * 拒付行先 INSERT IGNORE 建行（(provider, channel_dispute_id) 唯一）再 FOR UPDATE 锁行推进，避免对不存在的行加间隙锁。
 */
@Mapper
public interface DisputeMapper {

    @Insert(
            "INSERT IGNORE INTO pay_dispute (id, dispute_no, pay_no, txn_no, parent_order_no, provider, connection_id, channel_dispute_id,"
                    + " channel_charge_id, amount, currency, reason, status, channel_status, inquiry, evidence_due_by, opened_at,"
                    + " created_at, updated_at, version) VALUES (#{r.id}, #{r.disputeNo}, #{r.payNo}, #{r.txnNo}, #{r.parentOrderNo},"
                    + " #{r.provider}, IFNULL(#{r.connectionId}, ''), #{r.channelDisputeId}, #{r.channelChargeId}, #{r.amount}, #{r.currency}, #{r.reason},"
                    + " #{r.status}, #{r.channelStatus}, #{r.inquiry}, #{r.evidenceDueBy}, #{r.openedAt}, #{r.createdAt},"
                    + " #{r.updatedAt}, 0)")
    int insertIgnore(@Param("r") DisputeRow row);

    @Select("SELECT * FROM pay_dispute WHERE provider = #{provider} AND channel_dispute_id = #{id} FOR UPDATE")
    DisputeRow lockByChannel(@Param("provider") String provider, @Param("id") String channelDisputeId);

    @Select("SELECT * FROM pay_dispute WHERE dispute_no = #{no}")
    DisputeRow find(@Param("no") String disputeNo);

    @Select("SELECT * FROM pay_dispute WHERE dispute_no = #{no} FOR UPDATE")
    DisputeRow lock(@Param("no") String disputeNo);

    /** 同一笔交易上仍在进行（非问询、未结案）的拒付数，用于决定能否解除 refund_hold。 */
    @Select("SELECT COUNT(*) FROM pay_dispute WHERE txn_no = #{txnNo} AND inquiry = 0"
            + " AND status IN ('OPEN', 'UNDER_REVIEW')")
    int countOpenByTxn(@Param("txnNo") String txnNo);

    /**
     * 举证截止临近、尚未提交证据、未提醒过的拒付（含需回应的发卡行问询；变更 iteration-4 #132）。
     */
    @Select("SELECT * FROM pay_dispute WHERE status = 'OPEN' AND evidence_submitted_at IS NULL"
            + " AND evidence_reminded_at IS NULL AND evidence_due_by > #{now} AND evidence_due_by <= #{until}"
            + " ORDER BY evidence_due_by LIMIT #{limit}")
    java.util.List<DisputeRow> dueForReminder(
            @Param("now") LocalDateTime now, @Param("until") LocalDateTime until, @Param("limit") int limit);

    /** 标记已提醒（条件更新，并发任务只有一个成功）。 */
    @Update("UPDATE pay_dispute SET evidence_reminded_at = #{now}, updated_at = #{now}"
            + " WHERE dispute_no = #{no} AND evidence_reminded_at IS NULL AND evidence_submitted_at IS NULL")
    int markReminded(@Param("no") String disputeNo, @Param("now") LocalDateTime now);

    @Update("UPDATE pay_dispute SET status = #{r.status}, channel_status = #{r.channelStatus}, inquiry = #{r.inquiry},"
            + " reason = #{r.reason}, amount = #{r.amount}, evidence_due_by = #{r.evidenceDueBy},"
            + " evidence_draft = #{r.evidenceDraft}, evidence_submitted_at = #{r.evidenceSubmittedAt},"
            + " assignee_id = #{r.assigneeId}, accepted_by = #{r.acceptedBy}, accept_requested_at = #{r.acceptRequestedAt},"
            + " accept_approved_by = #{r.acceptApprovedBy}, remark = #{r.remark}, closed_at = #{r.closedAt},"
            + " updated_at = #{now}, version = version + 1 WHERE id = #{r.id} AND version = #{r.version}")
    int update(@Param("r") DisputeRow row, @Param("now") LocalDateTime now);

    @Select("<script>SELECT * FROM pay_dispute WHERE 1 = 1"
            + "<if test='status != null'> AND status = #{status}</if>"
            + "<if test='keyword != null'> AND (dispute_no = #{keyword} OR pay_no = #{keyword} OR parent_order_no = #{keyword}"
            + " OR channel_dispute_id = #{keyword})</if>"
            + " ORDER BY opened_at DESC, id DESC LIMIT #{limit} OFFSET #{offset}</script>")
    List<DisputeRow> search(
            @Param("status") String status,
            @Param("keyword") String keyword,
            @Param("limit") int limit,
            @Param("offset") long offset);

    @Select("<script>SELECT COUNT(*) FROM pay_dispute WHERE 1 = 1"
            + "<if test='status != null'> AND status = #{status}</if>"
            + "<if test='keyword != null'> AND (dispute_no = #{keyword} OR pay_no = #{keyword} OR parent_order_no = #{keyword}"
            + " OR channel_dispute_id = #{keyword})</if></script>")
    long count(@Param("status") String status, @Param("keyword") String keyword);

    @Insert("INSERT INTO pay_dispute_evidence (id, submission_no, dispute_no, action, fields, status, channel_status,"
            + " fail_code, operator_id, created_at) VALUES (#{e.id}, #{e.submissionNo}, #{e.disputeNo}, #{e.action},"
            + " #{e.fields}, #{e.status}, #{e.channelStatus}, #{e.failCode}, #{e.operatorId}, #{e.createdAt})")
    int insertEvidence(@Param("e") EvidenceRow row);

    @Select("SELECT * FROM pay_dispute_evidence WHERE dispute_no = #{no} ORDER BY created_at, id")
    List<EvidenceRow> evidenceOf(@Param("no") String disputeNo);

    @Insert("INSERT IGNORE INTO pay_fraud_warning (id, provider, channel_warning_id, pay_no, txn_no, parent_order_no,"
            + " fraud_type, received_at) VALUES (#{id}, #{provider}, #{warningId}, #{payNo}, #{txnNo}, #{parentOrderNo},"
            + " #{fraudType}, #{now})")
    int insertWarningIgnore(
            @Param("id") long id,
            @Param("provider") String provider,
            @Param("warningId") String warningId,
            @Param("payNo") String payNo,
            @Param("txnNo") String txnNo,
            @Param("parentOrderNo") String parentOrderNo,
            @Param("fraudType") String fraudType,
            @Param("now") LocalDateTime now);

    /** pay_dispute 行。 */
    class DisputeRow {
        public Long id;
        public String disputeNo;
        public String payNo;
        public String txnNo;
        public String parentOrderNo;
        public String provider;
        /** 收款连接（平台 SPI 计划 M5，副本；路由以 channel-payment 的绑定为准）。 */
        public String connectionId;

        public String channelDisputeId;
        public String channelChargeId;
        public BigDecimal amount;
        public String currency;
        public String reason;
        public String status;
        public String channelStatus;
        public Boolean inquiry;
        public LocalDateTime evidenceDueBy;
        public String evidenceDraft;
        public LocalDateTime evidenceSubmittedAt;
        public LocalDateTime evidenceRemindedAt;
        public Long assigneeId;
        public Long acceptedBy;
        public LocalDateTime acceptRequestedAt;
        public Long acceptApprovedBy;
        public String remark;
        public LocalDateTime openedAt;
        public LocalDateTime closedAt;
        public LocalDateTime createdAt;
        public LocalDateTime updatedAt;
        public Integer version;
    }

    /** pay_dispute_evidence 行。 */
    class EvidenceRow {
        public Long id;
        public String submissionNo;
        public String disputeNo;
        public String action;
        public String fields;
        public String status;
        public String channelStatus;
        public String failCode;
        public Long operatorId;
        public LocalDateTime createdAt;
    }
}
