package com.yuanyuan.settlement.infrastructure;

import com.yuanyuan.common.model.CooperationMode;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 子单收入确认台账 ledger_revenue_recognition：付款时 INSERT IGNORE 建行，之后先 FOR UPDATE 锁行再改（与凭证同事务）。 */
@Mapper
public interface RecognitionMapper {

    @Insert(
            "INSERT IGNORE INTO ledger_revenue_recognition (order_no, seller_id, parent_order_no, currency, deferred_booked,"
                    + " paid_booked, tax_booked, cooperation_mode, version, created_at, updated_at) VALUES (#{orderNo}, #{sellerId}, #{parentOrderNo},"
                    + " #{currency}, #{deferred}, #{paid}, #{tax}, #{mode}, 0, #{now}, #{now})")
    int insert(
            @Param("orderNo") String orderNo,
            @Param("sellerId") long sellerId,
            @Param("parentOrderNo") String parentOrderNo,
            @Param("currency") String currency,
            @Param("deferred") BigDecimal deferredBooked,
            @Param("paid") BigDecimal paidBooked,
            @Param("tax") BigDecimal taxBooked,
            @Param("mode") CooperationMode mode,
            @Param("now") LocalDateTime now);

    /** 父单下各子单的付款口径（拒付败诉按子单拆分，迭代 4）。 */
    @Select("SELECT * FROM ledger_revenue_recognition WHERE parent_order_no = #{parentOrderNo} ORDER BY order_no")
    List<RecognitionRow> listByParent(@Param("parentOrderNo") String parentOrderNo);

    @Select("SELECT * FROM ledger_revenue_recognition WHERE order_no = #{orderNo} FOR UPDATE")
    RecognitionRow lock(@Param("orderNo") String orderNo);

    @Select("SELECT * FROM ledger_revenue_recognition WHERE order_no = #{orderNo}")
    RecognitionRow find(@Param("orderNo") String orderNo);

    @Update("UPDATE ledger_revenue_recognition SET point = #{r.point}, shipped_at = #{r.shippedAt},"
            + " delivered_at = #{r.deliveredAt}, recognized = #{r.recognized}, recognized_at = #{r.recognizedAt},"
            + " recognition_journal_no = #{r.recognitionJournalNo}, refunded_before = #{r.refundedBefore},"
            + " refunded_after = #{r.refundedAfter},"
            + " dispute_reversed = COALESCE(#{r.disputeReversed}, dispute_reversed), cost_booked = COALESCE(#{r.costBooked}, cost_booked),"
            + " version = version + 1, updated_at = #{now}"
            + " WHERE order_no = #{r.orderNo} AND version = #{r.version}")
    int update(@Param("r") RecognitionRow row, @Param("now") LocalDateTime now);

    class RecognitionRow {
        public String orderNo;
        public Long sellerId;
        public String currency;
        public String parentOrderNo;
        public BigDecimal deferredBooked;
        public BigDecimal paidBooked;
        public BigDecimal taxBooked;
        public BigDecimal recognized;
        public BigDecimal refundedBefore;
        public BigDecimal refundedAfter;
        /** 拒付败诉取消子单时冲到 DISPUTE_LOSS 的合同负债（迭代 4，变更 iteration-4 #130）。 */
        public BigDecimal disputeReversed;

        /** 订单快照的商家合作模式（多商家，变更 iteration-5 #1063）。 */
        public CooperationMode cooperationMode;

        /** 联营：已记入 CONSIGNMENT_COGS 的应付商家净额。 */
        public BigDecimal costBooked;

        public String point;
        public LocalDateTime shippedAt;
        public LocalDateTime deliveredAt;
        public LocalDateTime recognizedAt;
        public String recognitionJournalNo;
        public Integer version;
        public LocalDateTime createdAt;
        public LocalDateTime updatedAt;
    }
}
