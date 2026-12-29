package com.yuanyuan.settlement.domain;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.events.aftersale.AftersaleRefunded;
import com.yuanyuan.events.aftersale.RefundSplitBrief;
import com.yuanyuan.events.aftersale.RefundedItem;
import com.yuanyuan.events.cs.CompensationPaid;
import com.yuanyuan.events.fulfillment.ShippingLabelCharged;
import com.yuanyuan.events.payment.PayFlowRecorded;
import com.yuanyuan.events.trade.AdjustmentSplit;
import com.yuanyuan.events.trade.OrderAdjustmentRefunded;
import com.yuanyuan.events.trade.OrderPaid;
import com.yuanyuan.settlement.api.SettlementError;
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
 *
 * <p>本类管科目常量与收付、收入、退款、拒付、面单、赔付规则；成本与库存在 {@link InventoryPostingRules}，直发成本、索赔与预充值在
 * {@link DropshipPostingRules}（iteration-5 #889）。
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

    public static final String COMPENSATION_EXPENSE = "COMPENSATION_EXPENSE";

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
            // SELLER_TRANSFER（转给商家与撤回）要先找到结算单所属商家，由 SellerPayoutListener 记账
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

    /** 付款明细按科目归集：税、商品与运费净额、赔付券（正数）。 */
    record OrderAmounts(Money pay, Money tax, Money net, Money compensation) {
        boolean allZero() {
            return pay.isZero() && tax.isZero() && net.isZero() && compensation.isZero();
        }
    }

    /** 归集付款明细并校验合计等于实付，不等抛 SETTLE_EVENT_AMOUNT_MISMATCH。 */
    static OrderAmounts orderAmounts(OrderPaid e) {
        Money pay = e.payAmount();
        Money zero = Money.zero(pay.currency());
        Money tax = zero;
        Money net = zero;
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
                net = net.plus(m);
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
        return new OrderAmounts(pay, tax, net, compensation);
    }

    /** 自营与联营的付款凭证（PAY / 子单号）；全零子单返回 null（不出凭证，收入确认台账照常建行）。平台入驻见 {@link SellerPostingRules}。 */
    public static Journal forOrderPaid(OrderPaid e) {
        OrderAmounts a = orderAmounts(e);
        if (a.allZero()) {
            // 全零子单（如赠品与主商品不同仓时单独成组的赠品子单：原价与等额 GIFT_PROMO 相抵）：不出凭证，
            // 与 forRecognition / forAftersaleRefunded 的“0 不出凭证”一致（交易缺陷修复 iteration-4 #287）
            return null;
        }
        List<Posting> ps = new ArrayList<>();
        ps.add(Posting.debit(BUYER_RECEIPT_SUSPENSE, a.pay()));
        ps.add(Posting.debit(COMPENSATION_COUPON_LIABILITY, a.compensation()));
        ps.add(Posting.credit(SALES_TAX_PAYABLE, a.tax()));
        ps.add(Posting.credit(DEFERRED_REVENUE, a.net()));
        return Journal.of("PAY", e.bizNo(), e.eventId(), e.occurredAt(), ps);
    }

    /** OrderPaid 凭证中贷记合同负债的净额（收入确认台账的 deferred_booked）；平台入驻的货款是代收，恒为 0。 */
    public static Money deferredOf(OrderPaid e) {
        Money deferred = Money.zero(e.payAmount().currency());
        if (!e.cooperationMode().platformIsSeller()) {
            return deferred;
        }
        for (OrderPaid.AmountDetailBrief d : details(e)) {
            if (!isTax(d.component()) && !isCompensationCoupon(d.component(), d.purpose())) {
                deferred = deferred.plus(d.amount());
            }
        }
        return deferred;
    }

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
     * 面单邮费（资金与结算 §5“面单邮费”）：PURCHASE / ADJUSTMENT 借 SELF_LOGISTICS_COST（自营）或 SELLER_PENDING:{seller}（第三方商家，直接从待结算扣，iteration-5 #1063）
     * 贷 LOGISTICS_PAYABLE；VOID_REFUND 反向。补收为负数时 Posting 自动反向。金额为 0 返回 null。凭证 bizType = LOGISTICS，bizNo = 包裹号。
     */
    public static Journal forShippingLabel(ShippingLabelCharged e) {
        if (e.amount() == null || e.amount().isZero()) {
            return null;
        }
        String cost = e.sellerId() == SELF_SELLER_ID ? SELF_LOGISTICS_COST : SellerPostingRules.pending(e.sellerId());
        Money a = "VOID_REFUND".equals(e.chargeType()) ? e.amount().negate() : e.amount();
        return Journal.of(
                "LOGISTICS",
                e.packageNo(),
                e.eventId(),
                e.occurredAt(),
                List.of(Posting.debit(cost, a), Posting.credit(LOGISTICS_PAYABLE, a)));
    }

    /**
     * 赔付（资金与结算 §5 赔付行）：平台承担或自营商家承担 → 借 COMPENSATION_EXPENSE；第三方商家承担 → 借 SELLER_PENDING:{seller}。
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
                        Posting.debit(
                                expense ? COMPENSATION_EXPENSE : SellerPostingRules.pending(e.sellerId()), e.amount()),
                        Posting.credit(coupon ? COMPENSATION_COUPON_LIABILITY : PLATFORM_BANK, e.amount())));
    }

    private static Money nz(Money m, Money zero) {
        return m == null ? zero : m;
    }
}
