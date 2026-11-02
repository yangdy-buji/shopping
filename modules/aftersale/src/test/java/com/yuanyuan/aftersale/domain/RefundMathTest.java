package com.yuanyuan.aftersale.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.aftersale.domain.RefundMath.LineFacts;
import com.yuanyuan.aftersale.domain.RefundMath.LineRequest;
import com.yuanyuan.aftersale.domain.RefundMath.OrderFacts;
import com.yuanyuan.aftersale.domain.RefundMath.Preview;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.pricing.core.AmountComponent;
import com.yuanyuan.pricing.core.ComponentAmount;
import com.yuanyuan.pricing.core.ComponentBalance;
import com.yuanyuan.pricing.core.ItemType;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * 退款四层上限用例库（按件上限、行可退余额、子单可退余额、支付单可退）与拆分（设计“退款金额计算”、专题 04 §5、§6）。
 * 行：3 件、实付 $90.00 = 原价 100.00 − 满减 10.00（ORDER_PROMO，平台出资）− 券 6.00（COUPON，卖家出资）+ 税 6.00。
 */
class RefundMathTest {

    static Money usd(String v) {
        return Money.usd(v);
    }

    static ComponentBalance c(AmountComponent comp, String src, String original, String refunded) {
        return new ComponentBalance(
                comp, src, comp == AmountComponent.COUPON ? "SELLER" : "PLATFORM", usd(original), usd(refunded));
    }

    static List<ComponentBalance> comps(String priceRef, String promoRef, String couponRef, String taxRef) {
        return List.of(
                c(AmountComponent.ITEM_PRICE, "", "100.00", priceRef),
                c(AmountComponent.ORDER_PROMO, "P1", "-10.00", promoRef),
                c(AmountComponent.COUPON, "C1", "-6.00", couponRef),
                c(AmountComponent.TAX, "", "6.00", taxRef));
    }

    static LineFacts line(String refundedQty, String refunded) {
        return new LineFacts(
                11L,
                ItemType.GOODS,
                null,
                Quantity.of(3),
                Quantity.of(refundedQty),
                usd("90.00"),
                usd(refunded),
                comps("0.00", "0.00", "0.00", "0.00"));
    }

    static OrderFacts order(String pay, String refunded, Money payment) {
        return new OrderFacts(
                usd(pay),
                usd(refunded),
                List.of(
                        c(AmountComponent.FREIGHT, "", "8.00", "0.00"),
                        c(AmountComponent.SHIPPING_PROMO, "S1", "-3.00", "0.00"),
                        c(AmountComponent.TAX, "", "0.50", "0.00")),
                payment);
    }

    // ---------------------------------------------------------------- 第 1 层：按件上限

    @ParameterizedTest(name = "已退 {0} 件 / {1}，申请 {2} 件 → 上限 {3}")
    @CsvSource({
        "0, 0.00, 1, 30.00", // 90 × 1 ÷ 3
        "0, 0.00, 2, 60.00",
        "0, 0.00, 3, 90.00", // 剩余全部：取行余额
        "1, 30.00, 2, 60.00", // 剩余全部：60.00
        "1, 30.00, 1, 30.00",
        "1, 35.00, 2, 55.00", // 剩余全部取余额 55（协商补偿 5 已占）
        "0, 85.00, 1, 5.00", // 被行余额兜住
        "0, 0.00, 0, 90.00", // 数量 0：非按件，取行余额
        "0, 0.00, 4, 0.00", // 超过剩余件数
        "3, 90.00, 1, 0.00"
    })
    void quantityCap(String refundedQty, String refunded, String apply, String cap) {
        assertThat(RefundMath.quantityCap(line(refundedQty, refunded), Quantity.of(apply)))
                .isEqualTo(usd(cap));
    }

    @Test
    void quantityCapRoundsDownAndLastUnitTakesTheRemainder() {
        LineFacts l = new LineFacts(
                12L, ItemType.GOODS, null, Quantity.of(3), Quantity.ZERO, usd("10.00"), usd("0.00"), List.of());
        Money one = RefundMath.quantityCap(l, Quantity.of(1));
        assertThat(one).isEqualTo(usd("3.33")); // 向下取整到分
        LineFacts after2 = new LineFacts(
                12L, ItemType.GOODS, null, Quantity.of(3), Quantity.of(2), usd("10.00"), usd("6.66"), List.of());
        assertThat(RefundMath.quantityCap(after2, Quantity.of(1))).isEqualTo(usd("3.34")); // 最后一件消除尾差
        assertThatThrownBy(() -> RefundMath.quantityCap(l, null)).isInstanceOf(NullPointerException.class);
    }

    // ---------------------------------------------------------------- 第 2 层：行可退余额

    @ParameterizedTest(name = "已退 {0}/{1}，申请 {2} 件 {3} → {4}")
    @CsvSource({
        "0, 0.00, 1, 30.00, ",
        "0, 0.00, 1, 30.01, EXCEEDS_QUANTITY_CAP",
        "0, 0.00, 3, 90.01, EXCEEDS_LINE_BALANCE",
        "0, 0.00, 0, 5.00, ",
        "0, 88.00, 0, 5.00, EXCEEDS_LINE_BALANCE",
        "0, 0.00, -1, 1.00, QUANTITY_EXCEEDED",
        "2, 60.00, 2, 30.00, QUANTITY_EXCEEDED",
        "0, 0.00, 1, -1.00, NEGATIVE_AMOUNT"
    })
    void lineViolation(String refundedQty, String refunded, String qty, String amount, String expected) {
        assertThat(RefundMath.lineViolation(line(refundedQty, refunded), Quantity.of(qty), usd(amount)))
                .isEqualTo(expected);
    }

    @Test
    void remainingAndBalanceNeverNegative() {
        LineFacts over = new LineFacts(
                1L, ItemType.GOODS, null, Quantity.of(1), Quantity.of(2), usd("5.00"), usd("6.00"), List.of());
        assertThat(over.remainingQty()).isEqualTo(Quantity.ZERO);
        assertThat(over.balance()).isEqualTo(usd("0.00"));
    }

    // ---------------------------------------------------------------- 拆分

    @Test
    void splitTakesRemainingBalancesWhenRefundingTheRestOfTheLine() {
        List<ComponentAmount> parts = RefundMath.splitLine(line("0", "0.00"), Quantity.of(3), usd("90.00"));
        assertThat(parts)
                .extracting(ComponentAmount::amount)
                .containsExactly(usd("100.00"), usd("-10.00"), usd("-6.00"), usd("6.00"));
    }

    @Test
    void partialSplitIsProportionalAndSumsToApproved() {
        List<ComponentAmount> parts = RefundMath.splitLine(line("0", "0.00"), Quantity.of(1), usd("30.00"));
        Money sum = parts.stream().map(ComponentAmount::amount).reduce(Money.zero(), Money::plus);
        assertThat(sum).isEqualTo(usd("30.00"));
        assertThat(parts.get(1).amount()).isEqualTo(usd("-3.33")); // 优惠向零取整
        assertThat(parts.get(2).bearer()).isEqualTo("SELLER");
        assertThat(parts.get(0).amount().greaterThan(usd("33.00"))).isTrue();
    }

    @Test
    void lowerInspectedAmountStillSplitsProportionally() {
        List<ComponentAmount> parts = RefundMath.splitLine(line("0", "0.00"), Quantity.of(3), usd("45.00"));
        assertThat(parts.stream().map(ComponentAmount::amount).reduce(Money.zero(), Money::plus))
                .isEqualTo(usd("45.00"));
    }

    @Test
    void lineWithoutComponentsOnlyAllowsZero() {
        LineFacts gift = new LineFacts(
                2L, ItemType.GIFT, 11L, Quantity.of(1), Quantity.ZERO, usd("0.00"), usd("0.00"), List.of());
        assertThat(RefundMath.splitLine(gift, Quantity.of(1), usd("0.00"))).isEmpty();
        assertThat(RefundMath.splitLine(line("0", "0.00"), Quantity.ZERO, usd("0.00")))
                .isEmpty();
        assertThatThrownBy(() -> RefundMath.splitLine(gift, Quantity.of(1), usd("1.00")))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void freightSplit() {
        OrderFacts o = order("98.50", "0.00", null);
        assertThat(o.freightBalance()).isEqualTo(usd("5.50"));
        assertThat(RefundMath.splitFreight(o, usd("5.50")))
                .extracting(ComponentAmount::amount)
                .containsExactly(usd("8.00"), usd("-3.00"), usd("0.50"));
        assertThat(RefundMath.splitFreight(o, usd("0.00"))).isEmpty();
        assertThat(RefundMath.splitFreight(new OrderFacts(usd("1.00"), usd("0"), List.of(), null), usd("1.00")))
                .isEmpty();
        assertThat(RefundMath.splitFreight(o, usd("2.75")).stream()
                        .map(ComponentAmount::amount)
                        .reduce(Money.zero(), Money::plus))
                .isEqualTo(usd("2.75"));
    }

    // ---------------------------------------------------------------- 退款总额与第 3、4 层

    @ParameterizedTest(name = "{0} + {1} − {2} − {3} = {4}")
    @CsvSource({
        "30.00, 0.00, 0.00, 0.00, 30.00",
        "30.00, 5.50, 7.99, 0.00, 27.51",
        "30.00, 0.00, 7.99, 25.00, 0.00", // 扣至 0 为止
        "0.00, 0.00, 0.00, 0.00, 0.00"
    })
    void refundTotal(String approved, String freight, String label, String gift, String total) {
        assertThat(RefundMath.refundTotal(usd(approved), usd(freight), usd(label), usd(gift)))
                .isEqualTo(usd(total));
    }

    @Test
    void previewWithinAllCaps() {
        Preview p = RefundMath.preview(
                List.of(new LineRequest(line("0", "0.00"), Quantity.of(3), usd("90.00"))),
                usd("5.50"),
                usd("0.00"),
                usd("0.00"),
                order("98.50", "0.00", usd("98.50")));
        assertThat(p.valid()).isTrue();
        assertThat(p.refundTotal()).isEqualTo(usd("95.50"));
        assertThat(p.freightSplits()).hasSize(3);
        assertThat(p.lines().get(0).splits()).hasSize(4);
        assertThat(p.approvedTotal()).isEqualTo(usd("90.00"));
    }

    @Test
    void previewReportsEachLayerWithoutThrowing() {
        // 第 1 层
        Preview l1 = RefundMath.preview(
                List.of(new LineRequest(line("0", "0.00"), Quantity.of(1), usd("31.00"))),
                usd("0"),
                usd("0"),
                usd("0"),
                order("98.50", "0.00", null));
        assertThat(l1.valid()).isFalse();
        assertThat(l1.lines().get(0).violation()).isEqualTo(RefundMath.EXCEEDS_QUANTITY_CAP);
        assertThat(l1.lines().get(0).splits()).isEmpty();
        // 运费余额
        Preview fr = RefundMath.preview(
                List.of(new LineRequest(line("0", "0.00"), Quantity.of(1), usd("30.00"))),
                usd("6.00"),
                usd("0"),
                usd("0"),
                order("98.50", "0.00", null));
        assertThat(fr.orderViolations()).containsExactly(RefundMath.EXCEEDS_FREIGHT_BALANCE);
        Preview neg = RefundMath.preview(List.of(), usd("-1.00"), usd("0"), usd("0"), order("98.50", "0.00", null));
        assertThat(neg.orderViolations()).contains(RefundMath.EXCEEDS_FREIGHT_BALANCE);
        // 第 3 层：子单已退（含改地址差额）使余额不足
        Preview l3 = RefundMath.preview(
                List.of(new LineRequest(line("0", "0.00"), Quantity.of(3), usd("90.00"))),
                usd("5.50"),
                usd("0"),
                usd("0"),
                order("98.50", "5.00", null));
        assertThat(l3.orderViolations()).containsExactly(RefundMath.EXCEEDS_ORDER_BALANCE);
        // 第 4 层：支付单可退不足（其他子单已退）
        Preview l4 = RefundMath.preview(
                List.of(new LineRequest(line("0", "0.00"), Quantity.of(3), usd("90.00"))),
                usd("0"),
                usd("0"),
                usd("0"),
                order("98.50", "0.00", usd("80.00")));
        assertThat(l4.orderViolations()).containsExactly(RefundMath.EXCEEDS_PAYMENT_REFUNDABLE);
        assertThat(new OrderFacts(usd("1.00"), usd("2.00"), List.of(), null).orderBalance())
                .isEqualTo(usd("0.00"));
        assertThat(new OrderFacts(usd("1.00"), usd("0"), List.of(c(AmountComponent.FREIGHT, "", "1.00", "2.00")), null)
                        .freightBalance())
                .isEqualTo(usd("0.00"));
    }

    // ---------------------------------------------------------------- 有效已退

    @Test
    void effectiveRefundedTakesTheLargerOfLedgerAndLocalPlusInFlight() {
        List<ComponentBalance> trade = comps("20.00", "-2.00", "0.00", "0.00");
        List<ComponentBalance> eff = RefundMath.effective(
                trade,
                Map.of(
                        RefundMath.key(AmountComponent.ITEM_PRICE, ""), usd("33.33"),
                        RefundMath.key(AmountComponent.ORDER_PROMO, "P1"), usd("-1.00")),
                Map.of(RefundMath.key(AmountComponent.TAX, null), usd("2.00")));
        assertThat(eff.get(0).refunded()).isEqualTo(usd("33.33")); // 本地更大（交易账本滞后）
        assertThat(eff.get(1).refunded()).isEqualTo(usd("-2.00")); // 交易更大（按绝对值）
        assertThat(eff.get(2).refunded()).isEqualTo(usd("0.00"));
        assertThat(eff.get(3).refunded()).isEqualTo(usd("2.00")); // 退款中另计
        assertThat(RefundMath.max(usd("1.00"), null)).isEqualTo(usd("1.00"));
        assertThat(RefundMath.max(usd("1.00"), usd("2.00"))).isEqualTo(usd("2.00"));
        assertThat(RefundMath.maxAbs(usd("1.00"), null)).isEqualTo(usd("1.00"));
    }
}
