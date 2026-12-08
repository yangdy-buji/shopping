package com.yuanyuan.trade.infrastructure;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 子单拒付台账 trade_order_dispute（迭代 4，变更 iteration-4 #46）。 */
@Mapper
public interface OrderDisputeMapper {

    @Insert(
            "INSERT IGNORE INTO trade_order_dispute (order_no, dispute_no, parent_order_no, status, currency, created_at,"
                    + " updated_at) VALUES (#{orderNo}, #{disputeNo}, #{parentOrderNo}, 'OPEN', #{currency}, #{now}, #{now})")
    int open(
            @Param("orderNo") String orderNo,
            @Param("disputeNo") String disputeNo,
            @Param("parentOrderNo") String parentOrderNo,
            @Param("currency") String currency,
            @Param("now") LocalDateTime now);

    @Update(
            "UPDATE trade_order_dispute SET status = #{status}, amount = #{amount}, tax_amount = #{tax}, updated_at = #{now}"
                    + " WHERE order_no = #{orderNo} AND dispute_no = #{disputeNo} AND status = 'OPEN'")
    int close(
            @Param("orderNo") String orderNo,
            @Param("disputeNo") String disputeNo,
            @Param("status") String status,
            @Param("amount") BigDecimal amount,
            @Param("tax") BigDecimal tax,
            @Param("now") LocalDateTime now);

    @Select("SELECT COUNT(*) FROM trade_order_dispute WHERE order_no = #{orderNo} AND status = 'OPEN'")
    int countOpen(@Param("orderNo") String orderNo);

    /** 这些子单里拒付中的（有 OPEN 记录）；列表页批量判定用。 */
    @Select("""
            <script>
            SELECT DISTINCT order_no FROM trade_order_dispute WHERE status = 'OPEN' AND order_no IN
            <foreach collection="orderNos" item="no" open="(" separator="," close=")">#{no}</foreach>
            </script>
            """)
    List<String> openAmong(@Param("orderNos") List<String> orderNos);

    @Select("SELECT * FROM trade_order_dispute WHERE dispute_no = #{disputeNo} ORDER BY order_no")
    List<OrderDisputeRow> byDispute(@Param("disputeNo") String disputeNo);

    /** trade_order_dispute 行。 */
    class OrderDisputeRow {
        public String orderNo;
        public String disputeNo;
        public String parentOrderNo;
        public String status;
        public BigDecimal amount;
        public BigDecimal taxAmount;
        public String currency;
        public LocalDateTime createdAt;
        public LocalDateTime updatedAt;
    }
}
