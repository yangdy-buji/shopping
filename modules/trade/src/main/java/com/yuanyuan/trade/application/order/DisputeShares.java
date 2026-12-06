package com.yuanyuan.trade.application.order;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.pricing.core.AmountComponent;
import com.yuanyuan.pricing.core.ComponentBalance;
import com.yuanyuan.pricing.core.DisputeSplit;
import com.yuanyuan.trade.api.TradeInternalApi;
import com.yuanyuan.trade.api.TradeInternalApi.LineBalance;
import com.yuanyuan.trade.api.TradeInternalApi.RefundableView;
import com.yuanyuan.trade.domain.DisputeTaxLines;
import com.yuanyuan.trade.infrastructure.OrderDisputeMapper;
import com.yuanyuan.trade.infrastructure.OrderDisputeMapper.OrderDisputeRow;
import com.yuanyuan.trade.infrastructure.TradeOrderRow;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Currency;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 拒付败诉按子单剩余额拆分（变更 iteration-4 #47 修订）：子单的份额是“实付 − 已退”，税侧是“TAX + REGULATORY_FEE − 已退的这两类组件”，
 * 冲回行按各行、各组件的余额（原值 − 已退）分摊。已部分退款的子单，退款时已冲回的税不会再冲一次（否则冲回额超过税务交易剩余额，Stripe 拒绝）。
 *
 * <p>交易关闭拒付台账时算好写在 trade_order_dispute；税务冲回、败诉取消与结算经 {@link #parts} 取，台账已结案时读台账。
 */
@Component
class DisputeShares {

    private static final Logger log = LoggerFactory.getLogger(DisputeShares.class);

    private final TradeInternalApi internal;
    private final OrderDisputeMapper disputes;

    DisputeShares(TradeInternalApi internal, OrderDisputeMapper disputes) {
        this.internal = internal;
        this.disputes = disputes;
    }

    /**
     * 拒付在各子单上的拆分：交易结案监听已写好台账（全部已付子单的行都已结案）时读台账；否则按当前剩余额现算（同一函数、同一输入）。
     * 税务冲回、败诉取消与结算都经这里取，台账写好后一律以台账为准（之后发生的退款不改变已定的拆分）。
     */
    Map<String, DisputeSplit.Part> parts(String disputeNo, Money amount, List<TradeOrderRow> subs) {
        Map<String, OrderDisputeRow> rows = new HashMap<>();
        for (OrderDisputeRow r : disputes.byDispute(disputeNo)) {
            rows.put(r.orderNo, r);
        }
        boolean closed = !subs.isEmpty()
                && subs.stream()
                        .allMatch(o -> rows.containsKey(o.orderNo) && !"OPEN".equals(rows.get(o.orderNo).status));
        if (!closed) {
            return split(disputeNo, amount, subs);
        }
        Map<String, DisputeSplit.Part> out = new HashMap<>();
        for (TradeOrderRow o : subs) {
            OrderDisputeRow r = rows.get(o.orderNo);
            if (r.amount == null) {
                continue; // 胜诉结案或该子单未分到
            }
            Currency c = Currency.getInstance(r.currency == null ? SiteContext.currencyCode() : r.currency);
            out.put(
                    o.orderNo,
                    new DisputeSplit.Part(
                            o.orderNo,
                            Money.of(r.amount, c),
                            Money.of(r.taxAmount == null ? BigDecimal.ZERO : r.taxAmount, c)));
        }
        return out;
    }

    Map<String, DisputeSplit.Part> split(String disputeNo, Money amount, List<TradeOrderRow> subs) {
        List<DisputeSplit.Share> shares = new ArrayList<>();
        for (TradeOrderRow o : subs) {
            shares.add(share(internal.getRefundable(o.orderNo)));
        }
        return splitShares(disputeNo, amount, shares);
    }

    static Map<String, DisputeSplit.Part> splitShares(String disputeNo, Money amount, List<DisputeSplit.Share> shares) {
        if (shares.isEmpty() || shares.stream().allMatch(s -> s.paid().isZero())) {
            if (!shares.isEmpty() && !amount.isZero()) {
                log.error("dispute loss on fully refunded orders, manual review required: dispute={}", disputeNo);
            }
            return Map.of();
        }
        Money remaining = shares.stream()
                .map(DisputeSplit.Share::paid)
                .reduce(Money::plus)
                .orElseThrow();
        if (amount.compareTo(remaining) > 0) {
            // 部分退款后仍按原额拒付：钱按拒付额照记损失，税只冲回剩余部分（DisputeSplit 以剩余税为上限）
            log.error(
                    "dispute amount exceeds remaining paid, refund and chargeback overlap, manual review required:"
                            + " dispute={} amount={} remaining={}",
                    disputeNo,
                    amount.toPlainString(),
                    remaining.toPlainString());
        }
        return DisputeSplit.split(amount, shares).stream()
                .collect(Collectors.toMap(DisputeSplit.Part::key, Function.identity()));
    }

    /** 子单剩余份额：实付 − 已退；税侧 = TAX + REGULATORY_FEE 余额，限制在 [0, 剩余实付]（舍入可能让已退税略超）。 */
    static DisputeSplit.Share share(RefundableView v) {
        Money zero = Money.zero(v.orderPay().currency());
        Money paid = max(v.orderPay().minus(v.orderRefunded()), zero);
        Money tax = zero;
        for (ComponentBalance c : allComponents(v)) {
            if (c.component() == AmountComponent.TAX || c.component() == AmountComponent.REGULATORY_FEE) {
                tax = tax.plus(c.balance());
            }
        }
        tax = max(tax, zero);
        if (tax.compareTo(paid) > 0) {
            tax = paid;
        }
        return new DisputeSplit.Share(v.orderNo(), paid, tax);
    }

    /** 冲回行的输入：各行、各组件的余额（子单级组件 itemId 为空）。 */
    static List<DisputeTaxLines.Detail> netDetails(RefundableView v) {
        List<DisputeTaxLines.Detail> out = new ArrayList<>();
        for (LineBalance l : v.lines()) {
            for (ComponentBalance c : l.components()) {
                out.add(new DisputeTaxLines.Detail(l.itemId(), c.component().name(), c.balance()));
            }
        }
        for (ComponentBalance c : v.freight().components()) {
            out.add(new DisputeTaxLines.Detail(null, c.component().name(), c.balance()));
        }
        return out;
    }

    RefundableView refundable(String orderNo) {
        return internal.getRefundable(orderNo);
    }

    private static List<ComponentBalance> allComponents(RefundableView v) {
        List<ComponentBalance> all = new ArrayList<>(v.freight().components());
        for (LineBalance l : v.lines()) {
            all.addAll(l.components());
        }
        return all;
    }

    private static Money max(Money a, Money b) {
        return a.compareTo(b) >= 0 ? a : b;
    }
}
