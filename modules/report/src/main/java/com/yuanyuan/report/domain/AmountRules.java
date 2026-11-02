package com.yuanyuan.report.domain;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * 金额一致性巡检规则（专题“价格与金额一致性”§7 每日金额巡检 AmountCheckJob；资金与结算 §8 一期日终核对）。纯函数，逐笔比较订单、支付、渠道流水与账本。
 *
 * <ul>
 *   <li>父单（前一业务日付款）：PAY_ORDER_AMOUNT 支付单应付 = 父单应付；PAID_AMOUNT 支付实收 = 父单应付；COLLECT_FLOW 货款交易的渠道收款流水 = 父单应付；
 *       LEDGER_RECEIPT 子单付款凭证借 BUYER_RECEIPT_SUSPENSE 合计 = 父单应付；LEDGER_COLLECT 现金侧收款凭证借 PLATFORM_CLEARING = 该支付单全部收款流水（含重复支付）
 *   <li>退款（前一业务日成功）：REFUND_LEDGER Σ 交易退款账本 − 扣减项（退货面单费、赠品扣减）= 退款单金额（AFTERSALE、PAID_AFTER_CLOSED、ADDRESS_CHANGE）；
 *       REFUND_FLOW 渠道退款流水 = 退款单金额；LEDGER_REFUND 现金侧退款凭证借 REFUND_SUSPENSE = 退款单金额（线上退款）；
 *       DUPLICATE_PAYMENT 单列：DUPLICATE_REFUND 退款额 = 被退交易金额，DUPLICATE_REFUND_PAID_TXN 不得退认定为货款的那笔交易
 *   <li>日级：LEDGER_SUSPENSE 截至业务日结束 BUYER_RECEIPT_SUSPENSE + REFUND_SUSPENSE 合计余额 = 0（关单后到账、重复支付的收款与退款只经过两个待匹配科目、合计抵消）
 * </ul>
 */
public final class AmountRules {

    public static final String PAY_ORDER_AMOUNT = "PAY_ORDER_AMOUNT";
    public static final String PAID_AMOUNT = "PAID_AMOUNT";
    public static final String COLLECT_FLOW = "COLLECT_FLOW";
    public static final String LEDGER_RECEIPT = "LEDGER_RECEIPT";
    public static final String LEDGER_COLLECT = "LEDGER_COLLECT";
    public static final String REFUND_LEDGER = "REFUND_LEDGER";
    public static final String REFUND_FLOW = "REFUND_FLOW";
    public static final String LEDGER_REFUND = "LEDGER_REFUND";
    public static final String DUPLICATE_REFUND = "DUPLICATE_REFUND";
    public static final String DUPLICATE_REFUND_PAID_TXN = "DUPLICATE_REFUND_PAID_TXN";
    public static final String LEDGER_SUSPENSE = "LEDGER_SUSPENSE";

    private AmountRules() {}

    /** 一条差异：diff = actual − expected。 */
    public record Diff(String checkCode, String parentOrderNo, String refNo, BigDecimal expected, BigDecimal actual) {
        public BigDecimal diff() {
            return actual.subtract(expected);
        }
    }

    /**
     * @param payOrderStatus 支付单状态，无支付单为空
     * @param collectOfPaidTxn 认定为货款的交易的 COLLECT 流水合计
     * @param collectAll 该支付单全部 COLLECT 流水合计
     * @param ledgerReceipt 子单付款凭证（PAY / 子单号）借 BUYER_RECEIPT_SUSPENSE 合计
     * @param ledgerCollect 现金侧收款凭证（PAY / 父单号）借 PLATFORM_CLEARING:* 合计
     */
    public record PaymentFacts(
            String parentOrderNo,
            BigDecimal payable,
            String payOrderStatus,
            BigDecimal payOrderAmount,
            BigDecimal paidAmount,
            BigDecimal collectOfPaidTxn,
            BigDecimal collectAll,
            BigDecimal ledgerReceipt,
            BigDecimal ledgerCollect) {}

    /**
     * @param method ONLINE / OFFLINE
     * @param tradeLedger 交易退款账本中该退款单号的金额合计
     * @param deductions 售后扣减项（退货面单费 + 赠品扣减）
     * @param flow 渠道退款流水合计
     * @param ledgerCash 现金侧退款凭证（REFUND / 退款单号）借 REFUND_SUSPENSE 合计
     * @param txnAmount 被退交易的金额
     * @param txnIsPaidTxn 被退交易是否为认定为货款的那笔
     */
    public record RefundFacts(
            String parentOrderNo,
            String refundNo,
            String bizType,
            String method,
            BigDecimal amount,
            BigDecimal tradeLedger,
            BigDecimal deductions,
            BigDecimal flow,
            BigDecimal ledgerCash,
            BigDecimal txnAmount,
            boolean txnIsPaidTxn) {}

    public static List<Diff> checkPayment(PaymentFacts f) {
        List<Diff> out = new ArrayList<>();
        String p = f.parentOrderNo();
        BigDecimal payable = nz(f.payable());
        BigDecimal payOrder = f.payOrderStatus() == null ? BigDecimal.ZERO : nz(f.payOrderAmount());
        BigDecimal paid = "PAID".equals(f.payOrderStatus()) ? nz(f.paidAmount()) : BigDecimal.ZERO;
        add(out, PAY_ORDER_AMOUNT, p, "", payable, payOrder);
        add(out, PAID_AMOUNT, p, "", payable, paid);
        add(out, COLLECT_FLOW, p, "", payable, nz(f.collectOfPaidTxn()));
        add(out, LEDGER_RECEIPT, p, "", payable, nz(f.ledgerReceipt()));
        add(out, LEDGER_COLLECT, p, "", nz(f.collectAll()), nz(f.ledgerCollect()));
        return out;
    }

    public static List<Diff> checkRefund(RefundFacts f) {
        List<Diff> out = new ArrayList<>();
        String p = f.parentOrderNo();
        String r = f.refundNo();
        BigDecimal amount = nz(f.amount());
        if ("DUPLICATE_PAYMENT".equals(f.bizType())) {
            add(out, DUPLICATE_REFUND, p, r, nz(f.txnAmount()), amount);
            if (f.txnIsPaidTxn()) {
                add(out, DUPLICATE_REFUND_PAID_TXN, p, r, BigDecimal.ZERO, amount);
            }
        } else {
            add(out, REFUND_LEDGER, p, r, nz(f.tradeLedger()).subtract(nz(f.deductions())), amount);
        }
        if ("ONLINE".equals(f.method())) {
            add(out, REFUND_FLOW, p, r, amount, nz(f.flow()));
            add(out, LEDGER_REFUND, p, r, amount, nz(f.ledgerCash()));
        }
        return out;
    }

    /**
     * 待匹配科目合计余额（借 − 贷）。为避免两侧凭证跨越午夜的在途误报，业务日结束时与宽限后（如 10 分钟）都不为 0 才算差异；
     * 记录的是业务日结束时的余额。
     */
    public static Optional<Diff> checkSuspense(BigDecimal atDayEnd, BigDecimal afterGrace) {
        if (nz(atDayEnd).signum() != 0 && nz(afterGrace).signum() != 0) {
            return Optional.of(
                    new Diff(LEDGER_SUSPENSE, "", "BUYER_RECEIPT_SUSPENSE+REFUND_SUSPENSE", BigDecimal.ZERO, atDayEnd));
        }
        return Optional.empty();
    }

    private static void add(
            List<Diff> out, String code, String parent, String ref, BigDecimal expected, BigDecimal actual) {
        if (expected.compareTo(actual) != 0) {
            out.add(new Diff(code, parent, ref, expected, actual));
        }
    }

    private static BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }
}
