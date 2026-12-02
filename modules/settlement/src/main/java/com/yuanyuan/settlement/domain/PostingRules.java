package com.yuanyuan.settlement.domain;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.events.aftersale.AftersaleRefunded;
import com.yuanyuan.events.aftersale.RefundSplitBrief;
import com.yuanyuan.events.aftersale.RefundedItem;
import com.yuanyuan.events.cs.CompensationPaid;
import com.yuanyuan.events.fulfillment.PackageLineBrief;
import com.yuanyuan.events.fulfillment.PackageShipped;
import com.yuanyuan.events.fulfillment.ShippingLabelCharged;
import com.yuanyuan.events.inventory.ReturnRestocked;
import com.yuanyuan.events.inventory.StockValueChanged;
import com.yuanyuan.events.payment.PayFlowRecorded;
import com.yuanyuan.events.supply.SupplierClaimSettled;
import com.yuanyuan.events.trade.AdjustmentSplit;
import com.yuanyuan.events.trade.OrderAdjustmentRefunded;
import com.yuanyuan.events.trade.OrderPaid;
import com.yuanyuan.settlement.api.SettlementError;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 记账规则（资金与结算 §5，迭代 2 账本最小版，决定 #3：付款只记合同负债，转收入留迭代 3）。纯函数，借贷平衡由 {@link Journal} 校验。
 *
 * <ul>
 *   <li>PayFlowRecorded（现金侧）：COLLECT 借 PLATFORM_CLEARING:{渠道} / 贷 BUYER_RECEIPT_SUSPENSE；FEE 借 CHANNEL_FEE / 贷 PLATFORM_CLEARING；
 *       REFUND 借 REFUND_SUSPENSE / 贷 PLATFORM_CLEARING（退款不冲回手续费）。凭证 bizType = PAY / FEE / REFUND，bizNo = 父单号（退款为退款单号）
 *   <li>OrderPaid（业务侧，按子单，一期自营）：借 BUYER_RECEIPT_SUSPENSE（实付）；贷 SALES_TAX_PAYABLE（TAX + REGULATORY_FEE）、
 *       DEFERRED_REVENUE（其余组件：商品与运费扣除全部优惠后的净额）；赔付券（COUPON 且 purpose = COMPENSATION）不冲减收入，
 *       另借 COMPENSATION_COUPON_LIABILITY。明细之和须等于 payAmount，否则 SETTLE_EVENT_AMOUNT_MISMATCH。凭证 bizType = PAY，bizNo = 子单号
 * </ul>
 * 金额为 0 的分录不写。迭代 4 追加拒付：DISPUTE / DISPUTE_REVERSAL / 拒付费 FEE 与 DisputeClosed 败诉；切片 P 追加 PAYOUT（借 PLATFORM_BANK）
 * 与线下退款（provider = offline 的 REFUND 贷 PLATFORM_BANK）。
 */
public final class PostingRules {

    public static final String PLATFORM_CLEARING = "PLATFORM_CLEARING";
    public static final String BUYER_RECEIPT_SUSPENSE = "BUYER_RECEIPT_SUSPENSE";
    public static final String REFUND_SUSPENSE = "REFUND_SUSPENSE";
    public static final String CHANNEL_FEE = "CHANNEL_FEE";
    public static final String SALES_TAX_PAYABLE = "SALES_TAX_PAYABLE";
    public static final String DEFERRED_REVENUE = "DEFERRED_REVENUE";
    public static final String COMPENSATION_COUPON_LIABILITY = "COMPENSATION_COUPON_LIABILITY";
    public static final String SELF_REVENUE = "SELF_REVENUE";
    public static final String SELF_LOGISTICS_COST = "SELF_LOGISTICS_COST";
    public static final String LOGISTICS_PAYABLE = "LOGISTICS_PAYABLE";
    public static final String LOGISTICS_RECEIVABLE = "LOGISTICS_RECEIVABLE";
    public static final String COMPENSATION_EXPENSE = "COMPENSATION_EXPENSE";
    public static final String COMPENSATION_ADVANCE = "COMPENSATION_ADVANCE";
    public static final String PLATFORM_BANK = "PLATFORM_BANK";
    public static final String DISPUTE_HOLD = "DISPUTE_HOLD";
    public static final String DISPUTE_LOSS = "DISPUTE_LOSS";
    public static final String DISPUTE_FEE = "DISPUTE_FEE";
    /** 自营销售成本 / 库存商品（资金与结算 §5 科目表；一期收尾切片 D 起记账，变更 iteration-4 #400）。 */
    public static final String SELF_COGS = "SELF_COGS";

    public static final String INVENTORY_ASSET = "INVENTORY_ASSET";
    /** 应付采购款（切片 D2，变更 iteration-4 #403）：采购入库的贷方；付款分录（借本科目、贷 PLATFORM_BANK）随财务付款登记，一期未做。 */
    public static final String PURCHASE_PAYABLE = "PURCHASE_PAYABLE";
    /** 存货盘盈盘亏 / 损失（切片 D2，变更 iteration-4 #404）：盘点与数量调整差异、报损（残次零账面）、首次定价补记。 */
    public static final String INVENTORY_GAIN_LOSS = "INVENTORY_GAIN_LOSS";
    /** 期初权益（切片 D2，变更 iteration-4 #405）：期初库存录入的贷方，财务月结时转入留存收益或所有者权益。 */
    public static final String OPENING_BALANCE_EQUITY = "OPENING_BALANCE_EQUITY";
    /**
     * 直发销售成本（平台 SPI S7，用户 2026-11-21 决定 S7-1：单列，便于分开看自营与直发毛利；platform-spi #897）。直发订单按采购单实际成本个别计价，
     * 包裹出库时确认。会计要求并入 SELF_COGS 时只改本常量的值。
     */
    public static final String DROPSHIP_COGS = "DROPSHIP_COGS";
    /** 供应商预付款（CJ 等预充值钱包余额；用户 2026-11-21 决定 S9-2 按预付账款处理）：充值借本科目、贷银行存款，直发成本与索赔退回余额对冲本科目。 */
    public static final String SUPPLIER_PREPAID = "SUPPLIER_PREPAID";
    /** 供应商索赔应收（供应商同意赔付、款项线下收回）。 */
    public static final String SUPPLIER_CLAIM_RECEIVABLE = "SUPPLIER_CLAIM_RECEIVABLE";
    /** 供应商索赔冲减凭证的 bizType（bizNo = 索赔单号）。 */
    public static final String SUPPLIER_CLAIM = "SUPPLIER_CLAIM";
    /** 预充值付款方式（supply_supplier.payment_mode）：直发成本贷 SUPPLIER_PREPAID；其余付款方式贷 PURCHASE_PAYABLE。 */
    public static final String PREPAID_WALLET = "PREPAID_WALLET";

    /** 库存价值变动凭证的 bizType（StockValueChanged）。 */
    public static final String INVENTORY = "INVENTORY";
    /** COGS 凭证的 bizType。 */
    public static final String COGS = "COGS";
    /** 一期自营卖家（平台是唯一卖家）。 */
    public static final long SELF_SELLER_ID = 1L;

    private PostingRules() {}

    /** 计入应交销售税的金额组件：税与州规定费用（专题“价格与金额一致性”§4.3）。 */
    static boolean isTax(String component) {
        return "TAX".equals(component) || "REGULATORY_FEE".equals(component);
    }

    /** 赔付券：不属于对本单的折扣，收入按原价确认，券面额冲减赔付券负债（变更 #69）。 */
    static boolean isCompensationCoupon(String component, String purpose) {
        return "COUPON".equals(component) && "COMPENSATION".equals(purpose);
    }

    private static List<OrderPaid.AmountDetailBrief> details(OrderPaid e) {
        return e.details() == null ? List.of() : e.details();
    }

    /** 线下退款（支票 / 银行转账）资金流水的 provider：资金从平台银行账户出，不经渠道余额（变更 iteration-4 #362）。 */
    public static final String OFFLINE_PROVIDER = "offline";

    /** 现金科目：渠道流水记 PLATFORM_CLEARING:{渠道}；线下退款记 PLATFORM_BANK。 */
    public static String clearing(String provider) {
        if (OFFLINE_PROVIDER.equalsIgnoreCase(provider)) {
            return PLATFORM_BANK;
        }
        return PLATFORM_CLEARING + ":" + (provider == null ? "UNKNOWN" : provider.toUpperCase(Locale.ROOT));
    }

    /** @return 凭证；不需要记账的流水类型返回 null */
    public static Journal forPayFlow(PayFlowRecorded e) {
        String clearing = clearing(e.provider());
        Money a = e.amount();
        return switch (e.type()) {
            case "COLLECT" ->
                Journal.of(
                        "PAY",
                        e.parentOrderNo() != null ? e.parentOrderNo() : e.payNo(),
                        e.eventId(),
                        e.occurredAt(),
                        List.of(Posting.debit(clearing, a), Posting.credit(BUYER_RECEIPT_SUSPENSE, a)));
            case "FEE" ->
                "DISPUTE".equals(e.refBizType())
                        ? disputeFee(e, clearing)
                        : Journal.of(
                                "FEE",
                                e.parentOrderNo() != null ? e.parentOrderNo() : e.flowNo(),
                                e.eventId(),
                                e.occurredAt(),
                                List.of(Posting.debit(CHANNEL_FEE, a), Posting.credit(clearing, a)));
            case "DISPUTE" ->
                // 拒付开立：渠道扣走争议金额，挂 DISPUTE_HOLD（资金与结算 §5“拒付开立”）
                Journal.of(
                        "DISPUTE",
                        e.refBizNo() != null ? e.refBizNo() : e.flowNo(),
                        e.eventId(),
                        e.occurredAt(),
                        List.of(Posting.debit(DISPUTE_HOLD, a), Posting.credit(clearing, a)));
            case "DISPUTE_REVERSAL" ->
                // 拒付胜诉：渠道返还争议金额
                Journal.of(
                        "DISPUTE",
                        e.refBizNo() != null ? e.refBizNo() : e.flowNo(),
                        e.eventId(),
                        e.occurredAt(),
                        List.of(Posting.debit(clearing, a), Posting.credit(DISPUTE_HOLD, a)));
            case "REFUND" ->
                Journal.of(
                        "REFUND",
                        e.refBizNo() != null ? e.refBizNo() : e.flowNo(),
                        e.eventId(),
                        e.occurredAt(),
                        List.of(Posting.debit(REFUND_SUSPENSE, a), Posting.credit(clearing, a)));
            case "PAYOUT" ->
                // 渠道提现到银行（资金与结算 §5“提现到银行”；日对账自动补写 PAYOUT 流水，变更 iteration-4 #365）：
                // 借 PLATFORM_BANK 贷 PLATFORM_CLEARING:{渠道}；渠道退回失败的提现（direction +1）反向
                Journal.of(
                        "PAYOUT",
                        e.refBizNo() != null ? e.refBizNo() : e.flowNo(),
                        e.eventId(),
                        e.occurredAt(),
                        e.direction() > 0
                                ? List.of(Posting.debit(clearing, a), Posting.credit(PLATFORM_BANK, a))
                                : List.of(Posting.debit(PLATFORM_BANK, a), Posting.credit(clearing, a)));
            default -> null;
        };
    }

    /**
     * 拒付费（PayFlowRecorded FEE，refBizType = DISPUTE）：付出（direction -1）借 DISPUTE_FEE 贷 PLATFORM_CLEARING；
     * 胜诉退回的应诉费（direction +1）借 PLATFORM_CLEARING 贷 DISPUTE_FEE。金额以渠道流水为准，不写死（资金与结算 §5 段末）。
     */
    static Journal disputeFee(PayFlowRecorded e, String clearing) {
        Money a = e.amount();
        List<Posting> ps = e.direction() > 0
                ? List.of(Posting.debit(clearing, a), Posting.credit(DISPUTE_FEE, a))
                : List.of(Posting.debit(DISPUTE_FEE, a), Posting.credit(clearing, a));
        return Journal.of("DISPUTE", e.refBizNo() != null ? e.refBizNo() : e.flowNo(), e.eventId(), e.occurredAt(), ps);
    }

    /**
     * 拒付败诉或接受（DisputeClosed LOST / ACCEPTED；资金与结算 §5“拒付败诉”）：借 DISPUTE_LOSS（拒付金额 − 税）、SALES_TAX_PAYABLE（税冲回），
     * 贷 DISPUTE_HOLD（拒付金额）。税额由调用方按子单用 pricing-core DisputeSplit 拆出（与交易 TaxProvider.reverse 同口径）。
     * 凭证 bizType = DISPUTE，bizNo = 拒付号。
     */
    public static Journal forDisputeLost(String disputeNo, String sourceEventId, Instant at, Money amount, Money tax) {
        return Journal.of(
                "DISPUTE",
                disputeNo,
                sourceEventId,
                at,
                List.of(
                        Posting.debit(DISPUTE_LOSS, amount.minus(tax)),
                        Posting.debit(SALES_TAX_PAYABLE, tax),
                        Posting.credit(DISPUTE_HOLD, amount)));
    }

    /**
     * 拒付败诉后取消未出库子单（OrderClosed reason = DISPUTE_LOST；变更 iteration-4 #130）：该子单剩余合同负债冲到 DISPUTE_LOSS——
     * 借 DEFERRED_REVENUE 贷 DISPUTE_LOSS。拒付损失凭证（{@link #forDisputeLost}）按拒付金额全额记损失，货未发出的部分在此冲回，
     * 两张凭证不重复、各自借贷平衡。凭证 bizType = DISPUTE，bizNo = 子单号；金额为 0 返回 null。
     */
    public static Journal forDisputeCancelReversal(
            String orderNo, String sourceEventId, Instant at, Money deferredLeft) {
        if (deferredLeft == null || deferredLeft.isZero()) {
            return null;
        }
        return Journal.of(
                "DISPUTE",
                orderNo,
                sourceEventId,
                at,
                List.of(Posting.debit(DEFERRED_REVENUE, deferredLeft), Posting.credit(DISPUTE_LOSS, deferredLeft)));
    }

    /** OrderPaid 凭证中贷记 SALES_TAX_PAYABLE 的金额（TAX + REGULATORY_FEE）。 */
    public static Money taxOf(OrderPaid e) {
        Money tax = Money.zero(e.payAmount().currency());
        for (OrderPaid.AmountDetailBrief d : details(e)) {
            if (isTax(d.component())) {
                tax = tax.plus(d.amount());
            }
        }
        return tax;
    }

    /** 付款凭证（PAY / 子单号）；全零子单返回 null（不出凭证，收入确认台账照常建行）。 */
    public static Journal forOrderPaid(OrderPaid e) {
        Money pay = e.payAmount();
        Money zero = Money.zero(pay.currency());
        Money tax = zero;
        Money deferred = zero;
        Money compensation = zero;
        Money sum = zero;
        for (OrderPaid.AmountDetailBrief d : details(e)) {
            Money m = d.amount();
            sum = sum.plus(m);
            if (isTax(d.component())) {
                tax = tax.plus(m);
            } else if (isCompensationCoupon(d.component(), d.purpose())) {
                // 赔付券不属于对本单的折扣：收入按原价，券面额冲减赔付券负债
                compensation = compensation.plus(m.negate());
            } else {
                deferred = deferred.plus(m);
            }
        }
        if (sum.compareTo(pay) != 0) {
            throw new BizException(
                    SettlementError.SETTLE_EVENT_AMOUNT_MISMATCH,
                    MessageText.variant(
                            SettlementError.SETTLE_EVENT_AMOUNT_MISMATCH,
                            "payDetails",
                            e.bizNo(),
                            sum.toPlainString(),
                            pay.toPlainString()));
        }
        if (pay.isZero() && tax.isZero() && deferred.isZero() && compensation.isZero()) {
            // 全零子单（如赠品与主商品不同仓时单独成组的赠品子单：原价与等额 GIFT_PROMO 相抵）：不出凭证，
            // 与 forRecognition / forAftersaleRefunded 的“0 不出凭证”一致（交易缺陷修复 iteration-4 #287）
            return null;
        }
        List<Posting> ps = new ArrayList<>();
        ps.add(Posting.debit(BUYER_RECEIPT_SUSPENSE, pay));
        ps.add(Posting.debit(COMPENSATION_COUPON_LIABILITY, compensation));
        ps.add(Posting.credit(SALES_TAX_PAYABLE, tax));
        ps.add(Posting.credit(DEFERRED_REVENUE, deferred));
        return Journal.of("PAY", e.bizNo(), e.eventId(), e.occurredAt(), ps);
    }

    /** OrderPaid 凭证中贷记合同负债的净额（收入确认台账的 deferred_booked）。 */
    public static Money deferredOf(OrderPaid e) {
        Money deferred = Money.zero(e.payAmount().currency());
        for (OrderPaid.AmountDetailBrief d : details(e)) {
            if (!isTax(d.component()) && !isCompensationCoupon(d.component(), d.purpose())) {
                deferred = deferred.plus(d.amount());
            }
        }
        return deferred;
    }

    // ---------------------------------------------------------------- 迭代 3（切片 4）

    /**
     * 自营收入确认（资金与结算 §5“自营收入确认（一期）”；用户决定 #2）：借 DEFERRED_REVENUE 贷 SELF_REVENUE，金额 = 合同负债余额（入账 − 确认前退款）。
     * 金额为 0（发货前已全额退款、零元子单）返回 null，不生成凭证。凭证 bizType = REVENUE，bizNo = 子单号。
     */
    public static Journal forRecognition(String orderNo, String sourceEventId, Instant at, Money amount) {
        if (amount == null || amount.isZero()) {
            return null;
        }
        return Journal.of(
                "REVENUE",
                orderNo,
                sourceEventId,
                at,
                List.of(Posting.debit(DEFERRED_REVENUE, amount), Posting.credit(SELF_REVENUE, amount)));
    }

    /**
     * 退款拆分的分解：行与运费拆分之和 S，其中税（TAX + REGULATORY_FEE）T、赔付券（COUPON 且 purpose = COMPENSATION，带符号为负）C；
     * 冲减收入（或合同负债）R = S − T − C − 赠品扣减 − 重新上架费（扣减项视为已售出，留在收入中；赔付券不是对本单的折扣，收入按不含赔付券的毛额冲减）；
     * 买家承担的退货面单费冲减 SELF_LOGISTICS_COST。退款总额须 = S − 面单费 − 赠品扣减 − 上架费。
     *
     * @param compensation 赔付券部分（正数）：贷记 COMPENSATION_COUPON_LIABILITY（与付款时借记对称，变更 iteration-4 #360）
     */
    public record RefundBreakdown(Money revenue, Money tax, Money labelFee, Money refundTotal, Money compensation) {

        /** 不含赔付券的构造器（改地址差额等）。 */
        public RefundBreakdown(Money revenue, Money tax, Money labelFee, Money refundTotal) {
            this(revenue, tax, labelFee, refundTotal, Money.zero(refundTotal.currency()));
        }
    }

    public static RefundBreakdown breakdown(AftersaleRefunded e) {
        Money zero = Money.zero(e.refundTotal().currency());
        Money s = zero;
        Money t = zero;
        Money c = zero;
        List<RefundSplitBrief> all = new ArrayList<>();
        for (RefundedItem i : e.items() == null ? List.<RefundedItem>of() : e.items()) {
            if (i.splits() != null) {
                all.addAll(i.splits());
            }
        }
        if (e.freightSplits() != null) {
            all.addAll(e.freightSplits());
        }
        for (RefundSplitBrief b : all) {
            s = s.plus(b.amount());
            if (isTax(b.component())) {
                t = t.plus(b.amount());
            } else if (isCompensationCoupon(b.component(), b.purpose())) {
                c = c.plus(b.amount());
            }
        }
        Money label = nz(e.returnLabelFee(), zero);
        Money gift = nz(e.giftDeduction(), zero);
        Money restock = nz(e.restockingFee(), zero);
        Money expected = s.minus(label).minus(gift).minus(restock);
        if (expected.compareTo(e.refundTotal()) != 0) {
            throw new BizException(
                    SettlementError.SETTLE_EVENT_AMOUNT_MISMATCH,
                    MessageText.variant(
                            SettlementError.SETTLE_EVENT_AMOUNT_MISMATCH,
                            "refundSplits",
                            e.refundNo(),
                            expected.toPlainString(),
                            e.refundTotal().toPlainString()));
        }
        return new RefundBreakdown(
                s.minus(t).minus(c).minus(gift).minus(restock), t, label, e.refundTotal(), c.negate());
    }

    /**
     * 自营退款分录（资金与结算 §5“退款拆分”“赠品扣减”自营口径）：借 SELF_REVENUE（已转收入）或 DEFERRED_REVENUE（未转）R、借 SALES_TAX_PAYABLE T；
     * 贷 REFUND_SUSPENSE（实退）、贷 SELF_LOGISTICS_COST（买家承担的退货面单费）、贷 COMPENSATION_COUPON_LIABILITY（赔付券部分，
     * 冲回付款时借记的赔付券负债；变更 iteration-4 #360）。凭证 bizType = REFUND，bizNo = 子单号。
     */
    public static Journal forAftersaleRefunded(AftersaleRefunded e, RefundBreakdown b, boolean recognized) {
        if (b.revenue().isZero()
                && b.tax().isZero()
                && b.refundTotal().isZero()
                && b.labelFee().isZero()) {
            return null; // 全零（如只退回赠品行）：不出凭证
        }
        return Journal.of(
                "REFUND",
                e.orderNo(),
                e.eventId(),
                e.occurredAt(),
                List.of(
                        Posting.debit(recognized ? SELF_REVENUE : DEFERRED_REVENUE, b.revenue()),
                        Posting.debit(SALES_TAX_PAYABLE, b.tax()),
                        Posting.credit(REFUND_SUSPENSE, b.refundTotal()),
                        Posting.credit(SELF_LOGISTICS_COST, b.labelFee()),
                        Posting.credit(COMPENSATION_COUPON_LIABILITY, b.compensation())));
    }

    /** 改地址差额退款的分解：运费净额（FREIGHT + SHIPPING_PROMO）冲收入或合同负债，税与州规定费用冲 SALES_TAX_PAYABLE。 */
    public static RefundBreakdown breakdown(OrderAdjustmentRefunded e) {
        Money zero = Money.zero(SiteContext.currency());
        Money revenue = zero;
        Money tax = zero;
        for (AdjustmentSplit s : e.splits() == null ? List.<AdjustmentSplit>of() : e.splits()) {
            if (isTax(s.component())) {
                tax = tax.plus(s.amount());
            } else {
                revenue = revenue.plus(s.amount());
            }
        }
        return new RefundBreakdown(revenue, tax, zero, revenue.plus(tax));
    }

    /** @return 差额为 0 时返回 null */
    public static Journal forAdjustmentRefunded(OrderAdjustmentRefunded e, RefundBreakdown b, boolean recognized) {
        if (b.refundTotal().isZero()) {
            return null;
        }
        return Journal.of(
                "ADJUSTMENT",
                e.bizNo(),
                e.eventId(),
                e.occurredAt(),
                List.of(
                        Posting.debit(recognized ? SELF_REVENUE : DEFERRED_REVENUE, b.revenue()),
                        Posting.debit(SALES_TAX_PAYABLE, b.tax()),
                        Posting.credit(REFUND_SUSPENSE, b.refundTotal())));
    }

    /**
     * 面单邮费（资金与结算 §5“面单邮费”）：PURCHASE / ADJUSTMENT 借 SELF_LOGISTICS_COST（自营）或 LOGISTICS_RECEIVABLE:{seller}（平台商家，二期）
     * 贷 LOGISTICS_PAYABLE；VOID_REFUND 反向。补收为负数时 Posting 自动反向。金额为 0 返回 null。凭证 bizType = LOGISTICS，bizNo = 包裹号。
     */
    public static Journal forShippingLabel(ShippingLabelCharged e) {
        if (e.amount() == null || e.amount().isZero()) {
            return null;
        }
        String cost = e.sellerId() == SELF_SELLER_ID ? SELF_LOGISTICS_COST : LOGISTICS_RECEIVABLE + ":" + e.sellerId();
        Money a = "VOID_REFUND".equals(e.chargeType()) ? e.amount().negate() : e.amount();
        return Journal.of(
                "LOGISTICS",
                e.packageNo(),
                e.eventId(),
                e.occurredAt(),
                List.of(Posting.debit(cost, a), Posting.credit(LOGISTICS_PAYABLE, a)));
    }

    /**
     * 赔付（资金与结算 §5 赔付行）：平台承担或自营商家承担 → 借 COMPENSATION_EXPENSE；平台商家承担（二期）→ 借 COMPENSATION_ADVANCE。
     * 赔付券贷 COMPENSATION_COUPON_LIABILITY，人工打款贷 PLATFORM_BANK。凭证 bizType = COMPENSATION，bizNo = 赔付单号。
     */
    public static Journal forCompensation(CompensationPaid e) {
        if (e.amount() == null || e.amount().isZero()) {
            return null;
        }
        boolean expense = "PLATFORM".equals(e.bearer()) || e.sellerId() == SELF_SELLER_ID;
        boolean coupon = e.couponId() != null || "COUPON".equals(e.payoutMethod()) || "COUPON".equals(e.type());
        return Journal.of(
                "COMPENSATION",
                e.compensationNo(),
                e.eventId(),
                e.occurredAt(),
                List.of(
                        Posting.debit(expense ? COMPENSATION_EXPENSE : COMPENSATION_ADVANCE, e.amount()),
                        Posting.credit(coupon ? COMPENSATION_COUPON_LIABILITY : PLATFORM_BANK, e.amount())));
    }

    /**
     * 自营 COGS（资金与结算 §5 SELF_COGS / INVENTORY_ASSET；检查表 D3，变更 iteration-4 #400）：包裹出库（PackageShipped）按各行库存出库流水的
     * 移动加权成本借 SELF_COGS、贷 INVENTORY_ASSET。只记自营（sellerId = 1）；无成本的行不计入（合计为 0 返回 null，不出凭证）。
     * 凭证 bizType = COGS，bizNo = 包裹号。
     */
    public static Journal forShipmentCost(PackageShipped e) {
        if (e.sellerId() != SELF_SELLER_ID || e.lines() == null) {
            return null;
        }
        Money total = null;
        for (PackageLineBrief l : e.lines()) {
            if (l.cost() != null) {
                total = total == null ? l.cost() : total.plus(l.cost());
            }
        }
        if (total == null || !total.isPositive()) {
            return null;
        }
        return Journal.of(
                COGS,
                e.packageNo(),
                e.eventId(),
                e.occurredAt(),
                List.of(Posting.debit(SELF_COGS, total), Posting.credit(INVENTORY_ASSET, total)));
    }

    /**
     * 退货入仓冲回 COGS（资金与结算 §5“退货验收为可售时反向冲回”）：ReturnRestocked 且 resellable 时按原出库成本借 INVENTORY_ASSET、贷 SELF_COGS；
     * 残次退货不冲回（成本留在 COGS 作为损失），无成本或非自营返回 null。凭证 bizType = COGS，bizNo = 售后单号。
     */
    public static Journal forReturnRestocked(ReturnRestocked e) {
        return forReturnRestocked(e, SELF_COGS);
    }

    /**
     * 直发退货（成本来源为供应商采购单，平台 SPI S11，platform-spi #926）：该行的直发成本已出过凭证时冲 DROPSHIP_COGS；还没有出过（开关
     * settlement.dropship-cost 关闭、待补记，或开关启用前的旧单）时没有可冲的成本，贷 INVENTORY_GAIN_LOSS——库存已按该成本计价，存货科目必须同步。
     */
    public static Journal forDropshipReturnRestocked(ReturnRestocked e, boolean cogsBooked) {
        return forReturnRestocked(e, cogsBooked ? DROPSHIP_COGS : INVENTORY_GAIN_LOSS);
    }

    private static Journal forReturnRestocked(ReturnRestocked e, String contra) {
        if (e.sellerId() != SELF_SELLER_ID
                || !e.resellable()
                || e.cost() == null
                || !e.cost().isPositive()) {
            return null;
        }
        return Journal.of(
                COGS,
                e.aftersaleNo(),
                e.eventId(),
                e.occurredAt(),
                List.of(Posting.debit(INVENTORY_ASSET, e.cost()), Posting.credit(contra, e.cost())));
    }

    /**
     * 库存价值变动（永续盘存，切片 D2，变更 iteration-4 #403–#406）：StockValueChanged 各行带符号的金额（正 = 库存增加）借 / 贷 INVENTORY_ASSET，
     * 对方科目按行的 reason：PURCHASE → PURCHASE_PAYABLE；OPENING → OPENING_BALANCE_EQUITY；COUNT、DAMAGE → INVENTORY_GAIN_LOSS；
     * COST_ADOPTION → 期初录入（source = OPENING）时 OPENING_BALANCE_EQUITY，其他 INVENTORY_GAIN_LOSS。同一对方科目的增加与减少分别汇总。
     * 只记自营；合计全为 0 返回 null。凭证 bizType = INVENTORY，bizNo = 调整单号或售后单号。
     */
    public static Journal forStockValue(StockValueChanged e) {
        if (e.sellerId() != SELF_SELLER_ID || e.lines() == null || e.lines().isEmpty()) {
            return null;
        }
        java.util.Map<String, Money> increases = new java.util.LinkedHashMap<>();
        java.util.Map<String, Money> decreases = new java.util.LinkedHashMap<>();
        for (StockValueChanged.Line l : e.lines()) {
            if (l.amount() == null || l.amount().isZero()) {
                continue;
            }
            String contra = inventoryContra(e.source(), l.reason());
            (l.amount().isPositive() ? increases : decreases).merge(contra, l.amount(), Money::plus);
        }
        java.util.List<Posting> ps = new java.util.ArrayList<>();
        increases.forEach((contra, m) -> {
            ps.add(Posting.debit(INVENTORY_ASSET, m));
            ps.add(Posting.credit(contra, m));
        });
        decreases.forEach((contra, m) -> {
            ps.add(Posting.debit(contra, m.negate()));
            ps.add(Posting.credit(INVENTORY_ASSET, m.negate()));
        });
        if (ps.isEmpty()) {
            return null;
        }
        return Journal.of(INVENTORY, e.bizNo(), e.eventId(), e.occurredAt(), ps);
    }

    /** 期初库存估值补记的凭证业务号与固定来源键（uk_source_event 保证全库只记一次，变更 iteration-5 #726）。 */
    public static final String OPENING_VALUATION_BIZ_NO = "OPENING-VALUATION";

    public static final String OPENING_VALUATION_SOURCE = "settlement:opening-inventory-valuation:v1";

    /**
     * 期初库存估值补记（UAT E20，变更 iteration-5 #726）：切片 D2 上线前的库存变动没有凭证，INVENTORY_ASSET 余额少了上线时点的在库价值。
     * 金额由报表按数据算出（正 = 库存账面需增加）：正数借 INVENTORY_ASSET、贷 OPENING_BALANCE_EQUITY，负数反向；0 或空不出凭证。
     * 凭证 INVENTORY / OPENING-VALUATION，来源键固定，凭证日期为记账当时（不倒签，已出过的日报与余额快照不变）。
     */
    public static Journal forOpeningValuation(Money amount, Instant at) {
        if (amount == null || amount.isZero()) {
            return null;
        }
        List<Posting> ps = amount.isPositive()
                ? List.of(Posting.debit(INVENTORY_ASSET, amount), Posting.credit(OPENING_BALANCE_EQUITY, amount))
                : List.of(
                        Posting.debit(OPENING_BALANCE_EQUITY, amount.negate()),
                        Posting.credit(INVENTORY_ASSET, amount.negate()));
        return Journal.of(INVENTORY, OPENING_VALUATION_BIZ_NO, OPENING_VALUATION_SOURCE, at, ps);
    }

    static String inventoryContra(String source, String reason) {
        if (reason == null) {
            return INVENTORY_GAIN_LOSS;
        }
        return switch (reason) {
            case StockValueChanged.PURCHASE -> PURCHASE_PAYABLE;
            case StockValueChanged.OPENING -> OPENING_BALANCE_EQUITY;
            case StockValueChanged.COST_ADOPTION ->
                StockValueChanged.OPENING.equals(source) ? OPENING_BALANCE_EQUITY : INVENTORY_GAIN_LOSS;
            default -> INVENTORY_GAIN_LOSS;
        };
    }

    private static Money nz(Money m, Money zero) {
        return m == null ? zero : m;
    }

    // ---------------------------------------------------------------- 直发成本（S7）

    /** 直发包裹确认成本的凭证来源键（实时与补记共用，uk_source_event 保证每个包裹只记一次）。 */
    public static String dropshipCostSource(String packageNo) {
        return "settlement:dropship-cogs:" + packageNo;
    }

    /** 索赔冲减凭证的来源键（每张索赔只记一次）。 */
    public static String supplierClaimSource(String claimNo) {
        return "settlement:supplier-claim:" + claimNo;
    }

    /** 直发成本的贷方科目：预充值冲减 SUPPLIER_PREPAID，其余（按单付款、账期、线下、旧事件为空）记 PURCHASE_PAYABLE，付款分录随财务登记。 */
    public static String dropshipCostContra(String paymentMode) {
        return PREPAID_WALLET.equals(paymentMode) ? SUPPLIER_PREPAID : PURCHASE_PAYABLE;
    }

    /**
     * 直发采购单实付（暂存）。{@code lines} 为订单行、平台件数与平台每件成本（两位四舍五入，Σ unitCost × quantity 可能与实付差几分，以实付为准，
     * platform-spi #328）。
     */
    public record DropshipCost(String poNo, String paymentMode, Money actualTotal, List<DropshipCostLine> lines) {}

    public record DropshipCostLine(long itemId, int quantity, Money unitCost) {}

    /** 直发包裹出库（暂存）：订单行 → 平台件数。 */
    public record DropshipPackage(String packageNo, Instant shippedAt, java.util.Map<Long, BigDecimal> quantities) {}

    /**
     * 各行应确认的总成本：unitCost × quantity，尾差（实付 − Σ）记在最后一行，合计恰好等于采购单实付。
     */
    public static java.util.Map<Long, Money> dropshipLineTotals(DropshipCost cost) {
        java.util.Map<Long, Money> out = new java.util.LinkedHashMap<>();
        Money sum = Money.zero(cost.actualTotal().currency());
        Long last = null;
        for (DropshipCostLine l : cost.lines()) {
            Money t = l.unitCost().times(l.quantity());
            out.merge(l.itemId(), t, Money::plus);
            sum = sum.plus(t);
            last = l.itemId();
        }
        if (last != null) {
            out.put(last, out.get(last).plus(cost.actualTotal().minus(sum)));
        }
        return out;
    }

    /**
     * 一个包裹应确认的直发成本：按行累计已发件数分摊，cum 件累计应记 = 行总成本 × min(cum, 行件数) ÷ 行件数（两位四舍五入），本包裹记
     * 「发后累计应记 − 发前累计应记」。所以不论拆成几个包裹、谁先到，补齐全部件数时该行累计恰好等于行总成本（最后一个包裹吃尾差），
     * 全部发完时各包裹合计等于采购单实付。不在采购单里的行、件数为 0 的行不计。
     *
     * @param shippedBefore 同一发货单此前已确认成本的包裹各行累计件数
     */
    public static Money dropshipPackageAmount(
            DropshipCost cost, java.util.Map<Long, BigDecimal> shippedBefore, DropshipPackage pkg) {
        java.util.Map<Long, Money> totals = dropshipLineTotals(cost);
        java.util.Map<Long, BigDecimal> ordered = new java.util.HashMap<>();
        for (DropshipCostLine l : cost.lines()) {
            ordered.merge(l.itemId(), BigDecimal.valueOf(l.quantity()), BigDecimal::add);
        }
        Money amount = Money.zero(cost.actualTotal().currency());
        for (java.util.Map.Entry<Long, BigDecimal> e : pkg.quantities().entrySet()) {
            Money total = totals.get(e.getKey());
            BigDecimal q = ordered.get(e.getKey());
            if (total == null || q == null || q.signum() <= 0 || e.getValue() == null) {
                continue;
            }
            BigDecimal before = shippedBefore.getOrDefault(e.getKey(), BigDecimal.ZERO);
            amount = amount.plus(booked(total, q, before.add(e.getValue()))).minus(booked(total, q, before));
        }
        return amount;
    }

    private static Money booked(Money lineTotal, BigDecimal ordered, BigDecimal cumulative) {
        if (cumulative.signum() <= 0) {
            return Money.zero(lineTotal.currency());
        }
        if (cumulative.compareTo(ordered) >= 0) {
            return lineTotal;
        }
        return Money.of(
                lineTotal.amount().multiply(cumulative).divide(ordered, 2, RoundingMode.HALF_UP), lineTotal.currency());
    }

    /**
     * 直发包裹确认成本（评审页 B6；用户 2026-11-21：按采购单实际成本个别计价、发货时确认，platform-spi #897、#898）：借 DROPSHIP_COGS，
     * 贷 {@link #dropshipCostContra}。金额见 {@link #dropshipPackageAmount}；为 0 返回 null。凭证 COGS / 包裹号（与自营 COGS 同一 bizType，
     * 按包裹号读成本的报表口径不变），来源键 {@link #dropshipCostSource}。
     */
    public static Journal forDropshipShipment(
            DropshipCost cost, java.util.Map<Long, BigDecimal> shippedBefore, DropshipPackage pkg) {
        Money amount = dropshipPackageAmount(cost, shippedBefore, pkg);
        if (amount.isZero()) {
            return null;
        }
        return Journal.of(
                COGS,
                pkg.packageNo(),
                dropshipCostSource(pkg.packageNo()),
                pkg.shippedAt(),
                List.of(
                        Posting.debit(DROPSHIP_COGS, amount),
                        Posting.credit(dropshipCostContra(cost.paymentMode()), amount)));
    }

    /**
     * 供应商索赔结果冲减直发成本（platform-spi #899）：REFUND_TO_BALANCE 借 SUPPLIER_PREPAID，RECEIVABLE 借 SUPPLIER_CLAIM_RECEIVABLE，
     * 贷 DROPSHIP_COGS；补发（RESHIP）、驳回（REJECTED）、未知类型或金额 ≤ 0 返回 null。凭证 SUPPLIER_CLAIM / 索赔单号，来源键
     * {@link #supplierClaimSource}。
     */
    public static Journal forSupplierClaimSettled(String claimNo, String settlementType, Money amount, Instant at) {
        if (amount == null || !amount.isPositive() || settlementType == null) {
            return null;
        }
        String debit = switch (settlementType) {
            case SupplierClaimSettled.REFUND_TO_BALANCE -> SUPPLIER_PREPAID;
            case SupplierClaimSettled.RECEIVABLE -> SUPPLIER_CLAIM_RECEIVABLE;
            default -> null;
        };
        if (debit == null) {
            return null;
        }
        return Journal.of(
                SUPPLIER_CLAIM,
                claimNo,
                supplierClaimSource(claimNo),
                at,
                List.of(Posting.debit(debit, amount), Posting.credit(DROPSHIP_COGS, amount)));
    }

    /** 供应商预充值凭证的 bizType（bizNo = 连接:流水号）。 */
    public static final String SUPPLIER_TOPUP = "SUPPLIER_TOPUP";

    /** 预充值凭证来源键（每条供应商流水只记一次）。 */
    public static String supplierTopUpSource(String bizNo) {
        return "settlement:supplier-topup:" + bizNo;
    }

    /**
     * 供应商预充值到账（用户 2026-11-21 决定 S9-2：按预付账款，platform-spi #909）：借 SUPPLIER_PREPAID、贷 PLATFORM_BANK（财务从平台银行账户向 CJ
     * 钱包充值）。金额 ≤ 0 返回 null。凭证 SUPPLIER_TOPUP / 连接:流水号。
     */
    public static Journal forSupplierTopUp(String bizNo, Money amount, Instant at) {
        if (amount == null || !amount.isPositive()) {
            return null;
        }
        return Journal.of(
                SUPPLIER_TOPUP,
                bizNo,
                supplierTopUpSource(bizNo),
                at,
                List.of(Posting.debit(SUPPLIER_PREPAID, amount), Posting.credit(PLATFORM_BANK, amount)));
    }
}
