package com.yuanyuan.payment.infrastructure;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 合单支付子单 pay_split（iteration-5 #1071）。 */
@Mapper
public interface PaySplitMapper {

    @Insert(
            "INSERT INTO pay_split (split_no, txn_no, order_no, seller_id, provider, channel_account_id, amount, subsidy,"
                    + " currency, status, created_at, updated_at) VALUES (#{r.splitNo}, #{r.txnNo}, #{r.orderNo}, #{r.sellerId},"
                    + " #{r.provider}, #{r.channelAccountId}, #{r.amount}, #{r.subsidy}, #{r.currency}, 'HELD', #{r.createdAt},"
                    + " #{r.createdAt})")
    int insert(@Param("r") PaySplitRow row);

    @Select("SELECT * FROM pay_split WHERE txn_no = #{txnNo} ORDER BY split_no")
    List<PaySplitRow> ofTxn(@Param("txnNo") String txnNo);

    @Select("SELECT * FROM pay_split WHERE split_no = #{splitNo} FOR UPDATE")
    PaySplitRow lock(@Param("splitNo") String splitNo);

    @Select("SELECT * FROM pay_split WHERE bill_no = #{billNo} ORDER BY split_no")
    List<PaySplitRow> ofBill(@Param("billNo") String billNo);

    /** 这些订单里付款成功、还冻结着的子单（重复支付、关单后到账的不算，它们会整笔退款）。 */
    @Select("<script>SELECT x.* FROM pay_split x JOIN pay_order o ON o.paid_txn_no = x.txn_no"
            + " WHERE x.seller_id = #{sellerId} AND x.status = 'HELD' AND x.order_no IN"
            + " <foreach collection='orderNos' item='n' open='(' separator=',' close=')'>#{n}</foreach>"
            + " ORDER BY x.split_no</script>")
    List<PaySplitRow> held(@Param("sellerId") long sellerId, @Param("orderNos") List<String> orderNos);

    /** 退款已占用的金额（失败的不算；线下退款的钱不从子单出，但买家已拿到，仍占用）。 */
    @Select("SELECT COALESCE(SUM(amount), 0) FROM refund_order WHERE split_no = #{splitNo} AND status <> 'FAILED'")
    BigDecimal refundReserved(@Param("splitNo") String splitNo);

    @Select("SELECT COUNT(*) FROM refund_order WHERE split_no = #{splitNo} AND status = 'PROCESSING'")
    int refundsInProgress(@Param("splitNo") String splitNo);

    @Update("UPDATE pay_split SET status = 'SETTLING', bill_no = #{billNo}, subsidy_paid = #{subsidy},"
            + " platform_amount = #{platformAmount}, updated_at = #{now} WHERE split_no = #{splitNo} AND status = 'HELD'"
            + " AND refunded = #{refunded}")
    int startSettle(
            @Param("splitNo") String splitNo,
            @Param("billNo") String billNo,
            @Param("subsidy") BigDecimal subsidy,
            @Param("platformAmount") BigDecimal platformAmount,
            @Param("refunded") BigDecimal refunded,
            @Param("now") LocalDateTime now);

    @Update("UPDATE pay_split SET subsidized = 1, updated_at = #{now} WHERE split_no = #{splitNo}")
    int subsidized(@Param("splitNo") String splitNo, @Param("now") LocalDateTime now);

    @Update("UPDATE pay_split SET status = 'SETTLED', settled_at = #{now}, updated_at = #{now}"
            + " WHERE split_no = #{splitNo} AND status = 'SETTLING'")
    int settled(@Param("splitNo") String splitNo, @Param("now") LocalDateTime now);

    @Update("UPDATE pay_split SET refunded = refunded + #{amount}, updated_at = #{now} WHERE split_no = #{splitNo}"
            + " AND refunded + #{amount} <= amount")
    int addRefunded(
            @Param("splitNo") String splitNo, @Param("amount") BigDecimal amount, @Param("now") LocalDateTime now);

    /** 算好的退回服务费落库，之后重试都用同一金额。 */
    @Update("UPDATE refund_order SET give_back = #{amount}, updated_at = #{now} WHERE refund_no = #{refundNo}"
            + " AND give_back IS NULL")
    int planGiveBack(
            @Param("refundNo") String refundNo, @Param("amount") BigDecimal amount, @Param("now") LocalDateTime now);

    /** 其他退款已算好、还没退回的服务费，算剩余额度时一并扣掉。 */
    @Select("SELECT COALESCE(SUM(give_back), 0) FROM refund_order WHERE split_no = #{splitNo} AND give_back_done = 0"
            + " AND refund_no <> #{refundNo}")
    BigDecimal giveBackPlanned(@Param("splitNo") String splitNo, @Param("refundNo") String refundNo);

    @Update("UPDATE refund_order SET give_back_done = 1, updated_at = #{now} WHERE refund_no = #{refundNo}"
            + " AND give_back_done = 0")
    int giveBackDone(@Param("refundNo") String refundNo, @Param("now") LocalDateTime now);

    @Update("UPDATE pay_split SET given_back = given_back + #{amount}, updated_at = #{now} WHERE split_no = #{splitNo}")
    int addGivenBack(
            @Param("splitNo") String splitNo, @Param("amount") BigDecimal amount, @Param("now") LocalDateTime now);

    /** 冻结太久的子单：微信 180 天后自动解冻给商家，那时平台的服务费就分不走了。 */
    @Select(
            "SELECT x.split_no FROM pay_split x JOIN pay_order o ON o.paid_txn_no = x.txn_no"
                    + " WHERE x.status = 'HELD' AND x.refunded < x.amount AND x.created_at < #{before} ORDER BY x.created_at LIMIT 50")
    List<String> heldBefore(@Param("before") LocalDateTime before);

    class PaySplitRow {
        public String splitNo;
        public String txnNo;
        public String orderNo;
        public Long sellerId;
        public String provider;
        public String channelAccountId;
        public BigDecimal amount;
        public BigDecimal subsidy;
        public BigDecimal refunded;
        public String currency;
        public String status;
        public String billNo;
        public BigDecimal subsidyPaid;
        public Boolean subsidized;
        public BigDecimal platformAmount;
        public BigDecimal givenBack;
        public LocalDateTime settledAt;
        public LocalDateTime createdAt;
    }
}
