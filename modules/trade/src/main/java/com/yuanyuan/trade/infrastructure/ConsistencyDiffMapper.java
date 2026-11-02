package com.yuanyuan.trade.infrastructure;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * 钱货互锁禁止组合巡检（专题“交易状态机与钱货一致性”§3、§7）：只扫交易自有表，履约侧事实经 FulfillmentApi 取。结果写 trade_consistency_diff（同日同组合同单幂等）。
 * 候选范围 = 业务日窗口 [from, to) 内有变化（updated_at）的已付款子单。
 */
@Mapper
public interface ConsistencyDiffMapper {

    @Insert(
            "INSERT IGNORE INTO trade_consistency_diff (id, business_day, check_no, order_no, snapshot, status, created_at,"
                    + " updated_at) VALUES (#{id}, #{day}, #{checkNo}, #{orderNo}, #{snapshot}, 'OPEN', #{now}, #{now})")
    int insert(
            @Param("id") long id,
            @Param("day") LocalDate day,
            @Param("checkNo") int checkNo,
            @Param("orderNo") String orderNo,
            @Param("snapshot") String snapshot,
            @Param("now") LocalDateTime now);

    /** 候选子单（含退款账本合计、暂停数）；按 id 游标翻页。 */
    @Select("SELECT o.id AS id, o.order_no AS orderNo, o.status AS status, o.delivery_by AS deliveryBy,"
            + " o.pay_amount AS payAmount, o.refunded_amount AS refundedAmount, o.refund_status AS refundStatus,"
            + " o.outbound_at AS outboundAt, o.shipped_at AS shippedAt, o.delivered_at AS deliveredAt,"
            + " o.completed_at AS completedAt, o.complete_type AS completeType, o.promised_ship_by AS promisedShipBy,"
            + " o.promised_delivery_to AS promisedDeliveryTo, o.address_version AS addressVersion,"
            + " o.cancel_request_no AS cancelRequestNo, p.pay_status AS payStatus,"
            + " (SELECT COALESCE(SUM(r.amount), 0) FROM order_refund_detail r WHERE r.order_no = o.order_no) AS ledgerRefunded,"
            + " (SELECT COUNT(*) FROM auto_complete_hold h WHERE h.order_no = o.order_no) AS holdCount"
            + " FROM trade_order o JOIN parent_order p ON p.parent_order_no = o.parent_order_no"
            + " WHERE o.updated_at >= #{from} AND o.updated_at < #{to} AND o.paid_at IS NOT NULL AND o.id > #{afterId}"
            + " ORDER BY o.id LIMIT #{limit}")
    List<Map<String, Object>> candidates(
            @Param("from") LocalDateTime from,
            @Param("to") LocalDateTime to,
            @Param("afterId") long afterId,
            @Param("limit") int limit);

    /** 每个组件的累计已退与原值（带符号；禁止组合 9 交易部分）。 */
    @Select("SELECT r.item_id AS itemId, r.component AS component, r.source_id AS sourceId, SUM(r.amount) AS refunded,"
            + " (SELECT COALESCE(SUM(d.amount), 0) FROM order_amount_detail d WHERE d.order_no = r.order_no"
            + " AND COALESCE(d.item_id, 0) = r.item_id AND d.type = r.component AND COALESCE(d.source_id, '') = r.source_id)"
            + " AS original FROM order_refund_detail r WHERE r.order_no = #{no}"
            + " GROUP BY r.order_no, r.item_id, r.component, r.source_id")
    List<Map<String, Object>> componentRefunds(@Param("no") String orderNo);

    @Select(
            "SELECT check_no AS checkNo, COUNT(*) AS n FROM trade_consistency_diff WHERE status = 'OPEN' GROUP BY check_no")
    List<Map<String, Object>> openCounts();
}
