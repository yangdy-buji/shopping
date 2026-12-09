package com.yuanyuan.report.domain;

import java.math.BigDecimal;
import java.time.Instant;

/** 财务报表的原始行（只读查询的结果，金额为 BigDecimal、币种 USD；一期只有美元）。 */
public final class FinanceRows {

    private FinanceRows() {}

    /** 一条分录按凭证聚合后的金额。direction：D 借 / C 贷。 */
    public record PostingLine(
            Instant occurredAt, String bizType, String accountCode, String direction, BigDecimal amount) {}

    /**
     * 支付资金流水按业务日 + 渠道 + 支付方式 + 流水类型 + 方向聚合（迭代 5 切片 5E）。
     *
     * @param direction 1 = 流入平台渠道余额，-1 = 流出
     */
    public record PayFlowTotal(
            Instant dayStart,
            String provider,
            String method,
            String type,
            int direction,
            int count,
            BigDecimal amount) {}

    /** 截至某时点的科目累计借贷。 */
    public record AccountTotal(String accountCode, BigDecimal debit, BigDecimal credit) {}

    /**
     * 已付款子单的一行（或子单级的运费行，itemId = 0）金额：tax = 行税 / 运费税；fee = 州规定费用；net = 其余组件（原价、运费与各类优惠）。
     */
    public record TaxLine(
            String orderNo,
            String state,
            Instant paidAt,
            boolean estimated,
            long itemId,
            BigDecimal tax,
            BigDecimal fee,
            BigDecimal net) {}

    /**
     * 一个业务日（day 为该日开始时刻）一个州的付款子单汇总（SQL 按业务日聚合，变更 iteration-4 #195）：
     * 子单数与其中降级估算的子单数；taxable / exempt 为有税 / 无税行的其余组件合计；tax、fee 为税与州规定费用。
     */
    public record TaxDayTotal(
            Instant day,
            String state,
            int orders,
            int estimatedOrders,
            BigDecimal taxable,
            BigDecimal exempt,
            BigDecimal tax,
            BigDecimal fee) {}

    /** 一张退款单在一张子单上冲回的税、州规定费用与其余组件（交易退款账本）。 */
    public record TaxRefundLine(String state, Instant refundedAt, BigDecimal tax, BigDecimal fee, BigDecimal net) {}

    /** 税务补算记录（order_tax_recalc）。 */
    public record RecalcLine(String state, Instant paidAt, String status, BigDecimal diff, int count) {
        /** 单条记录（count = 1）。 */
        public RecalcLine(String state, Instant paidAt, String status, BigDecimal diff) {
            this(state, paidAt, status, diff, 1);
        }
    }

    /** 已付款子单的金额汇总；compensationCoupon 为赔付券抵扣（负数，不冲减合同负债）。 */
    public record OrderTotals(
            Instant paidAt,
            BigDecimal payAmount,
            BigDecimal itemAmount,
            BigDecimal discount,
            BigDecimal freight,
            BigDecimal shippingDiscount,
            BigDecimal tax,
            BigDecimal fee,
            BigDecimal compensationCoupon,
            int orders) {
        /** 单张子单（orders = 1）。 */
        public OrderTotals(
                Instant paidAt,
                BigDecimal payAmount,
                BigDecimal itemAmount,
                BigDecimal discount,
                BigDecimal freight,
                BigDecimal shippingDiscount,
                BigDecimal tax,
                BigDecimal fee,
                BigDecimal compensationCoupon) {
            this(paidAt, payAmount, itemAmount, discount, freight, shippingDiscount, tax, fee, compensationCoupon, 1);
        }
    }

    /** 成功的退款单（method：ONLINE / OFFLINE）。 */
    public record RefundPaid(Instant finishedAt, String bizType, String method, BigDecimal amount) {}
}
