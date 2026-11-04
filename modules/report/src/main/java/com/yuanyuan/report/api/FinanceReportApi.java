package com.yuanyuan.report.api;

import com.yuanyuan.common.Money;
import java.time.LocalDate;
import java.util.List;

/**
 * 财务报表（通知与统计 §7.1；迭代 4 切片 1，变更 iteration-4 #21）。调用方：web-admin“资金与结算 · 财务报表”（settlement:read）。
 * 期间 [from, to] 为业务日（America/Los_Angeles），含两端，最长 {@link #MAX_DAYS} 天。口径以账本为准，并与订单金额交叉核对（{@link CrossCheck}）。
 * 取数经报表模块跨模块只读例外（用户决定 #4）：交易金额明细与退款账本、支付退款单、结算凭证与分录。
 */
public interface FinanceReportApi {

    int MAX_DAYS = 366;

    /** 按州销售税：州 × 月（或日）。 */
    SalesTaxReport salesTaxByState(LocalDate from, LocalDate to, Granularity granularity);

    /** 按日收入与退款：每个业务日一行。 */
    DailyRevenueReport dailyRevenue(LocalDate from, LocalDate to);

    /** 账本科目余额：期初（from 之前）、本期借贷、期末（to 结束时）；借贷合计须相等。 */
    LedgerBalanceReport ledgerBalances(LocalDate from, LocalDate to);

    /**
     * 按支付方式拆分（迭代 5 切片 5E；iteration-4 #21 推后项）：每个业务日 × 渠道 × 支付方式一行，取支付资金流水 pay_flow
     * （收款、退款、手续费、拒付扣回与返还），支付方式取支付单认定为货款的那笔尝试（pay_order.paid_txn_no）。线下退款渠道为 offline。
     */
    PaymentMethodReport paymentMethods(LocalDate from, LocalDate to);

    /** 导出 CSV（同一口径）；账本科目余额借贷不平时抛 REPORT_LEDGER_UNBALANCED（导出失败并告警）。 */
    CsvFile exportCsv(ReportType type, LocalDate from, LocalDate to, Granularity granularity);

    enum ReportType {
        SALES_TAX_BY_STATE,
        DAILY_REVENUE_REFUND,
        LEDGER_BALANCE,
        /** 按支付方式拆分（迭代 5 切片 5E）。 */
        PAYMENT_METHOD
    }

    enum Granularity {
        MONTH,
        DAY
    }

    /**
     * @param period 月（yyyy-MM）或日（yyyy-MM-dd）
     * @param state 收货州（发货目的地）；未知为空串
     * @param taxableSales 有税的行与运费的净额（商品 / 运费扣除优惠，不含税与州规定费用）
     * @param exemptSales 无税的行与运费的净额
     * @param taxCollected 代收税额（行税 + 运费税）
     * @param regulatoryFee 州规定费用（如 CO、MN 零售配送费）
     * @param taxRefunded 退款冲回的税额（按退款入账日）
     * @param regulatoryFeeRefunded 退款冲回的州规定费用
     * @param netTax 代收税额 + 州规定费用 − 冲回
     * @param estimatedOrders 备用税率收单（tax_estimated）的子单数
     * @param recalcPending 其中仍待补算的子单数
     * @param recalcDifference 已补算的差异合计（正数为少收、平台承担）
     */
    record SalesTaxRow(
            String period,
            String state,
            int orders,
            Money taxableSales,
            Money exemptSales,
            Money taxCollected,
            Money regulatoryFee,
            Money taxRefunded,
            Money regulatoryFeeRefunded,
            Money netTax,
            int estimatedOrders,
            int recalcPending,
            Money recalcDifference) {}

    /** 订单侧与账本侧的交叉核对：difference = ledgerSide − orderSide。 */
    record CrossCheck(String item, Money orderSide, Money ledgerSide, Money difference, boolean matched) {}

    record SalesTaxReport(
            LocalDate from, LocalDate to, Granularity granularity, List<SalesTaxRow> rows, List<CrossCheck> checks) {}

    /**
     * 订单侧（按付款业务日）：paidOrders、itemSales、discounts（商品与运费优惠，正数）、freight、taxCollected（税 + 州规定费用）、orderPayAmount。
     * 账本侧：deferredBooked 付款入合同负债；revenueRecognized 转收入（发货 / 签收）；refundDeferred / refundRevenue 退款冲减合同负债 / 收入；
     * refundTax 退款冲回应交销售税；refundPaid 渠道实际退出（现金侧借 REFUND_SUSPENSE）；netRevenue = 转收入 − 收入冲减；
     * deferredOpening / deferredClosing 合同负债余额（贷方为正）。
     */
    record DailyRevenueRow(
            LocalDate businessDay,
            int paidOrders,
            Money itemSales,
            Money discounts,
            Money freight,
            Money taxCollected,
            Money orderPayAmount,
            Money deferredBooked,
            Money revenueRecognized,
            Money refundDeferred,
            Money refundRevenue,
            Money refundTax,
            Money refundPaid,
            Money netRevenue,
            Money deferredOpening,
            Money deferredClosing) {}

    record DailyRevenueReport(LocalDate from, LocalDate to, List<DailyRevenueRow> rows, List<CrossCheck> checks) {}

    /** 余额 = 借 − 贷（与账本查询一致）。 */
    record LedgerBalanceRow(
            String accountCode, String accountName, Money opening, Money debit, Money credit, Money closing) {}

    record LedgerBalanceReport(
            LocalDate from,
            LocalDate to,
            List<LedgerBalanceRow> rows,
            Money totalDebit,
            Money totalCredit,
            Money closingTotal,
            boolean balanced) {}

    /** @param sha256 文件内容的 SHA-256（十六进制） */
    record CsvFile(String filename, String content, int rowCount, String sha256) {}

    /**
     * 按支付方式拆分的一行。
     *
     * @param provider stripe / paypal / offline（线下退款）
     * @param method CARD / APPLE_PAY / GOOGLE_PAY / PAYPAL；找不到货款尝试时为 UNKNOWN
     * @param payments 收款笔数
     * @param collected 收款（COLLECT）
     * @param refunded 退款（REFUND）
     * @param fees 渠道手续费净额（付出为正、退回为负）
     * @param disputes 拒付净扣回（DISPUTE − DISPUTE_REVERSAL）
     * @param net 净额 = 收款 − 退款 − 手续费 − 拒付净扣回
     */
    record PaymentMethodRow(
            LocalDate businessDay,
            String provider,
            String method,
            int payments,
            Money collected,
            Money refunded,
            Money fees,
            Money disputes,
            Money net) {}

    /** @param totals 期间合计（每个渠道 × 支付方式一行，businessDay 为空） */
    record PaymentMethodReport(
            LocalDate from, LocalDate to, List<PaymentMethodRow> rows, List<PaymentMethodRow> totals) {}
}
