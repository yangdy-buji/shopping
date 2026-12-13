package com.yuanyuan.report.domain;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.report.api.FinanceReportApi.CrossCheck;
import com.yuanyuan.report.api.FinanceReportApi.DailyRevenueReport;
import com.yuanyuan.report.api.FinanceReportApi.DailyRevenueRow;
import com.yuanyuan.report.api.FinanceReportApi.Granularity;
import com.yuanyuan.report.api.FinanceReportApi.LedgerBalanceReport;
import com.yuanyuan.report.api.FinanceReportApi.LedgerBalanceRow;
import com.yuanyuan.report.api.FinanceReportApi.SalesTaxReport;
import com.yuanyuan.report.api.FinanceReportApi.SalesTaxRow;
import com.yuanyuan.report.domain.FinanceRows.AccountTotal;
import com.yuanyuan.report.domain.FinanceRows.OrderTotals;
import com.yuanyuan.report.domain.FinanceRows.PostingLine;
import com.yuanyuan.report.domain.FinanceRows.RecalcLine;
import com.yuanyuan.report.domain.FinanceRows.RefundPaid;
import com.yuanyuan.report.domain.FinanceRows.TaxDayTotal;
import com.yuanyuan.report.domain.FinanceRows.TaxLine;
import com.yuanyuan.report.domain.FinanceRows.TaxRefundLine;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * 财务报表的汇总口径（通知与统计 §7.1；资金与结算 §5 一期自营科目）。纯函数：输入只读查询的原始行，输出报表行与交叉核对。
 *
 * <ul>
 *   <li>按州销售税：订单侧按付款业务日与收货州汇总；有税（行税或运费税大于 0）的净额计应税销售额，否则计免税；退款冲回按退款入账业务日；
 *       核对：代收税额 + 州规定费用 = 账本 PAY 凭证贷 SALES_TAX_PAYABLE；冲回 = REFUND / ADJUSTMENT 凭证借 SALES_TAX_PAYABLE
 *   <li>按日收入与退款：账本为准（合同负债入账、转收入、退款冲减、冲回税、现金侧退款），订单侧列付款业务日的商品、优惠、运费、税与实付；
 *       核对：订单实付 = PAY 凭证借 BUYER_RECEIPT_SUSPENSE；订单净额（实付 − 税 − 州规定费用 − 赔付券抵扣）= PAY 凭证贷 DEFERRED_REVENUE；
 *       线上成功退款 = 现金侧 REFUND 凭证借 REFUND_SUSPENSE
 *   <li>账本科目余额：期初 = from 之前的累计（借 − 贷），本期借贷，期末 = 期初 + 借 − 贷；借贷合计相等才平衡
 * </ul>
 */
public final class FinanceReports {

    /**
     * 按支付方式拆分（迭代 5 切片 5E）：按业务日 × 渠道 × 支付方式汇总资金流水，另给期间合计。手续费：流出为正、流入（退回）为负；
     * 拒付：DISPUTE 为正、DISPUTE_REVERSAL 为负；提现（PAYOUT）不属于任何支付方式，不列入。
     */
    public static com.yuanyuan.report.api.FinanceReportApi.PaymentMethodReport paymentMethods(
            java.time.LocalDate from, java.time.LocalDate to, java.util.List<FinanceRows.PayFlowTotal> totals) {
        record Key(java.time.LocalDate day, String provider, String method) {}
        java.util.Map<Key, java.math.BigDecimal[]> acc = new java.util.TreeMap<>(
                java.util.Comparator.comparing((Key k) -> k.day() == null ? java.time.LocalDate.MIN : k.day())
                        .thenComparing(Key::provider)
                        .thenComparing(Key::method));
        for (FinanceRows.PayFlowTotal t : totals) {
            if ("PAYOUT".equals(t.type())) {
                continue;
            }
            java.time.LocalDate day = BusinessDay.of(t.dayStart());
            String provider = t.provider() == null ? "" : t.provider();
            String method = t.method() == null ? "UNKNOWN" : t.method();
            for (Key k : java.util.List.of(new Key(day, provider, method), new Key(null, provider, method))) {
                java.math.BigDecimal[] v = acc.computeIfAbsent(k, x -> new java.math.BigDecimal[] {
                    java.math.BigDecimal.ZERO,
                    java.math.BigDecimal.ZERO,
                    java.math.BigDecimal.ZERO,
                    java.math.BigDecimal.ZERO,
                    java.math.BigDecimal.ZERO
                });
                switch (t.type()) {
                    case "COLLECT" -> {
                        v[0] = v[0].add(java.math.BigDecimal.valueOf(t.count()));
                        v[1] = v[1].add(t.amount());
                    }
                    case "REFUND" -> v[2] = v[2].add(t.amount());
                    case "FEE" -> v[3] = t.direction() < 0 ? v[3].add(t.amount()) : v[3].subtract(t.amount());
                    case "DISPUTE" -> v[4] = v[4].add(t.amount());
                    case "DISPUTE_REVERSAL" -> v[4] = v[4].subtract(t.amount());
                    default -> {
                        // 其他类型不计入
                    }
                }
            }
        }
        java.util.List<com.yuanyuan.report.api.FinanceReportApi.PaymentMethodRow> rows = new java.util.ArrayList<>();
        java.util.List<com.yuanyuan.report.api.FinanceReportApi.PaymentMethodRow> sums = new java.util.ArrayList<>();
        acc.forEach((k, v) -> {
            com.yuanyuan.report.api.FinanceReportApi.PaymentMethodRow row =
                    new com.yuanyuan.report.api.FinanceReportApi.PaymentMethodRow(
                            k.day(),
                            k.provider(),
                            k.method(),
                            v[0].intValue(),
                            com.yuanyuan.common.Money.of(v[1], SiteContext.currency()),
                            com.yuanyuan.common.Money.of(v[2], SiteContext.currency()),
                            com.yuanyuan.common.Money.of(v[3], SiteContext.currency()),
                            com.yuanyuan.common.Money.of(v[4], SiteContext.currency()),
                            com.yuanyuan.common.Money.of(
                                    v[1].subtract(v[2]).subtract(v[3]).subtract(v[4]), SiteContext.currency()));
            (k.day() == null ? sums : rows).add(row);
        });
        return new com.yuanyuan.report.api.FinanceReportApi.PaymentMethodReport(from, to, rows, sums);
    }

    public static final String SALES_TAX_PAYABLE = "SALES_TAX_PAYABLE";
    public static final String DEFERRED_REVENUE = "DEFERRED_REVENUE";
    public static final String SELF_REVENUE = "SELF_REVENUE";
    public static final String BUYER_RECEIPT_SUSPENSE = "BUYER_RECEIPT_SUSPENSE";
    public static final String REFUND_SUSPENSE = "REFUND_SUSPENSE";

    private static final Set<String> REFUND_BIZ = Set.of("REFUND", "ADJUSTMENT");

    private FinanceReports() {}

    // ---------------------------------------------------------------- 按州销售税

    /** 按行明细出报表：先按业务日 + 州汇总（与 SQL 聚合同一口径，见 {@link #taxDayTotals}），再出报表。 */
    public static SalesTaxReport salesTax(
            LocalDate from,
            LocalDate to,
            Granularity granularity,
            List<TaxLine> lines,
            List<TaxRefundLine> refunds,
            List<RecalcLine> recalcs,
            List<PostingLine> postings) {
        return salesTaxFromTotals(from, to, granularity, taxDayTotals(lines), refunds, recalcs, postings);
    }

    /**
     * 行明细 → 业务日 + 州汇总：有税的行（tax &gt; 0）的其余组件计应税销售额，否则计免税；子单数按子单号去重。
     * 与 CrossModuleQueries.taxDayTotals 的 SQL 口径一致（每张子单只有一个付款时间，日计数相加即月计数）。
     */
    public static List<TaxDayTotal> taxDayTotals(List<TaxLine> lines) {
        Map<String, TaxDayTotal> out = new TreeMap<>();
        Map<String, Set<String>> orders = new HashMap<>();
        Map<String, Set<String>> estimated = new HashMap<>();
        for (TaxLine l : lines) {
            Instant day = BusinessDay.start(BusinessDay.of(l.paidAt()));
            String state = l.state() == null ? "" : l.state();
            String key = day + "|" + state;
            Set<String> os = orders.computeIfAbsent(key, k -> new HashSet<>());
            Set<String> es = estimated.computeIfAbsent(key, k -> new HashSet<>());
            os.add(l.orderNo());
            if (l.estimated()) {
                es.add(l.orderNo());
            }
            boolean taxed = nz(l.tax()).signum() > 0;
            TaxDayTotal t = out.getOrDefault(
                    key,
                    new TaxDayTotal(
                            day, state, 0, 0, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO));
            out.put(
                    key,
                    new TaxDayTotal(
                            day,
                            state,
                            os.size(),
                            es.size(),
                            taxed ? t.taxable().add(nz(l.net())) : t.taxable(),
                            taxed ? t.exempt() : t.exempt().add(nz(l.net())),
                            t.tax().add(nz(l.tax())),
                            t.fee().add(nz(l.fee()))));
        }
        return List.copyOf(out.values());
    }

    /** 按业务日 + 州汇总出按州销售税报表（取数已在 SQL 内按业务日聚合，变更 iteration-4 #195）。 */
    public static SalesTaxReport salesTaxFromTotals(
            LocalDate from,
            LocalDate to,
            Granularity granularity,
            List<TaxDayTotal> totals,
            List<TaxRefundLine> refunds,
            List<RecalcLine> recalcs,
            List<PostingLine> postings) {
        Map<String, Acc> acc = new TreeMap<>();
        BigDecimal orderTax = BigDecimal.ZERO;
        for (TaxDayTotal t : totals) {
            Acc a = acc.computeIfAbsent(key(granularity, t.day(), t.state()), k -> new Acc());
            a.orders += t.orders();
            a.estimated += t.estimatedOrders();
            a.taxable = a.taxable.add(nz(t.taxable()));
            a.exempt = a.exempt.add(nz(t.exempt()));
            a.tax = a.tax.add(nz(t.tax()));
            a.fee = a.fee.add(nz(t.fee()));
            orderTax = orderTax.add(nz(t.tax())).add(nz(t.fee()));
        }
        BigDecimal refundTax = BigDecimal.ZERO;
        for (TaxRefundLine r : refunds) {
            Acc a = acc.computeIfAbsent(key(granularity, r.refundedAt(), r.state()), k -> new Acc());
            a.taxRefunded = a.taxRefunded.add(nz(r.tax()));
            a.feeRefunded = a.feeRefunded.add(nz(r.fee()));
            refundTax = refundTax.add(nz(r.tax())).add(nz(r.fee()));
        }
        for (RecalcLine r : recalcs) {
            Acc a = acc.computeIfAbsent(key(granularity, r.paidAt(), r.state()), k -> new Acc());
            if ("PENDING".equals(r.status())) {
                a.pending += r.count();
            } else {
                a.recalcDiff = a.recalcDiff.add(nz(r.diff()));
            }
        }
        List<SalesTaxRow> rows = new ArrayList<>();
        acc.forEach((key, a) -> {
            String[] parts = key.split("\\|", -1);
            rows.add(new SalesTaxRow(
                    parts[0],
                    parts[1],
                    a.orders,
                    usd(a.taxable),
                    usd(a.exempt),
                    usd(a.tax),
                    usd(a.fee),
                    usd(a.taxRefunded),
                    usd(a.feeRefunded),
                    usd(a.tax.add(a.fee).subtract(a.taxRefunded).subtract(a.feeRefunded)),
                    a.estimated,
                    a.pending,
                    usd(a.recalcDiff)));
        });
        BigDecimal ledgerTax = sum(postings, "PAY", SALES_TAX_PAYABLE, "C");
        BigDecimal ledgerRefund = sumAny(postings, REFUND_BIZ, SALES_TAX_PAYABLE, "D");
        return new SalesTaxReport(
                from,
                to,
                granularity,
                rows,
                List.of(
                        check("代收税额 + 州规定费用 ↔ 账本 PAY 贷 SALES_TAX_PAYABLE", orderTax, ledgerTax),
                        check("退款冲回税额 ↔ 账本 REFUND / ADJUSTMENT 借 SALES_TAX_PAYABLE", refundTax, ledgerRefund)));
    }

    private static String key(Granularity g, Instant at, String state) {
        LocalDate day = BusinessDay.of(at);
        String period = g == Granularity.DAY ? day.toString() : day.toString().substring(0, 7);
        return period + "|" + (state == null ? "" : state);
    }

    private static final class Acc {
        int orders;
        int estimated;
        BigDecimal taxable = BigDecimal.ZERO;
        BigDecimal exempt = BigDecimal.ZERO;
        BigDecimal tax = BigDecimal.ZERO;
        BigDecimal fee = BigDecimal.ZERO;
        BigDecimal taxRefunded = BigDecimal.ZERO;
        BigDecimal feeRefunded = BigDecimal.ZERO;
        BigDecimal recalcDiff = BigDecimal.ZERO;
        int pending;
    }

    // ---------------------------------------------------------------- 按日收入与退款

    /**
     * @param deferredOpening from 之前的合同负债余额（贷方为正）
     */
    public static DailyRevenueReport dailyRevenue(
            LocalDate from,
            LocalDate to,
            List<OrderTotals> orders,
            List<PostingLine> postings,
            List<RefundPaid> refunds,
            BigDecimal deferredOpening) {
        Map<LocalDate, Day> days = new TreeMap<>();
        for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) {
            days.put(d, new Day());
        }
        OrderSums o = addOrders(days, orders);
        LedgerSums l = addPostings(days, postings);
        BigDecimal refundOnline = refundOnline(days, refunds);
        List<DailyRevenueRow> rows = revenueRows(days, deferredOpening);
        return new DailyRevenueReport(
                from,
                to,
                rows,
                List.of(
                        check("订单实付 ↔ 账本 PAY 借 BUYER_RECEIPT_SUSPENSE", o.orderPay(), l.receipt()),
                        check("订单净额（实付 − 税 − 州规定费用，赔付券不冲减）↔ 账本 PAY 贷 DEFERRED_REVENUE", o.orderNet(), l.deferred()),
                        check("线上成功退款 ↔ 账本 REFUND 借 REFUND_SUSPENSE（现金侧）", refundOnline, l.refundCash())));
    }

    /** 期间内订单的实付合计与净额合计（交叉核对用）。 */
    private record OrderSums(BigDecimal orderPay, BigDecimal orderNet) {}

    /** 按付款业务日累计订单金额到各日，返回实付合计与净额合计（实付 − 税 − 州规定费用 − 赔付券）。 */
    private static OrderSums addOrders(Map<LocalDate, Day> days, List<OrderTotals> orders) {
        BigDecimal orderPay = BigDecimal.ZERO;
        BigDecimal orderNet = BigDecimal.ZERO;
        for (OrderTotals o : orders) {
            Day d = days.get(BusinessDay.of(o.paidAt()));
            if (d == null) {
                continue;
            }
            d.orders += o.orders();
            d.item = d.item.add(nz(o.itemAmount()));
            d.discount = d.discount.add(nz(o.discount())).add(nz(o.shippingDiscount()));
            d.freight = d.freight.add(nz(o.freight()));
            d.tax = d.tax.add(nz(o.tax())).add(nz(o.fee()));
            d.pay = d.pay.add(nz(o.payAmount()));
            orderPay = orderPay.add(nz(o.payAmount()));
            orderNet = orderNet.add(nz(o.payAmount())
                    .subtract(nz(o.tax()))
                    .subtract(nz(o.fee()))
                    .subtract(nz(o.compensationCoupon())));
        }
        return new OrderSums(orderPay, orderNet);
    }

    /** 期间内账本侧合计：PAY 借 BUYER_RECEIPT_SUSPENSE、PAY 贷 DEFERRED_REVENUE、退款借 REFUND_SUSPENSE。 */
    private record LedgerSums(BigDecimal receipt, BigDecimal deferred, BigDecimal refundCash) {}

    /** 按发生业务日把分录累计到各日（合同负债变动、入账、确认收入、各类退款），返回账本侧合计。 */
    private static LedgerSums addPostings(Map<LocalDate, Day> days, List<PostingLine> postings) {
        BigDecimal ledgerReceipt = BigDecimal.ZERO;
        BigDecimal ledgerDeferred = BigDecimal.ZERO;
        BigDecimal ledgerRefundCash = BigDecimal.ZERO;
        for (PostingLine p : postings) {
            Day d = days.get(BusinessDay.of(p.occurredAt()));
            if (d == null) {
                continue;
            }
            BigDecimal a = nz(p.amount());
            boolean debit = "D".equals(p.direction());
            String acct = p.accountCode();
            if (DEFERRED_REVENUE.equals(acct)) {
                d.deferredMove = d.deferredMove.add(debit ? a.negate() : a);
            }
            switch (p.bizType()) {
                case "PAY" -> {
                    if (DEFERRED_REVENUE.equals(acct) && !debit) {
                        d.deferredBooked = d.deferredBooked.add(a);
                        ledgerDeferred = ledgerDeferred.add(a);
                    }
                    if (BUYER_RECEIPT_SUSPENSE.equals(acct) && debit) {
                        ledgerReceipt = ledgerReceipt.add(a);
                    }
                }
                case "REVENUE" -> {
                    if (SELF_REVENUE.equals(acct)) {
                        d.recognized = d.recognized.add(debit ? a.negate() : a);
                    }
                }
                case "REFUND", "ADJUSTMENT" -> {
                    if (debit && DEFERRED_REVENUE.equals(acct)) {
                        d.refundDeferred = d.refundDeferred.add(a);
                    } else if (debit && SELF_REVENUE.equals(acct)) {
                        d.refundRevenue = d.refundRevenue.add(a);
                    } else if (debit && SALES_TAX_PAYABLE.equals(acct)) {
                        d.refundTax = d.refundTax.add(a);
                    } else if (debit && REFUND_SUSPENSE.equals(acct)) {
                        d.refundPaid = d.refundPaid.add(a);
                        ledgerRefundCash = ledgerRefundCash.add(a);
                    }
                }
                default -> {}
            }
        }
        return new LedgerSums(ledgerReceipt, ledgerDeferred, ledgerRefundCash);
    }

    /** 期间内线上成功退款合计（按完成业务日）。 */
    private static BigDecimal refundOnline(Map<LocalDate, Day> days, List<RefundPaid> refunds) {
        BigDecimal refundOnline = BigDecimal.ZERO;
        for (RefundPaid r : refunds) {
            if ("ONLINE".equals(r.method()) && days.containsKey(BusinessDay.of(r.finishedAt()))) {
                refundOnline = refundOnline.add(nz(r.amount()));
            }
        }
        return refundOnline;
    }

    /** 逐日生成报表行，合同负债期初接上一日期末。 */
    private static List<DailyRevenueRow> revenueRows(Map<LocalDate, Day> days, BigDecimal deferredOpening) {
        List<DailyRevenueRow> rows = new ArrayList<>();
        BigDecimal opening = nz(deferredOpening);
        for (Map.Entry<LocalDate, Day> e : days.entrySet()) {
            Day d = e.getValue();
            BigDecimal closing = opening.add(d.deferredMove);
            rows.add(new DailyRevenueRow(
                    e.getKey(),
                    d.orders,
                    usd(d.item),
                    usd(d.discount),
                    usd(d.freight),
                    usd(d.tax),
                    usd(d.pay),
                    usd(d.deferredBooked),
                    usd(d.recognized),
                    usd(d.refundDeferred),
                    usd(d.refundRevenue),
                    usd(d.refundTax),
                    usd(d.refundPaid),
                    usd(d.recognized.subtract(d.refundRevenue)),
                    usd(opening),
                    usd(closing)));
            opening = closing;
        }
        return rows;
    }

    private static final class Day {
        int orders;
        BigDecimal item = BigDecimal.ZERO;
        BigDecimal discount = BigDecimal.ZERO;
        BigDecimal freight = BigDecimal.ZERO;
        BigDecimal tax = BigDecimal.ZERO;
        BigDecimal pay = BigDecimal.ZERO;
        BigDecimal deferredBooked = BigDecimal.ZERO;
        BigDecimal recognized = BigDecimal.ZERO;
        BigDecimal refundDeferred = BigDecimal.ZERO;
        BigDecimal refundRevenue = BigDecimal.ZERO;
        BigDecimal refundTax = BigDecimal.ZERO;
        BigDecimal refundPaid = BigDecimal.ZERO;
        BigDecimal deferredMove = BigDecimal.ZERO;
    }

    // ---------------------------------------------------------------- 账本科目余额

    public static LedgerBalanceReport ledgerBalances(
            LocalDate from, LocalDate to, List<AccountTotal> opening, List<PostingLine> postings) {
        Map<String, BigDecimal[]> acc = new TreeMap<>();
        for (AccountTotal t : opening) {
            BigDecimal[] a = acc.computeIfAbsent(t.accountCode(), k -> zeros());
            a[0] = a[0].add(nz(t.debit()).subtract(nz(t.credit())));
        }
        BigDecimal totalDebit = BigDecimal.ZERO;
        BigDecimal totalCredit = BigDecimal.ZERO;
        for (PostingLine p : postings) {
            BigDecimal[] a = acc.computeIfAbsent(p.accountCode(), k -> zeros());
            if ("D".equals(p.direction())) {
                a[1] = a[1].add(nz(p.amount()));
                totalDebit = totalDebit.add(nz(p.amount()));
            } else {
                a[2] = a[2].add(nz(p.amount()));
                totalCredit = totalCredit.add(nz(p.amount()));
            }
        }
        List<LedgerBalanceRow> rows = new ArrayList<>();
        BigDecimal closingTotal = BigDecimal.ZERO;
        for (Map.Entry<String, BigDecimal[]> e : acc.entrySet()) {
            BigDecimal[] a = e.getValue();
            BigDecimal closing = a[0].add(a[1]).subtract(a[2]);
            closingTotal = closingTotal.add(closing);
            rows.add(new LedgerBalanceRow(
                    e.getKey(), LedgerAccounts.name(e.getKey()), usd(a[0]), usd(a[1]), usd(a[2]), usd(closing)));
        }
        boolean balanced = totalDebit.compareTo(totalCredit) == 0 && closingTotal.signum() == 0;
        return new LedgerBalanceReport(from, to, rows, usd(totalDebit), usd(totalCredit), usd(closingTotal), balanced);
    }

    // ---------------------------------------------------------------- 工具

    private static BigDecimal sum(List<PostingLine> postings, String bizType, String account, String direction) {
        return sumAny(postings, Set.of(bizType), account, direction);
    }

    private static BigDecimal sumAny(
            List<PostingLine> postings, Set<String> bizTypes, String account, String direction) {
        BigDecimal s = BigDecimal.ZERO;
        for (PostingLine p : postings) {
            if (bizTypes.contains(p.bizType()) && account.equals(p.accountCode()) && direction.equals(p.direction())) {
                s = s.add(nz(p.amount()));
            }
        }
        return s;
    }

    private static CrossCheck check(String item, BigDecimal orderSide, BigDecimal ledgerSide) {
        BigDecimal diff = ledgerSide.subtract(orderSide);
        return new CrossCheck(item, usd(orderSide), usd(ledgerSide), usd(diff), diff.signum() == 0);
    }

    private static BigDecimal[] zeros() {
        return new BigDecimal[] {BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO};
    }

    static Money usd(BigDecimal v) {
        return Money.of(nz(v), SiteContext.currency());
    }

    private static BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }
}
