package com.yuanyuan.report.infrastructure.readonly;

import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.report.domain.ConsistencyRules;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * 钱货互锁巡检的跨模块只读查询：候选子单与一张子单的五个维度事实（从 {@link CrossModuleQueries} 拆出，iteration-5 #890；入口与
 * {@link CrossModuleQueries#CANDIDATE_PAGE} 仍在原类）。约束同原类：只用 SELECT、只经 {@link ReadOnlyDb} 的只读连接、表登记在 db/readonly-exceptions.yml。
 */
@Component
public class ConsistencyQueries {

    private final JdbcClient jdbc;

    ConsistencyQueries(ReadOnlyDb db) {
        this.jdbc = db.jdbc();
    }

    /**
     * [from, to) 内有变化的已付款子单（子单、售后单、发货单或退款单有更新），按子单号升序、子单号大于 after 的一页，最多 limit 条
     * （游标翻页，变更 iteration-4 #195：大促后一天的候选可能很多，不再一次取回）。after 为空串表示从头开始。
     */
    public List<String> consistencyCandidates(Instant from, Instant to, String after, int limit) {
        LocalDateTime f = CrossModuleQueries.utc(from);
        LocalDateTime t = CrossModuleQueries.utc(to);
        String a = after == null ? "" : after;
        return jdbc.sql("""
                        SELECT order_no FROM trade_order
                        WHERE updated_at >= ? AND updated_at < ? AND paid_at IS NOT NULL AND order_no > ?
                        UNION SELECT a.order_no FROM aftersale_order a
                        WHERE a.updated_at >= ? AND a.updated_at < ? AND a.order_no > ?
                        UNION SELECT d.order_no FROM delivery_order d
                        WHERE d.updated_at >= ? AND d.updated_at < ? AND d.order_no > ?
                        UNION SELECT o.order_no FROM refund_order r JOIN pay_order po ON po.pay_no = r.pay_no
                        JOIN trade_order o ON o.parent_order_no = po.parent_order_no
                        WHERE r.updated_at >= ? AND r.updated_at < ? AND o.order_no > ?
                        UNION SELECT v.order_no FROM voucher v
                        WHERE v.updated_at >= ? AND v.updated_at < ? AND v.order_no > ?
                        UNION SELECT c.order_no FROM credential_delivery c
                        WHERE c.updated_at >= ? AND c.updated_at < ? AND c.order_no > ?
                        UNION SELECT w.order_no FROM service_work_order w
                        WHERE w.updated_at >= ? AND w.updated_at < ? AND w.order_no > ?
                        ORDER BY 1 LIMIT ?""")
                .params(f, t, a, f, t, a, f, t, a, f, t, a, f, t, a, f, t, a, f, t, a, limit)
                .query(String.class)
                .list();
    }

    /** 一张已付款子单的五个维度事实；子单不存在或未付款返回空。 */
    public Optional<ConsistencyRules.Facts> consistencyFacts(String orderNo) {
        Optional<OrderRow> row =
                jdbc.sql("""
                        SELECT o.status, o.fulfillment_type, o.order_flow_type, o.delivery_by, o.pay_amount, o.refunded_amount, o.refund_status,
                        o.outbound_at, o.shipped_at, o.delivered_at, o.completed_at, o.complete_type, o.promised_ship_by,
                        o.promised_delivery_to, o.address_version, o.cancel_request_no, p.pay_status,
                        (SELECT COALESCE(SUM(r.amount), 0) FROM order_refund_detail r WHERE r.order_no = o.order_no)
                        AS ledger_refunded,
                        (SELECT COALESCE(SUM(d.amount), 0) FROM trade_order_dispute d WHERE d.order_no = o.order_no
                        AND d.status IN ('LOST', 'ACCEPTED')) AS dispute_lost,
                        (SELECT COUNT(*) FROM auto_complete_hold h WHERE h.order_no = o.order_no) AS hold_count
                        FROM trade_order o JOIN parent_order p ON p.parent_order_no = o.parent_order_no
                        WHERE o.order_no = ? AND o.paid_at IS NOT NULL""").param(orderNo).query(ConsistencyQueries::orderRow).optional();
        if (row.isEmpty()) {
            return Optional.empty();
        }
        OrderRow r = row.get();
        FulfillmentType type = FulfillmentType.orPhysical(
                FulfillmentType.parse(r.fulfillmentType).orElse(null));
        List<ConsistencyRules.DeliveryFact> deliveries = jdbc.sql("""
                        SELECT status, address_version, current_ship_by, promised_ship_by FROM delivery_order
                        WHERE order_no = ? ORDER BY id""")
                .param(orderNo)
                .query((rs, n) -> {
                    Instant current = CrossModuleQueries.instant(rs, "current_ship_by");
                    return new ConsistencyRules.DeliveryFact(
                            CrossModuleQueries.nullToEmpty(rs.getString("status")),
                            rs.getInt("address_version"),
                            current != null ? current : CrossModuleQueries.instant(rs, "promised_ship_by"));
                })
                .list();
        boolean pickedUp = !deliveries.isEmpty()
                && jdbc.sql("""
                        SELECT COUNT(*) FROM `package` WHERE order_no = ? AND direction <> 'RETURN'
                        AND picked_up_at IS NOT NULL""").param(orderNo).query(Long.class).single() > 0;
        return Optional.of(new ConsistencyRules.Facts(
                r.status,
                r.payStatus,
                r.deliveryBy,
                r.payAmount,
                r.refundedAmount,
                r.refundStatus,
                r.ledgerRefunded,
                r.outboundAt,
                r.shippedAt,
                r.deliveredAt,
                r.completedAt,
                r.completeType,
                r.promisedShipBy,
                CrossModuleQueries.endOfDay(r.promisedDeliveryTo),
                r.addressVersion,
                r.cancelRequested,
                r.holdCount,
                componentOverRefunded(orderNo),
                pickedUp,
                deliveries,
                new ConsistencyRules.CrossFacts(lines(orderNo), aftersales(orderNo), List.of(), payment(orderNo)),
                r.disputeLost,
                type == FulfillmentType.VOUCHER || type == FulfillmentType.CREDENTIAL ? virtual(orderNo, type) : null,
                "PHYSICAL_WITH_INSTALL".equals(r.orderFlowType) ? service(orderNo) : null,
                type));
    }

    /** 上门服务工单事实（组合 15–17，迭代 6 切片 6A）：FAILED / 超期取消留 1 小时给事件投递。 */
    private ConsistencyRules.ServiceFact service(String orderNo) {
        int open = jdbc.sql("""
                        SELECT COUNT(*) FROM service_work_order WHERE order_no = ? AND redo_of IS NULL
                        AND status NOT IN ('COMPLETED', 'FAILED', 'CANCELLED')""").param(orderNo).query(Integer.class).single();
        int failed = jdbc.sql("""
                        SELECT COUNT(*) FROM service_work_order w
                        JOIN order_item i ON i.item_id = w.item_id AND i.order_no = w.order_no
                        WHERE w.order_no = ? AND i.pay_amount > 0 AND w.updated_at < ?
                        AND (w.status = 'FAILED' OR (w.status = 'CANCELLED' AND w.cancel_reason IN ('SCHEDULE_EXPIRED', 'COMBINED_CANCELLED')))
                        AND NOT EXISTS (SELECT 1 FROM aftersale_item ai JOIN aftersale_order a ON a.aftersale_no = ai.aftersale_no
                          WHERE a.order_no = w.order_no AND ai.item_id = w.item_id AND a.status <> 'CLOSED')""")
                .params(orderNo, LocalDateTime.now(java.time.ZoneOffset.UTC).minusHours(1))
                .query(Integer.class)
                .single();
        int refunded = jdbc.sql("""
                        SELECT COUNT(*) FROM service_work_order w
                        JOIN order_item i ON i.item_id = w.item_id AND i.order_no = w.order_no
                        WHERE w.order_no = ? AND w.status NOT IN ('COMPLETED', 'FAILED', 'CANCELLED')
                        AND i.quantity <= (SELECT COALESCE(SUM(ai.quantity), 0) FROM aftersale_item ai
                          JOIN aftersale_order a ON a.aftersale_no = ai.aftersale_no
                          WHERE a.order_no = w.order_no AND ai.item_id = w.item_id AND a.status = 'REFUNDED')""").param(orderNo).query(Integer.class).single();
        return new ConsistencyRules.ServiceFact(open, failed, refunded);
    }

    /**
     * 虚拟子单的权益事实（组合 13、14；履约 voucher / credential_delivery，迭代 5 切片 5A）。口径与履约 virtualState 一致：
     * 券可用 = 未到终态且有剩余（总 − 已用 − 冻结 − 已退 − 作废）；终态 = 无冻结且（用完 / 已退 / 到期且无剩余）；凭证可用 = SENT / VIEWED。
     */
    private ConsistencyRules.VirtualFact virtual(String orderNo, FulfillmentType type) {
        if (type == FulfillmentType.VOUCHER) {
            return jdbc.sql("""
                            SELECT COUNT(*) AS units,
                            COALESCE(SUM(CASE WHEN status IN ('UNUSED', 'PARTIALLY_USED')
                              AND total_uses - used_uses - frozen_uses - refunded_uses - expired_uses > 0 THEN 1 ELSE 0 END), 0) AS active,
                            COALESCE(SUM(CASE WHEN used_uses > 0 THEN 1 ELSE 0 END), 0) AS used,
                            COALESCE(SUM(CASE WHEN frozen_uses = 0 AND (status IN ('USED_UP', 'REFUNDED') OR (status = 'EXPIRED'
                              AND total_uses - used_uses - frozen_uses - refunded_uses - expired_uses = 0)) THEN 1 ELSE 0 END), 0)
                              AS settled,
                            COALESCE(SUM(CASE WHEN status = 'EXPIRED' AND frozen_uses = 0 AND expired_at < ?
                              AND total_uses - used_uses - frozen_uses - refunded_uses - expired_uses > 0 THEN 1 ELSE 0 END), 0)
                              AS stale
                            FROM voucher WHERE order_no = ?""")
                    .params(LocalDateTime.now(java.time.ZoneOffset.UTC).minusDays(3), orderNo)
                    .query((rs, n) -> new ConsistencyRules.VirtualFact(
                            rs.getInt("units"),
                            rs.getInt("active"),
                            rs.getInt("used") > 0,
                            rs.getInt("units") > 0 && rs.getInt("settled") == rs.getInt("units"),
                            rs.getInt("stale")))
                    .single();
        }
        return jdbc.sql("""
                        SELECT COUNT(*) AS units,
                        COALESCE(SUM(CASE WHEN status IN ('SENT', 'VIEWED') THEN 1 ELSE 0 END), 0) AS active,
                        COALESCE(SUM(CASE WHEN first_viewed_at IS NOT NULL THEN 1 ELSE 0 END), 0) AS viewed,
                        COALESCE(SUM(CASE WHEN status IN ('VIEWED', 'VOIDED') THEN 1 ELSE 0 END), 0) AS settled
                        FROM credential_delivery WHERE order_no = ?""")
                .param(orderNo)
                .query((rs, n) -> new ConsistencyRules.VirtualFact(
                        rs.getInt("units"),
                        rs.getInt("active"),
                        rs.getInt("viewed") > 0,
                        rs.getInt("units") > 0 && rs.getInt("settled") == rs.getInt("units")))
                .single();
    }

    /** 退款账本某组件累计已退超过原值（带符号比较；组合 9 交易部分）。 */
    private boolean componentOverRefunded(String orderNo) {
        List<BigDecimal[]> rows = jdbc.sql("""
                        SELECT SUM(r.amount) AS refunded,
                        (SELECT COALESCE(SUM(d.amount), 0) FROM order_amount_detail d WHERE d.order_no = r.order_no
                        AND COALESCE(d.item_id, 0) = r.item_id AND d.type = r.component
                        AND COALESCE(d.source_id, '') = r.source_id) AS original
                        FROM order_refund_detail r WHERE r.order_no = ?
                        GROUP BY r.order_no, r.item_id, r.component, r.source_id""")
                .param(orderNo)
                .query((rs, n) -> new BigDecimal[] {rs.getBigDecimal("original"), rs.getBigDecimal("refunded")})
                .list();
        for (BigDecimal[] c : rows) {
            BigDecimal original = CrossModuleQueries.nz(c[0]);
            BigDecimal refunded = CrossModuleQueries.nz(c[1]);
            if (refunded.signum() != 0
                    && (original.signum() != refunded.signum() || refunded.abs().compareTo(original.abs()) > 0)) {
                return true;
            }
        }
        return false;
    }

    /** 行件数、未发货仅退款已退件数与已出库件数（组合 2）。 */
    private List<ConsistencyRules.LineFact> lines(String orderNo) {
        return jdbc.sql("""
                        SELECT i.item_id, i.quantity,
                        (SELECT COALESCE(SUM(ai.quantity), 0) FROM aftersale_item ai
                        JOIN aftersale_order a ON a.aftersale_no = ai.aftersale_no
                        WHERE a.order_no = i.order_no AND ai.item_id = i.item_id
                        AND a.type = 'REFUND_ONLY_UNSHIPPED' AND a.status = 'REFUNDED') AS refunded,
                        (SELECT COALESCE(SUM(pi.quantity), 0) FROM `package` pk
                        JOIN package_item pi ON pi.package_no = pk.package_no
                        WHERE pk.order_no = i.order_no AND pi.item_id = i.item_id AND pk.direction = 'OUTBOUND'
                        AND pk.status <> 'VOIDED' AND (pk.handover_batch_no IS NOT NULL OR pk.picked_up_at IS NOT NULL))
                        AS outbound
                        FROM order_item i WHERE i.order_no = ? ORDER BY i.item_id""")
                .param(orderNo)
                .query((rs, n) -> new ConsistencyRules.LineFact(
                        rs.getLong("item_id"),
                        rs.getBigDecimal("quantity"),
                        rs.getBigDecimal("refunded"),
                        rs.getBigDecimal("outbound")))
                .list();
    }

    /** 售后单与对应退款单状态（组合 7、10）。 */
    private List<ConsistencyRules.AftersaleFact> aftersales(String orderNo) {
        return jdbc.sql("""
                        SELECT a.aftersale_no, a.type, a.status, r.status AS refund_status FROM aftersale_order a
                        LEFT JOIN refund_order r ON r.refund_no = a.refund_no WHERE a.order_no = ? ORDER BY a.id""")
                .param(orderNo)
                .query((rs, n) -> new ConsistencyRules.AftersaleFact(
                        rs.getString("aftersale_no"),
                        rs.getString("type"),
                        rs.getString("status"),
                        rs.getString("refund_status")))
                .list();
    }

    /** 认定为货款的支付交易（组合 7、9）。 */
    private ConsistencyRules.PaymentFact payment(String orderNo) {
        return jdbc.sql("""
                        SELECT t.amount, t.refunded_amount, t.refunding_amount, t.dispute_lost_amount, t.refund_hold
                        FROM trade_order o JOIN pay_order po ON po.parent_order_no = o.parent_order_no
                        JOIN pay_transaction t ON t.txn_no = po.paid_txn_no WHERE o.order_no = ?""")
                .param(orderNo)
                .query((rs, n) -> new ConsistencyRules.PaymentFact(
                        rs.getBigDecimal("amount"),
                        rs.getBigDecimal("refunded_amount"),
                        rs.getBigDecimal("refunding_amount"),
                        rs.getBigDecimal("dispute_lost_amount"),
                        rs.getInt("refund_hold") == 1))
                .optional()
                .orElse(null);
    }

    private record OrderRow(
            String status,
            String fulfillmentType,
            String orderFlowType,
            DeliveryBy deliveryBy,
            BigDecimal payAmount,
            BigDecimal refundedAmount,
            String refundStatus,
            Instant outboundAt,
            Instant shippedAt,
            Instant deliveredAt,
            Instant completedAt,
            String completeType,
            Instant promisedShipBy,
            LocalDate promisedDeliveryTo,
            int addressVersion,
            boolean cancelRequested,
            String payStatus,
            BigDecimal ledgerRefunded,
            int holdCount,
            BigDecimal disputeLost) {}

    private static OrderRow orderRow(ResultSet rs, int n) throws SQLException {
        java.sql.Date to = rs.getDate("promised_delivery_to");
        int version = rs.getInt("address_version");
        return new OrderRow(
                rs.getString("status"),
                rs.getString("fulfillment_type"),
                rs.getString("order_flow_type"),
                DeliveryBy.parse(rs.getString("delivery_by")).orElse(null),
                rs.getBigDecimal("pay_amount"),
                rs.getBigDecimal("refunded_amount"),
                rs.getString("refund_status"),
                CrossModuleQueries.instant(rs, "outbound_at"),
                CrossModuleQueries.instant(rs, "shipped_at"),
                CrossModuleQueries.instant(rs, "delivered_at"),
                CrossModuleQueries.instant(rs, "completed_at"),
                rs.getString("complete_type"),
                CrossModuleQueries.instant(rs, "promised_ship_by"),
                to == null ? null : to.toLocalDate(),
                version == 0 ? 1 : version,
                rs.getString("cancel_request_no") != null,
                rs.getString("pay_status"),
                rs.getBigDecimal("ledger_refunded"),
                rs.getInt("hold_count"),
                rs.getBigDecimal("dispute_lost"));
    }
}
