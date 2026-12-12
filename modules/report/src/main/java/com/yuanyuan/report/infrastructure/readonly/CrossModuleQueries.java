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
import com.yuanyuan.report.domain.FinanceRows.TaxDayTotal;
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
 *
 * <p>钱货互锁巡检的查询在 {@link ConsistencyQueries}（iteration-5 #890），本类保留入口。
 */
@Component
public class CrossModuleQueries {

    private final JdbcClient jdbc;
    private final ConsistencyQueries consistency;

    CrossModuleQueries(ReadOnlyDb db, ConsistencyQueries consistency) {
        this.consistency = consistency;
        this.jdbc = db.jdbc();
    }

    // ---------------------------------------------------------------- 账本（settlement）

    /**
     * [from, to) 内凭证的分录，按业务日 + 业务类型 + 科目 + 方向聚合（变更 iteration-4 #195：最长 366 天的期间不再逐凭证取回）；
     * occurredAt 为所在业务日的开始时刻。业务日边界由 {@link #dayBuckets} 在 Java 里按站点业务日时区算好传入，不依赖 MySQL 时区表。
     */
    public List<PostingLine> postings(Instant from, Instant to) {
        DayBuckets d = dayBuckets(from, to);
        return jdbc.sql(postingsSql(d))
                .params(d.paramsWith(utc(from), utc(to)))
                .query((rs, n) -> new PostingLine(
                        instant(rs, "day_start"),
                        rs.getString("biz_type"),
                        rs.getString("account_code"),
                        rs.getString("direction"),
                        rs.getBigDecimal("amount")))
                .list();
    }

    // ---------------------------------------------------------------- 支付资金流水（payment，迭代 5 切片 5E）

    /**
     * [from, to) 内的支付资金流水按业务日 + 渠道 + 支付方式 + 类型 + 方向聚合。支付方式取支付单的货款尝试（paid_txn_no）；
     * 没有货款尝试（如关单后到账的自动退款）时取该支付单最早一笔成功尝试，再没有记 UNKNOWN。
     */
    public List<com.yuanyuan.report.domain.FinanceRows.PayFlowTotal> payFlowTotals(Instant from, Instant to) {
        DayBuckets d = dayBuckets(from, to);
        return jdbc.sql(payFlowTotalsSql(d))
                .params(d.paramsWith(utc(from), utc(to)))
                .query((rs, n) -> new com.yuanyuan.report.domain.FinanceRows.PayFlowTotal(
                        instant(rs, "day_start"),
                        rs.getString("provider"),
                        rs.getString("method"),
                        rs.getString("type"),
                        rs.getInt("direction"),
                        rs.getInt("cnt"),
                        nz(rs.getBigDecimal("amount"))))
                .list();
    }

    static String payFlowTotalsSql(DayBuckets d) {
        return """
                SELECT d.s AS day_start, x.provider, x.method, x.type, x.direction, COUNT(*) AS cnt, SUM(x.amount) AS amount
                FROM %s
                JOIN (SELECT f.occurred_at, f.provider, f.type, f.direction, f.amount,
                      COALESCE(tp.method, (SELECT t2.method FROM pay_transaction t2 WHERE t2.pay_no = f.pay_no
                          AND t2.status = 'SUCCEEDED' ORDER BY t2.id LIMIT 1), 'UNKNOWN') AS method
                      FROM pay_flow f
                      LEFT JOIN pay_order o ON o.pay_no = f.pay_no
                      LEFT JOIN pay_transaction tp ON tp.txn_no = o.paid_txn_no
                      WHERE f.occurred_at >= ? AND f.occurred_at < ?) x
                ON x.occurred_at >= d.s AND x.occurred_at < d.e
                GROUP BY d.s, x.provider, x.method, x.type, x.direction""".formatted(d.table());
    }

    /** at 之前（不含）各科目的累计借贷。 */
    public List<AccountTotal> totalsBefore(Instant at) {
        return jdbc.sql("""
                        SELECT p.account_code,
                        SUM(CASE WHEN p.direction = 'D' THEN p.amount ELSE 0 END) AS debit,
                        SUM(CASE WHEN p.direction = 'C' THEN p.amount ELSE 0 END) AS credit
                        FROM ledger_journal j JOIN ledger_posting p ON p.journal_no = j.journal_no
                        WHERE j.occurred_at < ? GROUP BY p.account_code""")
                .param(utc(at))
                .query((rs, n) -> new AccountTotal(
                        rs.getString("account_code"), rs.getBigDecimal("debit"), rs.getBigDecimal("credit")))
                .list();
    }

    /** at 之前（不含）两个待匹配科目 BUYER_RECEIPT_SUSPENSE + REFUND_SUSPENSE 的合计余额（借 − 贷）。 */
    public BigDecimal suspenseBalance(Instant at) {
        return jdbc.sql("""
                        SELECT COALESCE(SUM(CASE WHEN p.direction = 'D' THEN p.amount ELSE -p.amount END), 0)
                        FROM ledger_journal j JOIN ledger_posting p ON p.journal_no = j.journal_no
                        WHERE j.occurred_at < ? AND p.account_code IN ('BUYER_RECEIPT_SUSPENSE', 'REFUND_SUSPENSE')""").param(utc(at)).query(BigDecimal.class).single();
    }

    // ---------------------------------------------------------------- 订单金额（trade）

    /**
     * [from, to) 内付款的子单按业务日 + 州汇总（变更 iteration-4 #195）：内层按子单 + 行（子单级金额 item_id 记 0）汇总税、
     * 州规定费用与其余组件，外层按行是否有税归入应税 / 免税销售额，子单数与估算子单数按子单号去重。口径与
     * {@link com.yuanyuan.report.domain.FinanceReports#taxDayTotals} 一致。
     */
    public List<TaxDayTotal> taxDayTotals(Instant from, Instant to) {
        DayBuckets d = dayBuckets(from, to);
        return jdbc.sql(taxDayTotalsSql(d))
                .params(d.paramsWith(utc(from), utc(to)))
                .query((rs, n) -> new TaxDayTotal(
                        instant(rs, "day_start"),
                        nullToEmpty(rs.getString("state")),
                        rs.getInt("orders"),
                        rs.getInt("estimated_orders"),
                        nz(rs.getBigDecimal("taxable")),
                        nz(rs.getBigDecimal("exempt")),
                        nz(rs.getBigDecimal("tax")),
                        nz(rs.getBigDecimal("fee"))))
                .list();
    }

    /**
     * 分录按业务日聚合的 SQL（参数：业务日分桶，随后 from、to）。外层再带一次整体区间条件：只靠与派生表的非等值 JOIN 限定时，
     * 优化器可能选 hash join 扫全部历史凭证；有了区间条件 ledger_journal 一定走 idx_occurred 的范围扫描。
     */
    static String postingsSql(DayBuckets d) {
        return """
                SELECT d.s AS day_start, j.biz_type, p.account_code, p.direction, SUM(p.amount) AS amount
                FROM %s
                JOIN ledger_journal j ON j.occurred_at >= d.s AND j.occurred_at < d.e
                JOIN ledger_posting p ON p.journal_no = j.journal_no
                WHERE j.occurred_at >= ? AND j.occurred_at < ?
                GROUP BY d.s, j.biz_type, p.account_code, p.direction""".formatted(d.table());
    }

    /** 付款子单按业务日 + 州汇总的 SQL（参数：业务日分桶，随后 from、to；内层子查询带整体区间条件走 idx_paid）。 */
    static String taxDayTotalsSql(DayBuckets d) {
        return """
                        SELECT d.s AS day_start, x.state, COUNT(DISTINCT x.order_no) AS orders,
                        COUNT(DISTINCT CASE WHEN x.tax_estimated = 1 THEN x.order_no END) AS estimated_orders,
                        SUM(CASE WHEN x.tax > 0 THEN x.net ELSE 0 END) AS taxable,
                        SUM(CASE WHEN x.tax > 0 THEN 0 ELSE x.net END) AS exempt,
                        SUM(x.tax) AS tax, SUM(x.fee) AS fee
                        FROM %s
                        JOIN (SELECT o.order_no, JSON_UNQUOTE(JSON_EXTRACT(o.receiver_snapshot, '$.state')) AS state,
                              o.paid_at, o.tax_estimated, COALESCE(ad.item_id, 0) AS item_id,
                              SUM(CASE WHEN ad.type = 'TAX' THEN ad.amount ELSE 0 END) AS tax,
                              SUM(CASE WHEN ad.type = 'REGULATORY_FEE' THEN ad.amount ELSE 0 END) AS fee,
                              SUM(CASE WHEN ad.type NOT IN ('TAX', 'REGULATORY_FEE') THEN ad.amount ELSE 0 END) AS net
                              FROM trade_order o JOIN order_amount_detail ad ON ad.order_no = o.order_no
                              WHERE o.paid_at >= ? AND o.paid_at < ?
                              GROUP BY o.order_no, state, o.paid_at, o.tax_estimated, COALESCE(ad.item_id, 0)) x
                        ON x.paid_at >= d.s AND x.paid_at < d.e
                        GROUP BY d.s, x.state""".formatted(d.table());
    }

    /**
     * [from, to) 内写入交易退款账本的退款（不含关单后到账的全额退回：那笔从未计入销售）：内层按子单 + 退款单汇总（时间取最早一行），
     * 外层按业务日 + 州聚合（变更 iteration-5 #858：原先逐退款单回传，366 天全部进内存）。refundedAt 为业务日起点。
     */
    public List<TaxRefundLine> taxRefunds(Instant from, Instant to) {
        DayBuckets d = dayBuckets(from, to);
        return jdbc.sql(taxRefundsSql(d))
                .params(d.paramsWith(utc(from), utc(to)))
                .query((rs, n) -> new TaxRefundLine(
                        nullToEmpty(rs.getString("state")),
                        instant(rs, "day_start"),
                        nz(rs.getBigDecimal("tax")),
                        nz(rs.getBigDecimal("fee")),
                        nz(rs.getBigDecimal("net"))))
                .list();
    }

    static String taxRefundsSql(DayBuckets d) {
        return """
                SELECT d.s AS day_start, x.state, SUM(x.tax) AS tax, SUM(x.fee) AS fee, SUM(x.net) AS net
                FROM %s
                JOIN (SELECT JSON_UNQUOTE(JSON_EXTRACT(o.receiver_snapshot, '$.state')) AS state,
                      MIN(r.created_at) AS refunded_at,
                      SUM(CASE WHEN r.component = 'TAX' THEN r.amount ELSE 0 END) AS tax,
                      SUM(CASE WHEN r.component = 'REGULATORY_FEE' THEN r.amount ELSE 0 END) AS fee,
                      SUM(CASE WHEN r.component NOT IN ('TAX', 'REGULATORY_FEE') THEN r.amount ELSE 0 END) AS net
                      FROM order_refund_detail r JOIN trade_order o ON o.order_no = r.order_no
                      WHERE r.created_at >= ? AND r.created_at < ? AND r.biz_type <> 'PAID_AFTER_CLOSED'
                      GROUP BY r.order_no, r.refund_no, state) x
                ON x.refunded_at >= d.s AND x.refunded_at < d.e
                GROUP BY d.s, x.state""".formatted(d.table());
    }

    /** [from, to) 内付款的降级估算子单的补算记录，按业务日 + 州 + 状态聚合（条数与差额合计；#858）。paidAt 为业务日起点。 */
    public List<RecalcLine> recalcs(Instant from, Instant to) {
        DayBuckets d = dayBuckets(from, to);
        return jdbc.sql(recalcsSql(d))
                .params(d.paramsWith(utc(from), utc(to)))
                .query((rs, n) -> new RecalcLine(
                        nullToEmpty(rs.getString("ship_to_state")),
                        instant(rs, "day_start"),
                        rs.getString("status"),
                        nz(rs.getBigDecimal("diff_amount")),
                        rs.getInt("cnt")))
                .list();
    }

    static String recalcsSql(DayBuckets d) {
        return """
                SELECT d.s AS day_start, r.ship_to_state, r.status, COUNT(*) AS cnt, SUM(r.diff_amount) AS diff_amount
                FROM %s
                JOIN order_tax_recalc r ON r.paid_at >= d.s AND r.paid_at < d.e
                WHERE r.paid_at >= ? AND r.paid_at < ?
                GROUP BY d.s, r.ship_to_state, r.status""".formatted(d.table());
    }

    /** [from, to) 内付款的子单金额按业务日汇总（含子单数与赔付券抵扣合计；#858：原先逐子单回传）。paidAt 为业务日起点。 */
    public List<OrderTotals> orderTotals(Instant from, Instant to) {
        DayBuckets d = dayBuckets(from, to);
        return jdbc.sql(orderTotalsSql(d))
                .params(d.paramsWith(utc(from), utc(to)))
                .query((rs, n) -> new OrderTotals(
                        instant(rs, "day_start"),
                        nz(rs.getBigDecimal("pay_amount")),
                        nz(rs.getBigDecimal("item_amount")),
                        nz(rs.getBigDecimal("discount_amount")),
                        nz(rs.getBigDecimal("freight_amount")),
                        nz(rs.getBigDecimal("shipping_discount_amount")),
                        nz(rs.getBigDecimal("tax_amount")),
                        nz(rs.getBigDecimal("regulatory_fee_amount")),
                        nz(rs.getBigDecimal("compensation")),
                        rs.getInt("orders")))
                .list();
    }

    static String orderTotalsSql(DayBuckets d) {
        return """
                SELECT d.s AS day_start, COUNT(*) AS orders, SUM(x.pay_amount) AS pay_amount,
                SUM(x.item_amount) AS item_amount, SUM(x.discount_amount) AS discount_amount,
                SUM(x.freight_amount) AS freight_amount, SUM(x.shipping_discount_amount) AS shipping_discount_amount,
                SUM(x.tax_amount) AS tax_amount, SUM(x.regulatory_fee_amount) AS regulatory_fee_amount,
                SUM(x.compensation) AS compensation
                FROM %s
                JOIN (SELECT o.paid_at, o.pay_amount, o.item_amount, o.discount_amount, o.freight_amount,
                      o.shipping_discount_amount, o.tax_amount, o.regulatory_fee_amount,
                      (SELECT COALESCE(SUM(c.amount), 0) FROM order_amount_detail c WHERE c.order_no = o.order_no
                      AND c.type = 'COUPON' AND c.purpose = 'COMPENSATION') AS compensation
                      FROM trade_order o WHERE o.paid_at >= ? AND o.paid_at < ?) x
                ON x.paid_at >= d.s AND x.paid_at < d.e
                GROUP BY d.s""".formatted(d.table());
    }

    // ---------------------------------------------------------------- 支付（payment）

    /** [from, to) 内成功的退款单，按业务日 + 业务类型 + 退款方式汇总（#858）。finishedAt 为业务日起点。 */
    public List<RefundPaid> refundsPaid(Instant from, Instant to) {
        DayBuckets d = dayBuckets(from, to);
        return jdbc.sql(refundsPaidSql(d))
                .params(d.paramsWith(utc(from), utc(to)))
                .query((rs, n) -> new RefundPaid(
                        instant(rs, "day_start"),
                        rs.getString("biz_type"),
                        rs.getString("refund_method"),
                        nz(rs.getBigDecimal("amount"))))
                .list();
    }

    static String refundsPaidSql(DayBuckets d) {
        return """
                SELECT d.s AS day_start, r.biz_type, r.refund_method, SUM(r.amount) AS amount
                FROM %s
                JOIN refund_order r ON r.finished_at >= d.s AND r.finished_at < d.e
                WHERE r.status IN ('SUCCEEDED', 'OFFLINE_DONE') AND r.finished_at >= ? AND r.finished_at < ?
                GROUP BY d.s, r.biz_type, r.refund_method""".formatted(d.table());
    }

    // ---------------------------------------------------------------- 金额一致性巡检

    /** [from, to) 内付款的父单：应付、支付单、收款流水与账本（金额巡检父单部分）。 */
    public List<PaymentFacts> paymentFacts(Instant from, Instant to) {
        return jdbc.sql("""
                        SELECT p.parent_order_no, p.total_pay_amount, po.status AS pay_status, po.amount AS pay_amount,
                        po.paid_amount,
                        (SELECT COALESCE(SUM(f.amount), 0) FROM pay_flow f WHERE f.type = 'COLLECT'
                        AND f.pay_no = po.pay_no AND f.biz_no = po.paid_txn_no) AS collect_paid,
                        (SELECT COALESCE(SUM(f.amount), 0) FROM pay_flow f WHERE f.type = 'COLLECT'
                        AND f.pay_no = po.pay_no) AS collect_all,
                        (SELECT COALESCE(SUM(lp.amount), 0) FROM trade_order o
                        JOIN ledger_journal j ON j.biz_type = 'PAY' AND j.biz_no = o.order_no
                        JOIN ledger_posting lp ON lp.journal_no = j.journal_no
                        AND lp.account_code = 'BUYER_RECEIPT_SUSPENSE' AND lp.direction = 'D'
                        WHERE o.parent_order_no = p.parent_order_no) AS ledger_receipt,
                        (SELECT COALESCE(SUM(lp.amount), 0) FROM ledger_journal j
                        JOIN ledger_posting lp ON lp.journal_no = j.journal_no
                        AND lp.account_code LIKE 'PLATFORM_CLEARING%' AND lp.direction = 'D'
                        WHERE j.biz_type = 'PAY' AND j.biz_no = p.parent_order_no) AS ledger_collect
                        FROM parent_order p LEFT JOIN pay_order po ON po.parent_order_no = p.parent_order_no
                        WHERE p.paid_at >= ? AND p.paid_at < ?""")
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
        return jdbc.sql("""
                        SELECT po.parent_order_no, r.refund_no, r.biz_type, r.refund_method, r.amount,
                        (SELECT COALESCE(SUM(d.amount), 0) FROM order_refund_detail d
                        WHERE d.biz_no = r.biz_no AND d.refund_no = r.refund_no) AS trade_ledger,
                        (SELECT COALESCE(SUM(a.return_label_fee + a.gift_deduction_amount), 0) FROM aftersale_order a
                        WHERE a.aftersale_no = r.biz_no AND a.refund_no = r.refund_no) AS deductions,
                        (SELECT COALESCE(SUM(f.amount), 0) FROM pay_flow f WHERE f.type = 'REFUND'
                        AND f.pay_no = r.pay_no AND f.biz_no = r.refund_no) AS flow,
                        (SELECT COALESCE(SUM(lp.amount), 0) FROM ledger_journal j
                        JOIN ledger_posting lp ON lp.journal_no = j.journal_no
                        AND lp.account_code = 'REFUND_SUSPENSE' AND lp.direction = 'D'
                        WHERE j.biz_type = 'REFUND' AND j.biz_no = r.refund_no) AS ledger_cash,
                        t.amount AS txn_amount, CASE WHEN t.txn_no = po.paid_txn_no THEN 1 ELSE 0 END AS paid_txn
                        FROM refund_order r JOIN pay_order po ON po.pay_no = r.pay_no
                        LEFT JOIN pay_transaction t ON t.txn_no = r.txn_no
                        WHERE r.status IN ('SUCCEEDED', 'OFFLINE_DONE') AND r.finished_at >= ? AND r.finished_at < ?""")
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

    /** 钱货互锁巡检候选每页条数。 */
    public static final int CANDIDATE_PAGE = 500;

    /** 见 {@link ConsistencyQueries#consistencyCandidates}。 */
    public List<String> consistencyCandidates(Instant from, Instant to, String after, int limit) {
        return consistency.consistencyCandidates(from, to, after, limit);
    }

    /** 见 {@link ConsistencyQueries#consistencyFacts}。 */
    public Optional<ConsistencyRules.Facts> consistencyFacts(String orderNo) {
        return consistency.consistencyFacts(orderNo);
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
                        ORDER BY order_no LIMIT ?
                        """)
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
                        WHERE quoted_at >= ? AND quoted_at < ? AND diff_amount IS NOT NULL AND diff_amount <> 0
                        """)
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

    /**
     * 业务日分桶：[from, to) 按站点业务日切开，作为派生表 d(s, e) 参与 JOIN（每个业务日一行，含夏令时切换日的 23 / 25 小时）。
     * 期间最长 366 天，参数最多 734 个。
     */
    record DayBuckets(String table, List<Object> params) {
        Object[] args() {
            return params.toArray();
        }

        Object[] paramsWith(Object... more) {
            List<Object> all = new java.util.ArrayList<>(params);
            all.addAll(List.of(more));
            return all.toArray();
        }
    }

    static DayBuckets dayBuckets(Instant from, Instant to) {
        List<Object> params = new java.util.ArrayList<>();
        StringBuilder rows = new StringBuilder();
        for (LocalDate day = BusinessDay.of(from); BusinessDay.start(day).isBefore(to); day = day.plusDays(1)) {
            Instant s = BusinessDay.start(day).isBefore(from) ? from : BusinessDay.start(day);
            Instant e = BusinessDay.end(day).isAfter(to) ? to : BusinessDay.end(day);
            rows.append(rows.isEmpty() ? "" : ", ").append("ROW(CAST(? AS DATETIME(3)), CAST(? AS DATETIME(3)))");
            params.add(utc(s));
            params.add(utc(e));
        }
        if (rows.isEmpty()) {
            // 空期间：给一个不会命中任何行的空区间，SQL 结构不变
            rows.append("ROW(CAST(? AS DATETIME(3)), CAST(? AS DATETIME(3)))");
            params.add(utc(from));
            params.add(utc(from));
        }
        return new DayBuckets("(VALUES " + rows + ") AS d (s, e)", List.copyOf(params));
    }

    /** 承诺送达上限日的结束时刻（站点业务日时区），与交易自动完成同一口径。 */
    static Instant endOfDay(LocalDate d) {
        return d == null ? null : BusinessDay.start(d.plusDays(1)).minusMillis(1);
    }

    static Instant instant(ResultSet rs, String col) throws SQLException {
        LocalDateTime t = rs.getObject(col, LocalDateTime.class);
        return t == null ? null : t.toInstant(ZoneOffset.UTC);
    }

    static LocalDateTime utc(Instant t) {
        return BusinessDay.utc(t);
    }

    static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }

    static BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }
}
