package com.yuanyuan.aftersale.infrastructure;

import com.yuanyuan.aftersale.infrastructure.AftersaleRows.LocalAmountRow;
import com.yuanyuan.aftersale.infrastructure.AftersaleRows.OrderRow;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/** 售后单主表：插入、按版本整行条件更新（状态迁移的乐观锁）、查询与超时扫描。 */
@Mapper
public interface AftersaleOrderMapper {

    String COLS =
            "id, aftersale_no, order_no, parent_order_no, biz_code, pay_no, user_id, seller_id, initiator, system_trigger, type,"
                    + " fulfillment_type, delivery_by, reason_code, responsibility, description, policy_in, apply_amount, approved_amount,"
                    + " refund_freight_amount, seller_borne_freight, return_label_fee, gift_deduction_amount, refund_total, currency,"
                    + " status, sub_node, prev_status, node_deadline_at, intervene_status, dispute_hold, return_method,"
                    + " return_address_snapshot, refund_no, refund_status, refund_on_scan, linked_aftersale_no, return_warehouse_id,"
                    + " reship_with_return, reship_delivery_no, risk_flag, close_reason, case_no, resubmit_count, created_at,"
                    + " updated_at, finished_at, version";

    @Insert("INSERT INTO aftersale_order (" + COLS
            + ") VALUES (#{r.id}, #{r.aftersaleNo}, #{r.orderNo}, #{r.parentOrderNo},"
            + " COALESCE(#{r.bizCode}, ''), #{r.payNo}, #{r.userId}, #{r.sellerId}, #{r.initiator}, #{r.systemTrigger}, #{r.type}, #{r.fulfillmentType},"
            + " #{r.deliveryBy}, #{r.reasonCode}, #{r.responsibility}, #{r.description}, #{r.policyIn}, #{r.applyAmount},"
            + " #{r.approvedAmount}, #{r.refundFreightAmount}, #{r.sellerBorneFreight}, #{r.returnLabelFee},"
            + " #{r.giftDeductionAmount}, #{r.refundTotal}, #{r.currency}, #{r.status}, #{r.subNode}, #{r.prevStatus},"
            + " #{r.nodeDeadlineAt}, #{r.interveneStatus}, #{r.disputeHold}, #{r.returnMethod},"
            + " #{r.returnAddressSnapshot}, #{r.refundNo}, #{r.refundStatus}, #{r.refundOnScan}, #{r.linkedAftersaleNo},"
            + " #{r.returnWarehouseId}, #{r.reshipWithReturn}, #{r.reshipDeliveryNo}, #{r.riskFlag}, #{r.closeReason},"
            + " #{r.caseNo}, #{r.resubmitCount}, #{r.createdAt}, #{r.updatedAt}, #{r.finishedAt}, 0)")
    int insert(@Param("r") OrderRow row);

    @Select("SELECT * FROM aftersale_order WHERE aftersale_no = #{no}")
    OrderRow find(@Param("no") String aftersaleNo);

    @Select("SELECT * FROM aftersale_order WHERE aftersale_no = #{no} FOR UPDATE")
    OrderRow lock(@Param("no") String aftersaleNo);

    /** 按读取时的 version 整行更新可变字段；影响 0 行即并发冲突。 */
    @Update(
            "UPDATE aftersale_order SET type = #{r.type}, reason_code = #{r.reasonCode}, responsibility = #{r.responsibility},"
                    + " description = #{r.description}, policy_in = #{r.policyIn}, apply_amount = #{r.applyAmount},"
                    + " approved_amount = #{r.approvedAmount}, refund_freight_amount = #{r.refundFreightAmount},"
                    + " seller_borne_freight = #{r.sellerBorneFreight}, return_label_fee = #{r.returnLabelFee},"
                    + " gift_deduction_amount = #{r.giftDeductionAmount}, refund_total = #{r.refundTotal}, status = #{r.status},"
                    + " sub_node = #{r.subNode}, prev_status = #{r.prevStatus}, node_deadline_at = #{r.nodeDeadlineAt},"
                    + " dispute_hold = #{r.disputeHold}, return_method = #{r.returnMethod},"
                    + " return_address_snapshot = #{r.returnAddressSnapshot}, refund_no = #{r.refundNo},"
                    + " refund_status = #{r.refundStatus}, refund_on_scan = #{r.refundOnScan},"
                    + " return_warehouse_id = #{r.returnWarehouseId}, reship_with_return = #{r.reshipWithReturn},"
                    + " reship_delivery_no = #{r.reshipDeliveryNo}, risk_flag = #{r.riskFlag}, close_reason = #{r.closeReason},"
                    + " case_no = #{r.caseNo}, resubmit_count = #{r.resubmitCount}, updated_at = #{r.updatedAt},"
                    + " finished_at = #{r.finishedAt}, version = version + 1"
                    + " WHERE aftersale_no = #{r.aftersaleNo} AND version = #{r.version}")
    int updateByVersion(@Param("r") OrderRow row);

    /** 支付受理退款后回填退款单号；成功事件可能已先到（已 REFUNDED），此时只补退款单号。 */
    @Update("UPDATE aftersale_order SET refund_no = #{refundNo}, refund_status = CASE WHEN status = 'REFUNDING'"
            + " AND refund_status IS NULL THEN 'PROCESSING' ELSE refund_status END, updated_at = #{now}, version = version + 1"
            + " WHERE aftersale_no = #{no} AND refund_no IS NULL")
    int bindRefund(
            @Param("no") String aftersaleNo, @Param("refundNo") String refundNo, @Param("now") LocalDateTime now);

    @Select("SELECT * FROM aftersale_order WHERE order_no = #{orderNo} ORDER BY created_at DESC, id DESC")
    List<OrderRow> listByOrder(@Param("orderNo") String orderNo);

    @Select("<script>SELECT * FROM aftersale_order WHERE 1 = 1"
            + "<if test='userId != null'> AND user_id = #{userId}</if>"
            + "<if test='sellerId != null'> AND seller_id = #{sellerId}</if>"
            + "<if test='statuses != null and statuses.size() > 0'> AND status IN"
            + "<foreach collection='statuses' item='s' open='(' separator=',' close=')'>#{s}</foreach></if>"
            + "<if test='type != null'> AND type = #{type}</if>"
            + "<if test='orderNo != null'> AND order_no = #{orderNo}</if>"
            + "<if test='keyword != null'> AND (aftersale_no = #{keyword} OR order_no = #{keyword} OR parent_order_no = #{keyword})</if>"
            + "<if test='from != null'> AND created_at &gt;= #{from}</if>"
            + "<if test='to != null'> AND created_at &lt; #{to}</if>"
            + "<choose>"
            + "<when test=\"queue == 'POLICY_REVIEW'\"> AND status = 'WAIT_SELLER_AUDIT' AND sub_node IN ('POLICY_REVIEW', '*')</when>"
            + "<when test=\"queue == 'NOT_RECEIVED_REVIEW'\"> AND status = 'WAIT_SELLER_AUDIT' AND sub_node IN ('INR_REVIEW', 'LOST_CHOICE')</when>"
            + "<when test=\"queue == 'WAIT_INSPECT'\"> AND (status = 'WAIT_SELLER_RECEIVE' OR (refund_on_scan = 1"
            + " AND status IN ('REFUNDING', 'REFUNDED') AND EXISTS (SELECT 1 FROM return_shipment rs WHERE"
            + " rs.aftersale_no = aftersale_order.aftersale_no AND rs.inspect_result IS NULL)))</when>"
            + "<when test=\"queue == 'RESHIP'\"> AND status = 'RESHIPPING'</when>"
            + "<when test=\"queue == 'INTERCEPT_FAILED'\"> AND (status = 'INTERCEPTING' OR close_reason = 'INTERCEPT_FAILED')</when>"
            + "<when test=\"queue == 'REFUND_FAILED'\"> AND status = 'REFUNDING' AND refund_status IN ('FAILED', 'OFFLINE_PENDING')</when>"
            + "</choose>"
            + " ORDER BY <choose><when test='queue != null'>COALESCE(node_deadline_at, created_at) ASC</when>"
            + "<otherwise>created_at DESC</otherwise></choose>, id DESC LIMIT #{limit} OFFSET #{offset}</script>")
    List<OrderRow> search(
            @Param("userId") Long userId,
            @Param("sellerId") Long sellerId,
            @Param("statuses") List<String> statuses,
            @Param("type") String type,
            @Param("queue") String queue,
            @Param("orderNo") String orderNo,
            @Param("keyword") String keyword,
            @Param("from") LocalDateTime from,
            @Param("to") LocalDateTime to,
            @Param("limit") int limit,
            @Param("offset") long offset);

    @Select("<script>SELECT COUNT(*) FROM aftersale_order WHERE 1 = 1"
            + "<if test='userId != null'> AND user_id = #{userId}</if>"
            + "<if test='sellerId != null'> AND seller_id = #{sellerId}</if>"
            + "<if test='statuses != null and statuses.size() > 0'> AND status IN"
            + "<foreach collection='statuses' item='s' open='(' separator=',' close=')'>#{s}</foreach></if>"
            + "<if test='type != null'> AND type = #{type}</if>"
            + "<if test='orderNo != null'> AND order_no = #{orderNo}</if>"
            + "<if test='keyword != null'> AND (aftersale_no = #{keyword} OR order_no = #{keyword} OR parent_order_no = #{keyword})</if>"
            + "<if test='from != null'> AND created_at &gt;= #{from}</if>"
            + "<if test='to != null'> AND created_at &lt; #{to}</if>"
            + "<choose>"
            + "<when test=\"queue == 'POLICY_REVIEW'\"> AND status = 'WAIT_SELLER_AUDIT' AND sub_node IN ('POLICY_REVIEW', '*')</when>"
            + "<when test=\"queue == 'NOT_RECEIVED_REVIEW'\"> AND status = 'WAIT_SELLER_AUDIT' AND sub_node IN ('INR_REVIEW', 'LOST_CHOICE')</when>"
            + "<when test=\"queue == 'WAIT_INSPECT'\"> AND (status = 'WAIT_SELLER_RECEIVE' OR (refund_on_scan = 1"
            + " AND status IN ('REFUNDING', 'REFUNDED') AND EXISTS (SELECT 1 FROM return_shipment rs WHERE"
            + " rs.aftersale_no = aftersale_order.aftersale_no AND rs.inspect_result IS NULL)))</when>"
            + "<when test=\"queue == 'RESHIP'\"> AND status = 'RESHIPPING'</when>"
            + "<when test=\"queue == 'INTERCEPT_FAILED'\"> AND (status = 'INTERCEPTING' OR close_reason = 'INTERCEPT_FAILED')</when>"
            + "<when test=\"queue == 'REFUND_FAILED'\"> AND status = 'REFUNDING' AND refund_status IN ('FAILED', 'OFFLINE_PENDING')</when>"
            + "</choose></script>")
    long count(
            @Param("userId") Long userId,
            @Param("sellerId") Long sellerId,
            @Param("statuses") List<String> statuses,
            @Param("type") String type,
            @Param("queue") String queue,
            @Param("orderNo") String orderNo,
            @Param("keyword") String keyword,
            @Param("from") LocalDateTime from,
            @Param("to") LocalDateTime to);

    /** 超时扫描（idx_status_deadline）：非终态、已到期、未拒付暂停；按截止时间升序、游标翻页。只带单号与截止时间（游标用）。 */
    @Select(
            "SELECT aftersale_no, node_deadline_at, timeout_fail_count FROM aftersale_order WHERE status IN ('INTERCEPTING', 'WAIT_SELLER_AUDIT',"
                    + " 'WAIT_BUYER_RETURN', 'WAIT_SELLER_RECEIVE', 'REJECTED') AND node_deadline_at IS NOT NULL"
                    + " AND node_deadline_at <= #{now} AND dispute_hold = 0"
                    + " AND (timeout_retry_at IS NULL OR timeout_retry_at <= #{now})"
                    + " AND (node_deadline_at > #{afterDeadline} OR (node_deadline_at = #{afterDeadline} AND aftersale_no > #{afterNo}))"
                    + " ORDER BY node_deadline_at, aftersale_no LIMIT #{limit}")
    List<OrderRow> dueForTimeout(
            @Param("now") LocalDateTime now,
            @Param("afterDeadline") LocalDateTime afterDeadline,
            @Param("afterNo") String afterNo,
            @Param("limit") int limit);

    /** 超时处理失败（变更 iteration-5 #839）：次数加一并写下次可重试时间，扫描在此之前跳过这张单。 */
    @Update("UPDATE aftersale_order SET timeout_fail_count = timeout_fail_count + 1, timeout_retry_at = #{retryAt}"
            + " WHERE aftersale_no = #{no}")
    int markTimeoutFailed(@Param("no") String aftersaleNo, @Param("retryAt") LocalDateTime retryAt);

    /** 超时处理成功后清掉失败次数与重试时间。 */
    @Update("UPDATE aftersale_order SET timeout_fail_count = 0, timeout_retry_at = NULL"
            + " WHERE aftersale_no = #{no} AND timeout_fail_count > 0")
    int clearTimeoutFailed(@Param("no") String aftersaleNo);

    /** 退款未成功发出（提交后回调中断或支付暂不可用）：退款中但没有退款单号且不是失败状态。 */
    @Select("SELECT aftersale_no FROM aftersale_order WHERE status = 'REFUNDING' AND refund_no IS NULL"
            + " AND (refund_status IS NULL OR refund_status = 'PROCESSING') AND dispute_hold = 0 AND updated_at < #{before}"
            + " ORDER BY updated_at LIMIT #{limit}")
    List<String> undispatchedRefunds(@Param("before") LocalDateTime before, @Param("limit") int limit);

    /** 人工重试退款占位（refund_status = PROCESSING）时记时间与操作人，供补偿任务判定卡单（变更 iteration-4 #241）。 */
    @Update("UPDATE aftersale_order SET refund_retry_at = #{at}, refund_retry_by = #{by} WHERE aftersale_no = #{no}")
    int markRefundRetry(@Param("no") String aftersaleNo, @Param("at") LocalDateTime at, @Param("by") long operatorId);

    /** 人工重试退款停在处理中超过阈值（占位后、调支付前进程退出，或支付侧结果事件未送达）。 */
    @Select("SELECT aftersale_no FROM aftersale_order WHERE refund_retry_at < #{before} AND status = 'REFUNDING'"
            + " AND refund_status = 'PROCESSING' AND refund_no IS NOT NULL AND dispute_hold = 0"
            + " ORDER BY refund_retry_at LIMIT #{limit}")
    List<String> stuckRefundRetries(@Param("before") LocalDateTime before, @Param("limit") int limit);

    /** 补发中但尚未建出补发发货单（提交后回调中断）。 */
    @Select("SELECT aftersale_no FROM aftersale_order WHERE status = 'RESHIPPING' AND reship_delivery_no IS NULL"
            + " AND updated_at < #{before} ORDER BY updated_at LIMIT #{limit}")
    List<String> pendingReships(@Param("before") LocalDateTime before, @Param("limit") int limit);

    /** 子单的本模块退款（行级，按售后单状态分组），排除指定售后单。 */
    @Select(
            "SELECT i.item_id, o.status, SUM(COALESCE(i.inspected_amount, i.approved_amount, i.apply_amount)) AS amount,"
                    + " SUM(i.quantity) AS quantity FROM aftersale_item i JOIN aftersale_order o ON o.aftersale_no = i.aftersale_no"
                    + " WHERE o.order_no = #{orderNo} AND o.status IN ('REFUNDING', 'REFUNDED') AND o.aftersale_no <> #{exclude}"
                    + " GROUP BY i.item_id, o.status")
    List<LocalAmountRow> localLineAmounts(@Param("orderNo") String orderNo, @Param("exclude") String excludeNo);

    /** 子单的本模块退款拆分（组件级，含子单级 item_id = 0），排除指定售后单。 */
    @Select(
            "SELECT s.item_id, s.component, s.source_id, o.status, SUM(s.amount) AS amount FROM aftersale_refund_split s"
                    + " JOIN aftersale_order o ON o.aftersale_no = s.aftersale_no WHERE o.order_no = #{orderNo}"
                    + " AND o.status IN ('REFUNDING', 'REFUNDED') AND o.aftersale_no <> #{exclude}"
                    + " GROUP BY s.item_id, s.component, s.source_id, o.status")
    List<LocalAmountRow> localSplitAmounts(@Param("orderNo") String orderNo, @Param("exclude") String excludeNo);

    /** 子单的本模块退款总额（含运费、扣减后），按状态分组。 */
    /** 同一订单某个原因的申请金额累计（不含已关闭与已拒绝）；自提退差价的上限用。 */
    @Select("SELECT COALESCE(SUM(apply_amount), 0) FROM aftersale_order WHERE order_no = #{orderNo}"
            + " AND reason_code = #{reason} AND status NOT IN ('CLOSED', 'REJECTED')")
    java.math.BigDecimal appliedTotal(@Param("orderNo") String orderNo, @Param("reason") String reason);

    @Select("SELECT status, SUM(COALESCE(refund_total, 0)) AS amount FROM aftersale_order WHERE order_no = #{orderNo}"
            + " AND status IN ('REFUNDING', 'REFUNDED') AND aftersale_no <> #{exclude} GROUP BY status")
    List<LocalAmountRow> localOrderAmounts(@Param("orderNo") String orderNo, @Param("exclude") String excludeNo);

    @Select(
            "SELECT * FROM aftersale_order WHERE pay_no = #{payNo} AND status NOT IN ('REFUNDED', 'RESHIPPED', 'CLOSED')")
    List<OrderRow> openByPayNo(@Param("payNo") String payNo);
}
