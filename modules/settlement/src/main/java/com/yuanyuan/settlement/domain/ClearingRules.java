package com.yuanyuan.settlement.domain;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.events.aftersale.AftersaleRefunded;
import com.yuanyuan.events.aftersale.RefundSplitBrief;
import com.yuanyuan.events.aftersale.RefundedItem;
import com.yuanyuan.events.trade.AdjustmentSplit;
import com.yuanyuan.events.trade.OrderAdjustmentRefunded;
import com.yuanyuan.events.trade.OrderLineBrief;
import com.yuanyuan.events.trade.OrderPaid;
import com.yuanyuan.settlement.api.SettlementError;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Currency;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * 清分规则（资金与结算 §3，多商家，变更 iteration-5 #1063）。纯函数，联营与平台入驻共用，自营订单不清分。
 *
 * <ul>
 *   <li>商家收入 = 商品金额或运费 + 商家出资的优惠；平台出资的优惠由平台补给商家，只计入 platformSubsidy；赔付券由赔付券负债承担，不减少商家收入
 *   <li>税与州规定费用由平台代收，不进商家收入
 *   <li>佣金 = 商家收入 × 费率，逐行四舍五入到分，不低于每件最低佣金，不超过商家收入
 *   <li>退款按拆分冲减，佣金按原费率退；一行退完时取剩余佣金，不留尾差
 * </ul>
 */
public final class ClearingRules {

    /** 运费与子单级清分的行号。 */
    public static final long ORDER_LEVEL = 0L;

    private static final String PLATFORM = "PLATFORM";

    private ClearingRules() {}

    public enum EntryType {
        SALE,
        REFUND,
        DEDUCTION,
        FEE,
        COMPENSATION,
        DISPUTE,
        /** 人工调账（#1064），金额记在商家收入，不关联订单。 */
        ADJUSTMENT
    }

    /** 支付时生效的扣点规则。 */
    public record Rule(long id, int version, BigDecimal rate, BigDecimal minFee, boolean includeFreight) {}

    /** @param otherFee 正数由商家承担，负数补给商家 */
    public record Entry(
            EntryType type,
            long itemId,
            Money sellerIncome,
            Money platformSubsidy,
            Money commission,
            Money otherFee,
            BigDecimal rate,
            Long ruleId,
            Integer ruleVersion) {

        public Money sellerAmount() {
            return sellerIncome.minus(commission).minus(otherFee);
        }

        boolean isZero() {
            return sellerIncome.isZero() && platformSubsidy.isZero() && commission.isZero() && otherFee.isZero();
        }
    }

    /** 一行的销售清分与冲减后的余额（退款、拒付冲回的依据）。 */
    public record Balance(
            long itemId,
            Money income,
            Money commission,
            Money incomeLeft,
            Money subsidyLeft,
            Money commissionLeft,
            BigDecimal rate,
            Long ruleId,
            Integer ruleVersion) {}

    /** 多条清分的合计。 */
    public record Totals(Money sellerIncome, Money platformSubsidy, Money commission, Money otherFee) {

        public static Totals of(List<Entry> entries, Currency currency) {
            Money zero = Money.zero(currency);
            Money income = zero;
            Money subsidy = zero;
            Money commission = zero;
            Money fee = zero;
            for (Entry e : entries) {
                income = income.plus(e.sellerIncome());
                subsidy = subsidy.plus(e.platformSubsidy());
                commission = commission.plus(e.commission());
                fee = fee.plus(e.otherFee());
            }
            return new Totals(income, subsidy, commission, fee);
        }

        public Money sellerAmount() {
            return sellerIncome.minus(commission).minus(otherFee);
        }
    }

    private record Part(long itemId, String component, String bearer, String purpose, Money amount) {}

    private static final class Sum {
        Money income;
        Money subsidy;

        Sum(Money zero) {
            income = zero;
            subsidy = zero;
        }
    }

    /**
     * 付款时的销售清分：每个订单行一条，运费一条（itemId = 0）。金额全为 0 的行（如商家出资的赠品）不生成。
     *
     * @param ruleOf 按订单行取规则；运费与找不到行摘要的明细传 null（只看商家级与平台默认）
     */
    public static List<Entry> sale(OrderPaid e, Function<OrderLineBrief, Rule> ruleOf) {
        Money zero = Money.zero(e.payAmount().currency());
        List<Part> parts = new ArrayList<>();
        for (OrderPaid.AmountDetailBrief d :
                e.details() == null ? List.<OrderPaid.AmountDetailBrief>of() : e.details()) {
            parts.add(new Part(
                    d.itemId() == null ? ORDER_LEVEL : d.itemId(), d.component(), d.bearer(), d.purpose(), d.amount()));
        }
        Map<Long, OrderLineBrief> lines = new LinkedHashMap<>();
        for (OrderLineBrief l : e.lines() == null ? List.<OrderLineBrief>of() : e.lines()) {
            lines.put(l.itemId(), l);
        }
        List<Entry> out = new ArrayList<>();
        sum(parts, zero).forEach((itemId, s) -> {
            if (s.income.isZero() && s.subsidy.isZero()) {
                return;
            }
            OrderLineBrief line = lines.get(itemId);
            Rule rule = ruleOf.apply(line);
            boolean freight = itemId == ORDER_LEVEL;
            BigDecimal rate = freight && !rule.includeFreight() ? BigDecimal.ZERO : rule.rate();
            Money minFee = freight || line == null
                    ? zero
                    : Money.of(rule.minFee().multiply(line.quantity().value()), zero.currency());
            Money commission =
                    s.income.isPositive() ? s.income.times(rate).max(minFee).min(s.income) : zero;
            out.add(new Entry(
                    EntryType.SALE, itemId, s.income, s.subsidy, commission, zero, rate, rule.id(), rule.version()));
        });
        return out;
    }

    /** 售后退款的负向清分（行与运费拆分）。 */
    public static List<Entry> refund(AftersaleRefunded e, Map<Long, Balance> balances) {
        List<RefundSplitBrief> splits = new ArrayList<>();
        for (RefundedItem i : e.items() == null ? List.<RefundedItem>of() : e.items()) {
            if (i.splits() != null) {
                splits.addAll(i.splits());
            }
        }
        if (e.freightSplits() != null) {
            splits.addAll(e.freightSplits());
        }
        List<Part> parts = splits.stream()
                .map(s -> new Part(s.itemId(), s.component(), s.bearer(), s.purpose(), s.amount()))
                .toList();
        return reduce(e.orderNo(), parts, balances, Money.zero(e.refundTotal().currency()));
    }

    /** 改地址差额退款的负向清分（只有运费）。 */
    public static List<Entry> refund(OrderAdjustmentRefunded e, Map<Long, Balance> balances, Currency currency) {
        List<Part> parts = (e.splits() == null ? List.<AdjustmentSplit>of() : e.splits())
                .stream()
                        .map(s -> new Part(ORDER_LEVEL, s.component(), s.bearer(), null, s.amount()))
                        .toList();
        return reduce(e.bizNo(), parts, balances, Money.zero(currency));
    }

    private static List<Entry> reduce(String orderNo, List<Part> parts, Map<Long, Balance> balances, Money zero) {
        List<Entry> out = new ArrayList<>();
        sum(parts, zero).forEach((itemId, s) -> {
            if (s.income.isZero() && s.subsidy.isZero()) {
                return;
            }
            Balance b = balances.get(itemId);
            if (b == null || s.income.greaterThan(b.incomeLeft())) {
                throw new BizException(
                        SettlementError.SETTLE_REFUND_EXCEEDS_BOOKED,
                        MessageText.variant(SettlementError.SETTLE_REFUND_EXCEEDS_BOOKED, "order", orderNo));
            }
            out.add(new Entry(
                    EntryType.REFUND,
                    itemId,
                    s.income.negate(),
                    s.subsidy.negate(),
                    commissionBack(b, s.income).negate(),
                    zero,
                    b.rate(),
                    b.ruleId(),
                    b.ruleVersion()));
        });
        return out;
    }

    /** 退还的佣金：退完取余额；按费率收的按原费率退，按每件最低佣金收的按金额比例退。 */
    static Money commissionBack(Balance b, Money refunded) {
        if (refunded.compareTo(b.incomeLeft()) == 0) {
            return b.commissionLeft();
        }
        boolean byRate = b.commission().compareTo(b.income().times(b.rate())) == 0;
        Money back = byRate
                ? refunded.times(b.rate())
                : Money.of(
                        b.commission()
                                .amount()
                                .multiply(refunded.amount())
                                .divide(b.income().amount(), 10, java.math.RoundingMode.HALF_UP),
                        refunded.currency());
        return back.min(b.commissionLeft());
    }

    /**
     * 退款时从买家退款里扣下、归商家的钱：买家承担的退货面单费、重新上架费，以及商家出资的赠品未退回时的扣款。
     * 平台出资的赠品付款时已由平台付给商家，扣款归平台。
     *
     * @return 归商家的合计，记为负的 otherFee；为 0 返回 null
     */
    public static Entry deduction(AftersaleRefunded e, Money giftForPlatform) {
        Money zero = Money.zero(e.refundTotal().currency());
        Money toSeller =
                nz(e.returnLabelFee(), zero).plus(nz(e.restockingFee(), zero)).plus(nz(e.giftDeduction(), zero));
        toSeller = toSeller.minus(giftForPlatform);
        return toSeller.isZero() ? null : fee(EntryType.DEDUCTION, toSeller.negate());
    }

    /** 扣款里归平台的赠品款：该赠品有销售清分（平台已付款给商家）的部分。 */
    public static Money giftForPlatform(AftersaleRefunded e, Map<Long, Balance> balances) {
        Money total = Money.zero(e.refundTotal().currency());
        if (e.gifts() == null) {
            return total;
        }
        for (var g : e.gifts()) {
            if (g.deducted() != null && balances.containsKey(g.giftItemId())) {
                total = total.plus(g.deducted());
            }
        }
        return total.min(nz(e.giftDeduction(), Money.zero(total.currency())));
    }

    /** 只有费用的清分（面单、赔付、退款扣款）。 */
    public static Entry fee(EntryType type, Money otherFee) {
        Money zero = Money.zero(otherFee.currency());
        return new Entry(type, ORDER_LEVEL, zero, zero, zero, otherFee, BigDecimal.ZERO, null, null);
    }

    /** 拒付败诉且货未发出：把剩余的销售清分全部冲回，商家不再应得。 */
    public static List<Entry> disputeCancel(Map<Long, Balance> balances) {
        return balances.values().stream()
                .map(b -> new Entry(
                        EntryType.DISPUTE,
                        b.itemId(),
                        b.incomeLeft().negate(),
                        b.subsidyLeft().negate(),
                        b.commissionLeft().negate(),
                        Money.zero(b.income().currency()),
                        b.rate(),
                        b.ruleId(),
                        b.ruleVersion()))
                .filter(e -> !e.isZero())
                .toList();
    }

    /**
     * 拒付败诉由商家承担：按被扣回的货款占剩余货款的比例冲回销售清分，佣金同比例退（iteration-5 #1069）。
     *
     * @param lostGoods 该子单被扣回的金额，不含税与州规定费用
     */
    public static List<Entry> disputeCharge(Map<Long, Balance> balances, Money lostGoods) {
        Money zero = Money.zero(lostGoods.currency());
        Money left = balances.values().stream()
                .map(b -> b.incomeLeft().minus(b.subsidyLeft()))
                .reduce(zero, Money::plus);
        if (!left.isPositive() || !lostGoods.isPositive()) {
            return List.of();
        }
        if (lostGoods.compareTo(left) >= 0) {
            return disputeCancel(balances);
        }
        BigDecimal ratio = lostGoods.amount().divide(left.amount(), 10, java.math.RoundingMode.HALF_UP);
        return balances.values().stream()
                .filter(b -> b.incomeLeft().isPositive())
                .map(b -> {
                    Money income = b.incomeLeft().times(ratio);
                    return new Entry(
                            EntryType.DISPUTE,
                            b.itemId(),
                            income.negate(),
                            b.subsidyLeft().times(ratio).negate(),
                            commissionBack(b, income).negate(),
                            zero,
                            b.rate(),
                            b.ruleId(),
                            b.ruleVersion());
                })
                .filter(e -> !e.isZero())
                .toList();
    }

    private static Map<Long, Sum> sum(List<Part> parts, Money zero) {
        Map<Long, Sum> out = new LinkedHashMap<>();
        for (Part p : parts) {
            if (PostingRules.isTax(p.component()) || PostingRules.isCompensationCoupon(p.component(), p.purpose())) {
                continue;
            }
            Sum s = out.computeIfAbsent(p.itemId(), k -> new Sum(zero));
            boolean discount = !"ITEM_PRICE".equals(p.component()) && !"FREIGHT".equals(p.component());
            if (discount && PLATFORM.equals(p.bearer())) {
                s.subsidy = s.subsidy.minus(p.amount());
            } else {
                s.income = s.income.plus(p.amount());
            }
        }
        return out;
    }

    private static Money nz(Money m, Money zero) {
        return m == null ? zero : m;
    }
}
