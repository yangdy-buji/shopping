package com.yuanyuan.settlement.infrastructure;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 自营子单收入确认台账 ledger_revenue_recognition：付款时 INSERT IGNORE 建行，之后先 FOR UPDATE 锁行再改（与凭证同事务）。 */
@Mapper
public interface RecognitionMapper {

    @Insert("INSERT IGNORE INTO ledger_revenue_recognition (order_no, seller_id, currency, deferred_booked, version,"
            + " created_at, updated_at) VALUES (#{orderNo}, #{sellerId}, #{currency}, #{deferred}, 0, #{now}, #{now})")
    int insert(
            @Param("orderNo") String orderNo,
            @Param("sellerId") long sellerId,
            @Param("currency") String currency,
            @Param("deferred") BigDecimal deferredBooked,
            @Param("now") LocalDateTime now);

    @Select("SELECT * FROM ledger_revenue_recognition WHERE order_no = #{orderNo} FOR UPDATE")
    RecognitionRow lock(@Param("orderNo") String orderNo);

    @Select("SELECT * FROM ledger_revenue_recognition WHERE order_no = #{orderNo}")
    RecognitionRow find(@Param("orderNo") String orderNo);

    @Update("UPDATE ledger_revenue_recognition SET point = #{r.point}, shipped_at = #{r.shippedAt},"
            + " delivered_at = #{r.deliveredAt}, recognized = #{r.recognized}, recognized_at = #{r.recognizedAt},"
            + " recognition_journal_no = #{r.recognitionJournalNo}, refunded_before = #{r.refundedBefore},"
            + " refunded_after = #{r.refundedAfter}, version = version + 1, updated_at = #{now}"
            + " WHERE order_no = #{r.orderNo} AND version = #{r.version}")
    int update(@Param("r") RecognitionRow row, @Param("now") LocalDateTime now);

    class RecognitionRow {
        public String orderNo;
        public Long sellerId;
        public String currency;
        public BigDecimal deferredBooked;
        public BigDecimal recognized;
        public BigDecimal refundedBefore;
        public BigDecimal refundedAfter;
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
