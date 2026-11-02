package com.yuanyuan.report.infrastructure.readonly;

import com.yuanyuan.report.domain.AmountRules.PaymentFacts;
import com.yuanyuan.report.domain.AmountRules.RefundFacts;
import com.yuanyuan.report.domain.BusinessDay;
import com.yuanyuan.report.domain.ConsistencyRules;
import com.yuanyuan.report.domain.FinanceRows.AccountTotal;
import com.yuanyuan.report.domain.FinanceRows.OrderTotals;
import com.yuanyuan.report.domain.FinanceRows.PostingLine;
import com.yuanyuan.report.domain.FinanceRows.RecalcLine;
import com.yuanyuan.report.domain.FinanceRows.RefundPaid;
import com.yuanyuan.report.domain.FinanceRows.TaxLine;
import com.yuanyuan.report.domain.FinanceRows.TaxRefundLine;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * 跨模块只读查询（用户决定 #4；变更 iteration-4 #20）。只在本包内、只用 SELECT、只经 {@link ReadOnlyDb} 的只读连接；
 * 引用的表登记在 db/readonly-exceptions.yml。所有时间列为 DATETIME(3) UTC，参数按 UTC 传入。查询结果不含个人信息（收货信息只取州）。
 */
@Component
public class CrossModuleQueries {

    private final JdbcClient jdbc;

    CrossModuleQueries(ReadOnlyDb db) {
        this.jdbc = db.jdbc();
    }

    // ---------------------------------------------------------------- 账本（settlement）

    /** [from, to) 内凭证的分录，按凭证 + 科目 + 方向聚合。 */
    public List<PostingLine> postings(Instant from, Instant to) {
        return jdbc.sql("SELECT j.occurred_at, j.biz_type, p.account_code, p.direction, SUM(p.amount) AS amount"
                        + " FROM ledger_journal j JOIN ledger_posting p ON p.journal_no = j.journal_no"
                        + " WHERE j.occurred_at >= ? AND j.occurred_at < ?"
                        + " GROUP BY j.journal_no, j.occurred_at, j.biz_type, p.account_code, p.direction")
                .params(utc(from), utc(to))
                .query((rs, n) -> new PostingLine(
                        instant(rs, "occurred_at"),
                        rs.getString("biz_type"),
                        rs.getString("account_code"),
                        rs.getString("direction"),
                        rs.getBigDecimal("amount")))
                .list();
    }

    /** at 之前（不含）各科目的累计借贷。 */
    public List<AccountTotal> totalsBefore(Instant at) {
        return jdbc.sql("SELECT p.account_code,"
                        + " SUM(CASE WHEN p.direction = 'D' THEN p.amount ELSE 0 END) AS debit,"
                        + " SUM(CASE WHEN p.direction = 'C' THEN p.amount ELSE 0 END) AS credit"
                        + " FROM ledger_journal j JOIN ledger_posting p ON p.journal_no = j.journal_no"
                        + " WHERE j.occurred_at < ? GROUP BY p.account_code")
                .param(utc(at))
                .query((rs, n) -> new AccountTotal(
                        rs.getString("account_code"), rs.getBigDecimal("debit"), rs.getBigDecimal("credit")))
                .list();
    }

    /** at 之前（不含）两个待匹配科目 BUYER_RECEIPT_SUSPENSE + REFUND_SUSPENSE 的合计余额（借 − 贷）。 */
    public BigDecimal suspenseBalance(Instant at) {
        return jdbc.sql(
                        "SELECT COALESCE(SUM(CASE WHEN p.direction = 'D' THEN p.amount ELSE -p.amount END), 0)"
                                + " FROM ledger_journal j JOIN ledger_posting p ON p.journal_no = j.journal_no"
                                + " WHERE j.occurred_at < ? AND p.account_code IN ('BUYER_RECEIPT_SUSPENSE', 'REFUND_SUSPENSE')")
                .param(utc(at))
                .query(BigDecimal.class)
                .single();
    }

    // ---------------------------------------------------------------- 订单金额（trade）

    /** [from, to) 内付款的子单，按行（子单级金额 item_id 记 0）汇总税、州规定费用与其余组件。 */
    public List<TaxLine> taxLines(Instant from, Instant to) {
        return jdbc.sql("SELECT o.order_no, JSON_UNQUOTE(JSON_EXTRACT(o.receiver_snapshot, '$.state')) AS state,"
                        + " o.paid_at, o.tax_estimated, COALESCE(d.item_id, 0) AS item_id,"
                        + " SUM(CASE WHEN d.type = 'TAX' THEN d.amount ELSE 0 END) AS tax,"
                        + " SUM(CASE WHEN d.type = 'REGULATORY_FEE' THEN d.amount ELSE 0 END) AS fee,"
                        + " SUM(CASE WHEN d.type NOT IN ('TAX', 'REGULATORY_FEE') THEN d.amount ELSE 0 END) AS net"
                        + " FROM trade_order o JOIN order_amount_detail d ON d.order_no = o.order_no"
                        + " WHERE o.paid_at >= ? AND o.paid_at < ?"
                        + " GROUP BY o.order_no, state, o.paid_at, o.tax_estimated, COALESCE(d.item_id, 0)")
                .params(utc(from), utc(to))
                .query((rs, n) -> new TaxLine(
                        rs.getString("order_no"),
                        nullToEmpty(rs.getString("state")),
                        instant(rs, "paid_at"),
                        rs.getInt("tax_estimated") == 1,
                        rs.getLong("item_id"),
                        rs.getBigDecimal("tax"),
                        rs.getBigDecimal("fee"),
                        rs.getBigDecimal("net")))
                .list();
    }

    /** [from, to) 内写入交易退款账本的退款（不含关单后到账的全额退回：那笔从未计入销售），按子单 + 退款单汇总。 */
    public List<TaxRefundLine> taxRefunds(Instant from, Instant to) {
        return jdbc.sql("SELECT JSON_UNQUOTE(JSON_EXTRACT(o.receiver_snapshot, '$.state')) AS state,"
                        + " MIN(r.created_at) AS refunded_at,"
                        + " SUM(CASE WHEN r.component = 'TAX' THEN r.amount ELSE 0 END) AS tax,"
                        + " SUM(CASE WHEN r.component = 'REGULATORY_FEE' THEN r.amount ELSE 0 END) AS fee,"
                        + " SUM(CASE WHEN r.component NOT IN ('TAX', 'REGULATORY_FEE') THEN r.amount ELSE 0 END) AS net"
                        + " FROM order_refund_detail r JOIN trade_order o ON o.order_no = r.order_no"
                        + " WHERE r.created_at >= ? AND r.created_at < ? AND r.biz_type <> 'PAID_AFTER_CLOSED'"
                        + " GROUP BY r.order_no, r.refund_no, state")
                .params(utc(from), utc(to))
                .query((rs, n) -> new TaxRefundLine(
                        nullToEmpty(rs.getString("state")),
                        instant(rs, "refunded_at"),
                        rs.getBigDecimal("tax"),
                        rs.getBigDecimal("fee"),
                        rs.getBigDecimal("net")))
                .list();
    }

    /** [from, to) 内付款的降级估算子单的补算记录。 */
    public List<RecalcLine> recalcs(Instant from, Instant to) {
        return jdbc.sql("SELECT ship_to_state, paid_at, status, diff_amount FROM order_tax_recalc"
                        + " WHERE paid_at >= ? AND paid_at < ?")
                .params(utc(from), utc(to))
                .query((rs, n) -> new RecalcLine(
                        nullToEmpty(rs.getString("ship_to_state")),
                        instant(rs, "paid_at"),
                        rs.getString("status"),
                        rs.getBigDecimal("diff_amount")))
                .list();
    }

    /** [from, to) 内付款的子单金额汇总（含赔付券抵扣合计）。 */
    public List<OrderTotals> orderTotals(Instant from, Instant to) {
        return jdbc.sql("SELECT o.paid_at, o.pay_amount, o.item_amount, o.discount_amount, o.freight_amount,"
                        + " o.shipping_discount_amount, o.tax_amount, o.regulatory_fee_amount,"
                        + " (SELECT COALESCE(SUM(d.amount), 0) FROM order_amount_detail d WHERE d.order_no = o.order_no"
                        + " AND d.type = 'COUPON' AND d.purpose = 'COMPENSATION') AS compensation"
                        + " FROM trade_order o WHERE o.paid_at >= ? AND o.paid_at < ?")
                .params(utc(from), utc(to))
                .query((rs, n) -> new OrderTotals(
                        instant(rs, "paid_at"),
                        rs.getBigDecimal("pay_amount"),
                        rs.getBigDecimal("item_amount"),
                        rs.getBigDecimal("discount_amount"),
                        rs.getBigDecimal("freight_amount"),
                        rs.getBigDecimal("shipping_discount_amount"),
                        rs.getBigDecimal("tax_amount"),
                        rs.getBigDecimal("regulatory_fee_amount"),
                        rs.getBigDecimal("compensation")))
                .list();
    }

    // ---------------------------------------------------------------- 支付（payment）

    /** [from, to) 内成功的退款单。 */
    public List<RefundPaid> refundsPaid(Instant from, Instant to) {
        return jdbc.sql("SELECT finished_at, biz_type, refund_method, amount FROM refund_order"
                        + " WHERE status IN ('SUCCEEDED', 'OFFLINE_DONE') AND finished_at >= ? AND finished_at < ?")
                .params(utc(from), utc(to))
                .query((rs, n) -> new RefundPaid(
                        instant(rs, "finished_at"),
                        rs.getString("biz_type"),
                        rs.getString("refund_method"),
                        rs.getBigDecimal("amount")))
                .list();
    }

    // ---------------------------------------------------------------- 金额一致性巡检

    /** [from, to) 内付款的父单：应付、支付单、收款流水与账本（金额巡检父单部分）。 */
    public List<PaymentFacts> paymentFacts(Instant from, Instant to) {
        return jdbc.sql(
                        "SELECT p.parent_order_no, p.total_pay_amount, po.status AS pay_status, po.amount AS pay_amount,"
                                + " po.paid_amount,"
                                + " (SELECT COALESCE(SUM(f.amount), 0) FROM pay_flow f WHERE f.type = 'COLLECT'"
                                + " AND f.pay_no = po.pay_no AND f.biz_no = po.paid_txn_no) AS collect_paid,"
                                + " (SELECT COALESCE(SUM(f.amount), 0) FROM pay_flow f WHERE f.type = 'COLLECT'"
                                + " AND f.pay_no = po.pay_no) AS collect_all,"
                                + " (SELECT COALESCE(SUM(lp.amount), 0) FROM trade_order o"
                                + " JOIN ledger_journal j ON j.biz_type = 'PAY' AND j.biz_no = o.order_no"
                                + " JOIN ledger_posting lp ON lp.journal_no = j.journal_no"
                                + " AND lp.account_code = 'BUYER_RECEIPT_SUSPENSE' AND lp.direction = 'D'"
                                + " WHERE o.parent_order_no = p.parent_order_no) AS ledger_receipt,"
                                + " (SELECT COALESCE(SUM(lp.amount), 0) FROM ledger_journal j"
                                + " JOIN ledger_posting lp ON lp.journal_no = j.journal_no"
                                + " AND lp.account_code LIKE 'PLATFORM_CLEARING%' AND lp.direction = 'D'"
                                + " WHERE j.biz_type = 'PAY' AND j.biz_no = p.parent_order_no) AS ledger_collect"
                                + " FROM parent_order p LEFT JOIN pay_order po ON po.parent_order_no = p.parent_order_no"
                                + " WHERE p.paid_at >= ? AND p.paid_at < ?")
                .params(utc(from), utc(to))
                .query((rs, n) -> new PaymentFacts(
                        rs.getString("parent_order_no"),
                        rs.getBigDecimal("total_pay_amount"),
                        rs.getString("pay_status"),
                        rs.getBigDecimal("pay_amount"),
                        rs.getBigDecimal("paid_amount"),
                        rs.getBigDecimal("collect_paid"),
                        rs.getBigDecimal("collect_all"),
                        rs.getBigDecimal("ledger_receipt"),
                        rs.getBigDecimal("ledger_collect")))
                .list();
    }

    /** [from, to) 内成功的退款单：交易退款账本、售后扣减项、渠道流水与账本（金额巡检退款部分）。 */
    public List<RefundFacts> refundFacts(Instant from, Instant to) {
        return jdbc.sql(
                        "SELECT po.parent_order_no, r.refund_no, r.biz_type, r.refund_method, r.amount,"
                                + " (SELECT COALESCE(SUM(d.amount), 0) FROM order_refund_detail d"
                                + " WHERE d.biz_no = r.biz_no AND d.refund_no = r.refund_no) AS trade_ledger,"
                                + " (SELECT COALESCE(SUM(a.return_label_fee + a.gift_deduction_amount), 0) FROM aftersale_order a"
                                + " WHERE a.aftersale_no = r.biz_no AND a.refund_no = r.refund_no) AS deductions,"
                                + " (SELECT COALESCE(SUM(f.amount), 0) FROM pay_flow f WHERE f.type = 'REFUND'"
                                + " AND f.pay_no = r.pay_no AND f.biz_no = r.refund_no) AS flow,"
                                + " (SELECT COALESCE(SUM(lp.amount), 0) FROM ledger_journal j"
                                + " JOIN ledger_posting lp ON lp.journal_no = j.journal_no"
                                + " AND lp.account_code = 'REFUND_SUSPENSE' AND lp.direction = 'D'"
                                + " WHERE j.biz_type = 'REFUND' AND j.biz_no = r.refund_no) AS ledger_cash,"
                                + " t.amount AS txn_amount, CASE WHEN t.txn_no = po.paid_txn_no THEN 1 ELSE 0 END AS paid_txn"
                                + " FROM refund_order r JOIN pay_order po ON po.pay_no = r.pay_no"
                                + " LEFT JOIN pay_transaction t ON t.txn_no = r.txn_no"
                                + " WHERE r.status IN ('SUCCEEDED', 'OFFLINE_DONE') AND r.finished_at >= ? AND r.finished_at < ?")
                .params(utc(from), utc(to))
                .query((rs, n) -> new RefundFacts(
                        rs.getString("parent_order_no"),
                        rs.getString("refund_no"),
                        rs.getString("biz_type"),
                        rs.getString("refund_method"),
                        rs.getBigDecimal("amount"),
                        rs.getBigDecimal("trade_ledger"),
                        rs.getBigDecimal("deductions"),
                        rs.getBigDecimal("flow"),
                        rs.getBigDecimal("ledger_cash"),
                        rs.getBigDecimal("txn_amount"),
                        rs.getInt("paid_txn") == 1))
                .list();
    }

    // ---------------------------------------------------------------- 钱货互锁巡检

    /** [from, to) 内有变化的已付款子单：子单、售后单、发货单或退款单有更新。 */
    public List<String> consistencyCandidates(Instant from, Instant to) {
        LocalDateTime f = utc(from);
        LocalDateTime t = utc(to);
        return jdbc.sql(
                        "SELECT order_no FROM trade_order WHERE updated_at >= ? AND updated_at < ? AND paid_at IS NOT NULL"
                                + " UNION SELECT a.order_no FROM aftersale_order a WHERE a.updated_at >= ? AND a.updated_at < ?"
                                + " UNION SELECT d.order_no FROM delivery_order d WHERE d.updated_at >= ? AND d.updated_at < ?"
                                + " UNION SELECT o.order_no FROM refund_order r JOIN pay_order po ON po.pay_no = r.pay_no"
                                + " JOIN trade_order o ON o.parent_order_no = po.parent_order_no"
                                + " WHERE r.updated_at >= ? AND r.updated_at < ? ORDER BY 1")
                .params(f, t, f, t, f, t, f, t)
                .query(String.class)
                .list();
    }

    /** 一张已付款子单的五个维度事实；子单不存在或未付款返回空。 */
    public Optional<ConsistencyRules.Facts> consistencyFacts(String orderNo) {
        Optional<OrderRow> row = jdbc.sql(
                        "SELECT o.status, o.delivery_by, o.pay_amount, o.refunded_amount, o.refund_status,"
                                + " o.outbound_at, o.shipped_at, o.delivered_at, o.completed_at, o.complete_type, o.promised_ship_by,"
                                + " o.promised_delivery_to, o.address_version, o.cancel_request_no, p.pay_status,"
                                + " (SELECT COALESCE(SUM(r.amount), 0) FROM order_refund_detail r WHERE r.order_no = o.order_no)"
                                + " AS ledger_refunded,"
                                + " (SELECT COALESCE(SUM(d.amount), 0) FROM trade_order_dispute d WHERE d.order_no = o.order_no"
                                + " AND d.status IN ('LOST', 'ACCEPTED')) AS dispute_lost,"
                                + " (SELECT COUNT(*) FROM auto_complete_hold h WHERE h.order_no = o.order_no) AS hold_count"
                                + " FROM trade_order o JOIN parent_order p ON p.parent_order_no = o.parent_order_no"
                                + " WHERE o.order_no = ? AND o.paid_at IS NOT NULL")
                .param(orderNo)
                .query(CrossModuleQueries::orderRow)
                .optional();
        if (row.isEmpty()) {
            return Optional.empty();
        }
        OrderRow r = row.get();
        List<ConsistencyRules.DeliveryFact> deliveries = jdbc.sql(
                        "SELECT status, address_version, current_ship_by, promised_ship_by FROM delivery_order"
                                + " WHERE order_no = ? ORDER BY id")
                .param(orderNo)
                .query((rs, n) -> {
                    Instant current = instant(rs, "current_ship_by");
                    return new ConsistencyRules.DeliveryFact(
                            nullToEmpty(rs.getString("status")),
                            rs.getInt("address_version"),
                            current != null ? current : instant(rs, "promised_ship_by"));
                })
                .list();
        boolean pickedUp = !deliveries.isEmpty()
                && jdbc.sql("SELECT COUNT(*) FROM `package` WHERE order_no = ? AND direction <> 'RETURN'"
                                        + " AND picked_up_at IS NOT NULL")
                                .param(orderNo)
                                .query(Long.class)
                                .single()
                        > 0;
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
                endOfDay(r.promisedDeliveryTo),
                r.addressVersion,
                r.cancelRequested,
                r.holdCount,
                componentOverRefunded(orderNo),
                pickedUp,
                deliveries,
                new ConsistencyRules.CrossFacts(lines(orderNo), aftersales(orderNo), List.of(), payment(orderNo)),
                r.disputeLost));
    }

    /** 退款账本某组件累计已退超过原值（带符号比较；组合 9 交易部分）。 */
    private boolean componentOverRefunded(String orderNo) {
        List<BigDecimal[]> rows = jdbc.sql("SELECT SUM(r.amount) AS refunded,"
                        + " (SELECT COALESCE(SUM(d.amount), 0) FROM order_amount_detail d WHERE d.order_no = r.order_no"
                        + " AND COALESCE(d.item_id, 0) = r.item_id AND d.type = r.component"
                        + " AND COALESCE(d.source_id, '') = r.source_id) AS original"
                        + " FROM order_refund_detail r WHERE r.order_no = ?"
                        + " GROUP BY r.order_no, r.item_id, r.component, r.source_id")
                .param(orderNo)
                .query((rs, n) -> new BigDecimal[] {rs.getBigDecimal("original"), rs.getBigDecimal("refunded")})
                .list();
        for (BigDecimal[] c : rows) {
            BigDecimal original = nz(c[0]);
            BigDecimal refunded = nz(c[1]);
            if (refunded.signum() != 0
                    && (original.signum() != refunded.signum() || refunded.abs().compareTo(original.abs()) > 0)) {
                return true;
            }
        }
        return false;
    }

    /** 行件数、未发货仅退款已退件数与已出库件数（组合 2）。 */
    private List<ConsistencyRules.LineFact> lines(String orderNo) {
        return jdbc.sql("SELECT i.item_id, i.quantity,"
                        + " (SELECT COALESCE(SUM(ai.quantity), 0) FROM aftersale_item ai"
                        + " JOIN aftersale_order a ON a.aftersale_no = ai.aftersale_no"
                        + " WHERE a.order_no = i.order_no AND ai.item_id = i.item_id"
                        + " AND a.type = 'REFUND_ONLY_UNSHIPPED' AND a.status = 'REFUNDED') AS refunded,"
                        + " (SELECT COALESCE(SUM(pi.quantity), 0) FROM `package` pk"
                        + " JOIN package_item pi ON pi.package_no = pk.package_no"
                        + " WHERE pk.order_no = i.order_no AND pi.item_id = i.item_id AND pk.direction = 'OUTBOUND'"
                        + " AND pk.status <> 'VOIDED' AND (pk.handover_batch_no IS NOT NULL OR pk.picked_up_at IS NOT NULL))"
                        + " AS outbound"
                        + " FROM order_item i WHERE i.order_no = ? ORDER BY i.item_id")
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
        return jdbc.sql("SELECT a.aftersale_no, a.type, a.status, r.status AS refund_status FROM aftersale_order a"
                        + " LEFT JOIN refund_order r ON r.refund_no = a.refund_no WHERE a.order_no = ? ORDER BY a.id")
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
        return jdbc.sql("SELECT t.amount, t.refunded_amount, t.refunding_amount, t.dispute_lost_amount, t.refund_hold"
                        + " FROM trade_order o JOIN pay_order po ON po.parent_order_no = o.parent_order_no"
                        + " JOIN pay_transaction t ON t.txn_no = po.paid_txn_no WHERE o.order_no = ?")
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

    // ---------------------------------------------------------------- 每日对账汇总

    /** 对账明细每类最多返回的条数（与巡检差异明细一致，ReconciliationApi 契约）。 */
    public static final int DETAIL_LIMIT = 500;

    /** [from, to) 内重算出差异（diff_amount ≠ 0）的税务补算记录，按子单号排序、最多 {@link #DETAIL_LIMIT} 条。 */
    public List<TaxRecalcDiff> taxRecalcDiffs(Instant from, Instant to) {
        return jdbc.sql("""
                        SELECT order_no, ship_to_state, status, estimated_tax + estimated_fee AS estimated,
                               COALESCE(engine_tax, 0) + COALESCE(engine_fee, 0) AS recalculated, diff_amount
                        FROM order_tax_recalc
                        WHERE quoted_at >= ? AND quoted_at < ? AND diff_amount IS NOT NULL AND diff_amount <> 0
                        ORDER BY order_no LIMIT ?""")
                .params(utc(from), utc(to), DETAIL_LIMIT)
                .query((rs, n) -> new TaxRecalcDiff(
                        rs.getString("order_no"),
                        nullToEmpty(rs.getString("ship_to_state")),
                        rs.getString("status"),
                        rs.getBigDecimal("estimated"),
                        rs.getBigDecimal("recalculated"),
                        rs.getBigDecimal("diff_amount")))
                .list();
    }

    /** [from, to) 内重算出差异的税务补算记录条数（汇总计数，不受明细条数上限影响）。 */
    public int countTaxRecalcDiffs(Instant from, Instant to) {
        return jdbc.sql("""
                        SELECT COUNT(*) FROM order_tax_recalc
                        WHERE quoted_at >= ? AND quoted_at < ? AND diff_amount IS NOT NULL AND diff_amount <> 0""")
                .params(utc(from), utc(to))
                .query(Long.class)
                .single()
                .intValue();
    }

    /** 事件发布登记中 olderThan 之前发布、仍未完成的条数。 */
    public int incompleteEvents(Instant olderThan) {
        return jdbc.sql("SELECT COUNT(*) FROM EVENT_PUBLICATION WHERE completion_date IS NULL AND publication_date < ?")
                // TIMESTAMP 列由 Spring Modulith 以 java.sql.Timestamp 写入，按同一类型比较（驱动做同样的时区换算）
                .param(java.sql.Timestamp.from(olderThan))
                .query(Long.class)
                .single()
                .intValue();
    }

    public record TaxRecalcDiff(
            String orderNo,
            String shipToState,
            String status,
            BigDecimal estimated,
            BigDecimal recalculated,
            BigDecimal difference) {}

    // ---------------------------------------------------------------- 工具

    private record OrderRow(
            String status,
            String deliveryBy,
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
                rs.getString("delivery_by"),
                rs.getBigDecimal("pay_amount"),
                rs.getBigDecimal("refunded_amount"),
                rs.getString("refund_status"),
                instant(rs, "outbound_at"),
                instant(rs, "shipped_at"),
                instant(rs, "delivered_at"),
                instant(rs, "completed_at"),
                rs.getString("complete_type"),
                instant(rs, "promised_ship_by"),
                to == null ? null : to.toLocalDate(),
                version == 0 ? 1 : version,
                rs.getString("cancel_request_no") != null,
                rs.getString("pay_status"),
                rs.getBigDecimal("ledger_refunded"),
                rs.getInt("hold_count"),
                rs.getBigDecimal("dispute_lost"));
    }

    /** 承诺送达上限日的结束时刻（洛杉矶），与交易自动完成同一口径。 */
    static Instant endOfDay(LocalDate d) {
        return d == null ? null : BusinessDay.start(d.plusDays(1)).minusMillis(1);
    }

    private static Instant instant(ResultSet rs, String col) throws SQLException {
        LocalDateTime t = rs.getObject(col, LocalDateTime.class);
        return t == null ? null : t.toInstant(ZoneOffset.UTC);
    }

    private static LocalDateTime utc(Instant t) {
        return BusinessDay.utc(t);
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }

    private static BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }
}
