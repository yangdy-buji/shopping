package com.yuanyuan.settlement.infrastructure;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 商家出账（变更 iteration-5 #1064）：放款暂停 settle_hold、结算单 settle_bill、调账 settle_adjustment，以及清分的入单与查询。 */
@Mapper
public interface SellerBillMapper {

    /** 清分所属订单有未解除的暂停：售后按子单，拒付按父单。 */
    String ON_HOLD = " EXISTS (SELECT 1 FROM settle_hold h WHERE h.released_at IS NULL"
            + " AND ((h.order_no <> '' AND h.order_no = e.order_no)"
            + " OR (h.parent_order_no <> '' AND h.parent_order_no = e.parent_order_no))) ";

    /** 展示状态：在库状态只有 PENDING / SETTLEABLE（已入单待付）/ SETTLED，暂停与“可结算”由查询推导。 */
    String VIEW_STATUS = " CASE WHEN e.status = 'SETTLED' THEN 'SETTLED' WHEN e.status = 'SETTLEABLE' THEN 'BILLED'"
            + " WHEN" + ON_HOLD + "THEN 'HELD' WHEN e.settle_at <= #{now} THEN 'DUE' ELSE 'PENDING' END ";

    String ENTRY_FILTER = " FROM settle_entry e WHERE e.seller_id = #{sellerId}"
            + "<if test='orderNo != null'> AND e.order_no = #{orderNo}</if>"
            + "<if test='billNo != null'> AND e.bill_no = #{billNo}</if>"
            + "<if test='status != null'> AND" + "<![CDATA[" + VIEW_STATUS + "]]>" + "= #{status}</if>";

    String BILL_FILTER = " FROM settle_bill WHERE 1 = 1"
            + "<if test='sellerId != null'> AND seller_id = #{sellerId}</if>"
            + "<if test='status != null'> AND status = #{status}</if>";

    // ---- 暂停 ----

    /** 建立暂停；解除事件先到时已有一行，不改它。 */
    @Insert("INSERT IGNORE INTO settle_hold (id, hold_type, ref_no, order_no, parent_order_no, created_at)"
            + " VALUES (#{id}, #{type}, #{refNo}, #{orderNo}, #{parentOrderNo}, #{now})")
    int openHold(
            @Param("id") long id,
            @Param("type") String type,
            @Param("refNo") String refNo,
            @Param("orderNo") String orderNo,
            @Param("parentOrderNo") String parentOrderNo,
            @Param("now") LocalDateTime now);

    /** 解除暂停；建立事件还没到时直接写成已解除，之后到的建立不再生效。 */
    @Insert(
            "INSERT INTO settle_hold (id, hold_type, ref_no, order_no, parent_order_no, created_at, released_at, release_reason)"
                    + " VALUES (#{id}, #{type}, #{refNo}, #{orderNo}, #{parentOrderNo}, #{now}, #{now}, #{reason})"
                    + " ON DUPLICATE KEY UPDATE release_reason = IF(released_at IS NULL, VALUES(release_reason), release_reason),"
                    + " released_at = COALESCE(released_at, VALUES(released_at))")
    int releaseHold(
            @Param("id") long id,
            @Param("type") String type,
            @Param("refNo") String refNo,
            @Param("orderNo") String orderNo,
            @Param("parentOrderNo") String parentOrderNo,
            @Param("reason") String reason,
            @Param("now") LocalDateTime now);

    @Update("UPDATE settle_hold SET released_at = #{now}, release_reason = #{reason}, released_by = #{operator}"
            + " WHERE hold_type = #{type} AND ref_no = #{refNo} AND released_at IS NULL")
    int releaseHoldByRef(
            @Param("type") String type,
            @Param("refNo") String refNo,
            @Param("reason") String reason,
            @Param("operator") Long operator,
            @Param("now") LocalDateTime now);

    /** 拒付败诉：记下被扣回的金额；建立事件还没到时先建一行，仍是暂停中。 */
    @Insert("INSERT INTO settle_hold (id, hold_type, ref_no, order_no, parent_order_no, lost_amount, lost_currency,"
            + " created_at) VALUES (#{id}, 'DISPUTE', #{refNo}, '', #{parentOrderNo}, #{amount}, #{currency}, #{now})"
            + " ON DUPLICATE KEY UPDATE lost_amount = VALUES(lost_amount), lost_currency = VALUES(lost_currency)")
    int disputeLost(
            @Param("id") long id,
            @Param("refNo") String refNo,
            @Param("parentOrderNo") String parentOrderNo,
            @Param("amount") BigDecimal amount,
            @Param("currency") String currency,
            @Param("now") LocalDateTime now);

    @Select("SELECT ref_no, parent_order_no, lost_amount, lost_currency AS currency FROM settle_hold"
            + " WHERE hold_type = 'DISPUTE' AND ref_no = #{refNo} AND released_at IS NULL FOR UPDATE")
    LostDisputeRow lockDispute(@Param("refNo") String refNo);

    class LostDisputeRow {
        public String refNo;
        public String parentOrderNo;
        /** 还没败诉为空。 */
        public BigDecimal lostAmount;

        public String currency;
    }

    /** 败诉的拒付即使货款已付给商家也列出来，等运营决定由谁承担。 */
    @Select(
            "<script>SELECT h.hold_type, h.ref_no, h.created_at, e.seller_id, e.order_no, SUM(e.seller_amount) AS amount,"
                    + " MAX(e.currency) AS currency, h.lost_amount IS NOT NULL AS lost FROM settle_hold h"
                    + " JOIN settle_entry e ON (e.status = 'PENDING' OR h.lost_amount IS NOT NULL)"
                    + " AND ((h.order_no &lt;&gt; '' AND h.order_no = e.order_no)"
                    + " OR (h.parent_order_no &lt;&gt; '' AND h.parent_order_no = e.parent_order_no))"
                    + " WHERE h.released_at IS NULL<if test='sellerId != null'> AND e.seller_id = #{sellerId}</if>"
                    + " GROUP BY h.hold_type, h.ref_no, h.created_at, h.lost_amount, e.seller_id, e.order_no"
                    + " ORDER BY h.created_at, e.order_no LIMIT 200</script>")
    List<HoldRow> openHolds(@Param("sellerId") Long sellerId);

    // ---- 出账 ----

    /** 有到期清分的商家。 */
    @Select("SELECT DISTINCT seller_id FROM settle_entry WHERE status = 'PENDING' AND settle_at < #{cutoff}")
    List<Long> sellersDue(@Param("cutoff") LocalDateTime cutoff);

    /** 把该商家到期、未暂停的清分归入结算单；金额随后按单号汇总。 */
    @Update("UPDATE settle_entry e SET e.status = 'SETTLEABLE', e.bill_no = #{billNo}, e.version = e.version + 1,"
            + " e.updated_at = #{now} WHERE e.seller_id = #{sellerId} AND e.currency = #{currency} AND e.status = 'PENDING'"
            + " AND e.settle_at < #{cutoff} AND NOT" + ON_HOLD)
    int claim(
            @Param("sellerId") long sellerId,
            @Param("currency") String currency,
            @Param("billNo") String billNo,
            @Param("cutoff") LocalDateTime cutoff,
            @Param("now") LocalDateTime now);

    @Select("SELECT COUNT(*) AS entry_count, MIN(settle_at) AS first_settle_at,"
            + " COALESCE(SUM(IF(entry_type = 'SALE', seller_income, 0)), 0) AS sale_amount,"
            + " COALESCE(SUM(IF(entry_type NOT IN ('SALE', 'ADJUSTMENT'), seller_income, 0)), 0) AS refund_amount,"
            + " COALESCE(SUM(IF(entry_type = 'ADJUSTMENT', seller_income, 0)), 0) AS adjustment,"
            + " COALESCE(SUM(commission), 0) AS commission, COALESCE(SUM(other_fee), 0) AS other_fee,"
            + " COALESCE(SUM(seller_amount), 0) AS net_amount FROM settle_entry WHERE bill_no = #{billNo}")
    BillRow totals(@Param("billNo") String billNo);

    @Insert(
            "INSERT INTO settle_bill (id, bill_no, seller_id, source, period_start, period_end, entry_count, sale_amount,"
                    + " refund_amount, commission, other_fee, adjustment, net_amount, currency, status, created_by, created_at, updated_at)"
                    + " VALUES (#{b.id}, #{b.billNo}, #{b.sellerId}, #{b.source}, #{b.periodStart}, #{b.periodEnd}, #{b.entryCount},"
                    + " #{b.saleAmount}, #{b.refundAmount}, #{b.commission}, #{b.otherFee}, #{b.adjustment}, #{b.netAmount},"
                    + " #{b.currency}, 'CREATED', #{b.createdBy}, #{b.createdAt}, #{b.createdAt})")
    int insertBill(@Param("b") BillRow bill);

    /** 该期是否已自动出过账（作废的也算：作废后由运营手动重出）。 */
    @Select(
            "SELECT COUNT(*) FROM settle_bill WHERE seller_id = #{sellerId} AND source = 'MONTHLY' AND period_end = #{periodEnd}")
    int monthlyBills(@Param("sellerId") long sellerId, @Param("periodEnd") LocalDate periodEnd);

    @Select("SELECT * FROM settle_bill WHERE bill_no = #{billNo}")
    BillRow bill(@Param("billNo") String billNo);

    @Select("SELECT COUNT(DISTINCT e.order_no) FROM settle_entry e WHERE e.bill_no = #{billNo} AND" + ON_HOLD)
    int heldOrders(@Param("billNo") String billNo);

    @Update("UPDATE settle_bill SET status = #{status}, paid_on = #{paidOn}, pay_reference = #{reference},"
            + " closed_by = #{operator}, close_reason = #{reason}, updated_at = #{now}"
            + " WHERE bill_no = #{billNo} AND status = 'CREATED'")
    int closeBill(
            @Param("billNo") String billNo,
            @Param("status") String status,
            @Param("paidOn") LocalDate paidOn,
            @Param("reference") String reference,
            @Param("operator") long operator,
            @Param("reason") String reason,
            @Param("now") LocalDateTime now);

    /** 开始渠道转账；影响 0 行说明状态已变。 */
    @Update(
            "UPDATE settle_bill SET status = 'PAYING', payout_error = NULL, closed_by = #{operator}, updated_at = #{now}"
                    + " WHERE bill_no = #{billNo} AND status = 'CREATED'")
    int startPayout(@Param("billNo") String billNo, @Param("operator") long operator, @Param("now") LocalDateTime now);

    @Update("UPDATE settle_bill SET status = 'CREATED', payout_error = #{code}, closed_by = NULL, updated_at = #{now}"
            + " WHERE bill_no = #{billNo} AND status = 'PAYING'")
    int payoutRefused(@Param("billNo") String billNo, @Param("code") String code, @Param("now") LocalDateTime now);

    /** 转账还没完成时的原因，单仍在转账中。 */
    @Update("UPDATE settle_bill SET payout_error = #{code}, updated_at = #{now} WHERE bill_no = #{billNo}"
            + " AND status = 'PAYING'")
    int payoutWaiting(@Param("billNo") String billNo, @Param("code") String code, @Param("now") LocalDateTime now);

    /** 本单里有销售清分的订单与各自的净额（同单的退款已并入）。 */
    @Select("SELECT order_no, SUM(seller_amount) AS net_amount FROM settle_entry WHERE bill_no = #{billNo}"
            + " AND order_no <> '' GROUP BY order_no HAVING SUM(entry_type = 'SALE') > 0 ORDER BY order_no")
    List<OrderNetRow> saleOrders(@Param("billNo") String billNo);

    @Update("UPDATE settle_bill SET status = 'PAID', paid_on = #{paidOn}, pay_reference = #{reference},"
            + " payout_error = NULL, updated_at = #{now} WHERE bill_no = #{billNo} AND status = 'PAYING'")
    int payoutDone(
            @Param("billNo") String billNo,
            @Param("paidOn") LocalDate paidOn,
            @Param("reference") String reference,
            @Param("now") LocalDateTime now);

    @Select("SELECT bill_no FROM settle_bill WHERE status = #{status} ORDER BY id LIMIT 500")
    List<String> billNosByStatus(@Param("status") String status);

    @Update("UPDATE settle_entry SET status = 'SETTLED', version = version + 1, updated_at = #{now}"
            + " WHERE bill_no = #{billNo} AND status = 'SETTLEABLE'")
    int settleEntries(@Param("billNo") String billNo, @Param("now") LocalDateTime now);

    @Update("UPDATE settle_entry SET status = 'PENDING', bill_no = NULL, version = version + 1, updated_at = #{now}"
            + " WHERE bill_no = #{billNo} AND status = 'SETTLEABLE'")
    int returnEntries(@Param("billNo") String billNo, @Param("now") LocalDateTime now);

    // ---- 查询 ----

    @Select("<script>SELECT *" + BILL_FILTER + " ORDER BY created_at DESC, id DESC LIMIT #{offset}, #{size}</script>")
    List<BillRow> bills(
            @Param("sellerId") Long sellerId,
            @Param("status") String status,
            @Param("offset") long offset,
            @Param("size") int size);

    @Select("<script>SELECT COUNT(*)" + BILL_FILTER + "</script>")
    long countBills(@Param("sellerId") Long sellerId, @Param("status") String status);

    @Select("<script>SELECT e.*,<![CDATA[" + VIEW_STATUS + "]]>AS view_status" + ENTRY_FILTER
            + " ORDER BY e.id DESC LIMIT #{offset}, #{size}</script>")
    List<EntryViewRow> entries(
            @Param("sellerId") long sellerId,
            @Param("orderNo") String orderNo,
            @Param("billNo") String billNo,
            @Param("status") String status,
            @Param("now") LocalDateTime now,
            @Param("offset") long offset,
            @Param("size") int size);

    @Select("<script>SELECT COUNT(*)" + ENTRY_FILTER + "</script>")
    long countEntries(
            @Param("sellerId") long sellerId,
            @Param("orderNo") String orderNo,
            @Param("billNo") String billNo,
            @Param("status") String status,
            @Param("now") LocalDateTime now);

    @Select(
            "<script>SELECT t.seller_id, t.currency, t.view_status, SUM(t.seller_amount) AS amount FROM (SELECT e.seller_id,"
                    + " e.currency, e.seller_amount,<![CDATA[" + VIEW_STATUS + "]]>AS view_status FROM settle_entry e"
                    + "<if test='sellerId != null'> WHERE e.seller_id = #{sellerId}</if>) t"
                    + " GROUP BY t.seller_id, t.currency, t.view_status ORDER BY t.seller_id</script>")
    List<BalanceRow> balances(@Param("sellerId") Long sellerId, @Param("now") LocalDateTime now);

    // ---- 调账 ----

    @Insert("INSERT INTO settle_adjustment (id, adjustment_no, seller_id, amount, currency, reason, status, created_by,"
            + " created_at, updated_at) VALUES (#{a.id}, #{a.adjustmentNo}, #{a.sellerId}, #{a.amount}, #{a.currency},"
            + " #{a.reason}, 'PENDING_APPROVAL', #{a.createdBy}, #{a.createdAt}, #{a.createdAt})")
    int insertAdjustment(@Param("a") AdjustmentRow row);

    @Select("SELECT * FROM settle_adjustment WHERE adjustment_no = #{no}")
    AdjustmentRow adjustment(@Param("no") String adjustmentNo);

    @Update("UPDATE settle_adjustment SET status = #{status}, reviewed_by = #{reviewer}, updated_at = #{now}"
            + " WHERE adjustment_no = #{no} AND status = 'PENDING_APPROVAL'")
    int reviewAdjustment(
            @Param("no") String adjustmentNo,
            @Param("status") String status,
            @Param("reviewer") long reviewer,
            @Param("now") LocalDateTime now);

    @Select("<script>SELECT * FROM settle_adjustment WHERE 1 = 1"
            + "<if test='sellerId != null'> AND seller_id = #{sellerId}</if>"
            + " ORDER BY created_at DESC, id DESC LIMIT #{offset}, #{size}</script>")
    List<AdjustmentRow> adjustments(
            @Param("sellerId") Long sellerId, @Param("offset") long offset, @Param("size") int size);

    @Select("<script>SELECT COUNT(*) FROM settle_adjustment"
            + "<if test='sellerId != null'> WHERE seller_id = #{sellerId}</if></script>")
    long countAdjustments(@Param("sellerId") Long sellerId);

    class OrderNetRow {
        public String orderNo;
        public BigDecimal netAmount;
    }

    class HoldRow {
        public String holdType;
        public String refNo;
        public LocalDateTime createdAt;
        public Long sellerId;
        public String orderNo;
        public BigDecimal amount;
        public String currency;
        public Boolean lost;
    }

    class BillRow {
        public Long id;
        public String billNo;
        public Long sellerId;
        public String source;
        public LocalDate periodStart;
        public LocalDate periodEnd;
        public Integer entryCount;
        public LocalDateTime firstSettleAt;
        public BigDecimal saleAmount;
        public BigDecimal refundAmount;
        public BigDecimal commission;
        public BigDecimal otherFee;
        public BigDecimal adjustment;
        public BigDecimal netAmount;
        public String currency;
        public String status;
        public LocalDate paidOn;
        public String payReference;
        public Long closedBy;
        public String payoutError;
        public String closeReason;
        public Long createdBy;
        public LocalDateTime createdAt;
    }

    class EntryViewRow extends ClearingMapper.EntryRow {
        public String billNo;
        public String viewStatus;
    }

    class BalanceRow {
        public Long sellerId;
        public String currency;
        public String viewStatus;
        public BigDecimal amount;
    }

    class AdjustmentRow {
        public Long id;
        public String adjustmentNo;
        public Long sellerId;
        public BigDecimal amount;
        public String currency;
        public String reason;
        public String status;
        public Long createdBy;
        public Long reviewedBy;
        public LocalDateTime createdAt;
    }
}
