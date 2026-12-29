package com.yuanyuan.settlement.api;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * 商家货款只读查询（资金与结算 §7，iteration-5 #1064）。调用方：商家后台（sellerId 只取自登录会话）与运营后台。
 * 每个方法都按 sellerId 过滤，别的商家的单号按不存在处理。
 */
public interface SellerSettlementApi {

    BalanceView balance(long sellerId);

    PageResult<EntryView> entries(long sellerId, EntryFilter filter, PageQuery page);

    /** @param status CREATED / PAID / VOID，空为全部 */
    PageResult<BillView> bills(long sellerId, String status, PageQuery page);

    /** 不存在或不属于该商家：{@link SettlementError#SETTLE_BILL_NOT_FOUND}。 */
    BillView bill(long sellerId, String billNo);

    /** 正在暂停放款的订单（最多 200 条）。 */
    List<HoldView> holds(long sellerId);

    /**
     * @param pending 未到放款时点
     * @param held 因售后或拒付暂停
     * @param due 已到放款时点、等出账
     * @param billed 已出账、等付款
     * @param settled 累计已付款
     */
    record BalanceView(long sellerId, Money pending, Money held, Money due, Money billed, Money settled) {}

    /** @param status PENDING / HELD / DUE / BILLED / SETTLED；各字段空为不限 */
    record EntryFilter(String orderNo, String billNo, String status) {}

    /**
     * @param entryType SALE / REFUND / DEDUCTION / FEE / COMPENSATION / DISPUTE / ADJUSTMENT
     * @param settleAt 可放款时点，订单未签收为空
     */
    record EntryView(
            String entryNo,
            String orderNo,
            String bizNo,
            String entryType,
            Money sellerIncome,
            Money commission,
            Money otherFee,
            Money sellerAmount,
            BigDecimal commissionRate,
            String status,
            Instant settleAt,
            String billNo,
            Instant createdAt) {}

    /**
     * 净额 = 销售 + 退款（负数）+ 调账 − 扣点 − 费用。
     *
     * @param heldOrders 出账后又被暂停的订单数，大于 0 时不能登记付款
     * @param payoutError 最近一次渠道转账被拒的原因码（#1068）
     */
    record BillView(
            String billNo,
            long sellerId,
            String source,
            LocalDate periodStart,
            LocalDate periodEnd,
            int entryCount,
            Money saleAmount,
            Money refundAmount,
            Money commission,
            Money otherFee,
            Money adjustment,
            Money netAmount,
            String status,
            LocalDate paidOn,
            String payReference,
            String closeReason,
            int heldOrders,
            Instant createdAt,
            String payoutError) {

        public BillView(
                String billNo,
                long sellerId,
                String source,
                LocalDate periodStart,
                LocalDate periodEnd,
                int entryCount,
                Money saleAmount,
                Money refundAmount,
                Money commission,
                Money otherFee,
                Money adjustment,
                Money netAmount,
                String status,
                LocalDate paidOn,
                String payReference,
                String closeReason,
                int heldOrders,
                Instant createdAt) {
            this(
                    billNo,
                    sellerId,
                    source,
                    periodStart,
                    periodEnd,
                    entryCount,
                    saleAmount,
                    refundAmount,
                    commission,
                    otherFee,
                    adjustment,
                    netAmount,
                    status,
                    paidOn,
                    payReference,
                    closeReason,
                    heldOrders,
                    createdAt,
                    null);
        }
    }

    /**
     * @param holdType AFTERSALE / DISPUTE
     * @param amount 该订单被暂停的货款；败诉的拒付还包括已入单或已付的部分
     * @param lost 拒付已败诉或接受，等平台决定由谁承担（#1069）
     */
    record HoldView(
            String holdType, String refNo, long sellerId, String orderNo, Money amount, Instant heldAt, boolean lost) {

        public HoldView(String holdType, String refNo, long sellerId, String orderNo, Money amount, Instant heldAt) {
            this(holdType, refNo, sellerId, orderNo, amount, heldAt, false);
        }
    }
}
