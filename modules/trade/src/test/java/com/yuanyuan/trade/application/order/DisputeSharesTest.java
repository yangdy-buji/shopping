package com.yuanyuan.trade.application.order;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.pricing.core.AmountComponent;
import com.yuanyuan.pricing.core.ComponentBalance;
import com.yuanyuan.pricing.core.DisputeSplit;
import com.yuanyuan.pricing.core.ItemType;
import com.yuanyuan.trade.api.TradeInternalApi;
import com.yuanyuan.trade.api.TradeInternalApi.FreightBalance;
import com.yuanyuan.trade.api.TradeInternalApi.LineBalance;
import com.yuanyuan.trade.api.TradeInternalApi.RefundableView;
import com.yuanyuan.trade.domain.DisputeTaxLines;
import com.yuanyuan.trade.infrastructure.OrderDisputeMapper;
import com.yuanyuan.trade.infrastructure.OrderDisputeMapper.OrderDisputeRow;
import com.yuanyuan.trade.infrastructure.TradeOrderRow;
import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * 部分退款后拒付（变更 iteration-4 #47 修订，基线 F07 发现）：按剩余额拆分，冲回行不超过各行剩余额。
 *
 * <p>子单 S1 实付 160.45：行 1 商品 100.00 + 税 8.25，行 2 商品 40.00 + 税 3.30，运费 7.95（税 0），州规定费用 0.95。
 * 行 1 已退 24.00 + 税 1.98（25.98）；买家对剩余 134.47 拒付并败诉。
 */
class DisputeSharesTest {

    static Money usd(String v) {
        return Money.usd(v);
    }

    static ComponentBalance c(AmountComponent comp, String original, String refunded) {
        return new ComponentBalance(comp, "", null, usd(original), usd(refunded));
    }

    static LineBalance line(long itemId, String pay, String refunded, List<ComponentBalance> comps) {
        return new LineBalance(
                itemId,
                ItemType.GOODS,
                null,
                new Quantity(BigDecimal.ONE),
                new Quantity(BigDecimal.ZERO),
                usd(pay),
                usd(refunded),
                comps);
    }

    static RefundableView view() {
        return new RefundableView(
                "S1",
                "P1",
                "PAY1",
                usd("160.45"),
                usd("25.98"),
                new FreightBalance(
                        usd("8.90"),
                        usd("0.00"),
                        List.of(
                                c(AmountComponent.FREIGHT, "7.95", "0.00"),
                                c(AmountComponent.TAX, "0.00", "0.00"),
                                c(AmountComponent.REGULATORY_FEE, "0.95", "0.00"))),
                List.of(
                        line(
                                11L,
                                "108.25",
                                "25.98",
                                List.of(
                                        c(AmountComponent.ITEM_PRICE, "100.00", "24.00"),
                                        c(AmountComponent.TAX, "8.25", "1.98"))),
                        line(
                                12L,
                                "43.30",
                                "0.00",
                                List.of(
                                        c(AmountComponent.ITEM_PRICE, "40.00", "0.00"),
                                        c(AmountComponent.TAX, "3.30", "0.00")))));
    }

    static final Map<Long, String> KEYS = new HashMap<>(Map.of(11L, "L1", 12L, "L2"));

    @Test
    void shareIsRemainingPaidAndRemainingTax() {
        DisputeSplit.Share s = DisputeShares.share(view());
        assertThat(s.paid()).isEqualTo(usd("134.47"));
        // 税侧 = 8.25 − 1.98 + 3.30 + 0（运费税）+ 0.95（州规定费用）
        assertThat(s.taxSide()).isEqualTo(usd("10.52"));
    }

    @Test
    void reversalLinesStayWithinRemainingAmounts() {
        DisputeSplit.Part p = DisputeShares.splitShares("DP1", usd("134.47"), List.of(DisputeShares.share(view())))
                .get("S1");
        assertThat(p.amount()).isEqualTo(usd("134.47"));
        assertThat(p.tax()).isEqualTo(usd("10.52"));

        List<DisputeTaxLines.Line> lines = DisputeTaxLines.lines("S1", KEYS, DisputeShares.netDetails(view()), p);
        Map<String, DisputeTaxLines.Line> byRef = new HashMap<>();
        lines.forEach(l -> byRef.put(l.lineRef(), l));
        // 行 1 只剩 76.00 / 6.27 可冲（退款时已冲回 24.00 / 1.98）；按原值拆会冲 6.91 税，超过 Stripe 交易行剩余额被拒
        assertThat(byRef.get("L1").taxable()).isEqualTo(usd("76.00"));
        assertThat(byRef.get("L1").tax()).isEqualTo(usd("6.27"));
        assertThat(byRef.get("L2").taxable()).isEqualTo(usd("40.00"));
        assertThat(byRef.get("L2").tax()).isEqualTo(usd("3.30"));
        assertThat(byRef.get("SHIPPING:S1").taxable()).isEqualTo(usd("7.95"));
        assertThat(byRef.get("SHIPPING:S1").tax()).isEqualTo(usd("0.00"));
        // 冲回给税务引擎的税 = 子单税额 − 州规定费用那一份（不提交税务引擎）
        Money taxSum = lines.stream()
                .map(DisputeTaxLines.Line::tax)
                .reduce(Money::plus)
                .orElseThrow();
        assertThat(taxSum).isEqualTo(usd("9.57"));
    }

    @Test
    void disputeAboveRemainingDoesNotOverReverse() {
        // 部分退款后买家仍按原额 160.45 拒付：损失按全额记，税与应税额只冲剩余
        DisputeSplit.Part p = DisputeShares.splitShares("DP1", usd("160.45"), List.of(DisputeShares.share(view())))
                .get("S1");
        assertThat(p.amount()).isEqualTo(usd("160.45"));
        assertThat(p.tax()).isEqualTo(usd("10.52"));
        List<DisputeTaxLines.Line> lines = DisputeTaxLines.lines("S1", KEYS, DisputeShares.netDetails(view()), p);
        Money taxable = lines.stream()
                .map(DisputeTaxLines.Line::taxable)
                .reduce(Money::plus)
                .orElseThrow();
        assertThat(taxable).isEqualTo(usd("123.95"));
        assertThat(lines.stream()
                        .filter(l -> l.lineRef().equals("L1"))
                        .findFirst()
                        .orElseThrow()
                        .tax())
                .isEqualTo(usd("6.27"));
    }

    @Test
    void ledgerWinsOnceClosedOtherwiseComputedFromRemaining() {
        TradeInternalApi internal = mock(TradeInternalApi.class);
        OrderDisputeMapper disputes = mock(OrderDisputeMapper.class);
        DisputeShares shares = new DisputeShares(internal, disputes);
        when(internal.getRefundable("S1")).thenReturn(view());
        TradeOrderRow o = new TradeOrderRow();
        o.orderNo = "S1";

        // 台账未结案：按剩余额现算
        when(disputes.byDispute("DP1")).thenReturn(List.of(row("OPEN", null, null)));
        assertThat(shares.parts("DP1", usd("134.47"), List.of(o)).get("S1").tax())
                .isEqualTo(usd("10.52"));

        // 台账已结案：读台账（之后的退款不改变已定的拆分）
        when(disputes.byDispute("DP1")).thenReturn(List.of(row("LOST", "134.47", "10.52")));
        when(internal.getRefundable("S1")).thenThrow(new AssertionError("must read the ledger"));
        DisputeSplit.Part p = shares.parts("DP1", usd("134.47"), List.of(o)).get("S1");
        assertThat(p.amount()).isEqualTo(usd("134.47"));
        assertThat(p.tax()).isEqualTo(usd("10.52"));
    }

    static OrderDisputeRow row(String status, String amount, String tax) {
        OrderDisputeRow r = new OrderDisputeRow();
        r.orderNo = "S1";
        r.disputeNo = "DP1";
        r.status = status;
        r.currency = "USD";
        r.amount = amount == null ? null : new BigDecimal(amount);
        r.taxAmount = tax == null ? null : new BigDecimal(tax);
        return r;
    }

    @Test
    void fullyRefundedOrderGetsNothing() {
        RefundableView v = view();
        RefundableView refunded = new RefundableView(
                v.orderNo(), v.parentOrderNo(), v.payNo(), v.orderPay(), v.orderPay(), v.freight(), v.lines());
        assertThat(DisputeShares.splitShares("DP1", usd("10.00"), List.of(DisputeShares.share(refunded))))
                .isEmpty();
    }
}
