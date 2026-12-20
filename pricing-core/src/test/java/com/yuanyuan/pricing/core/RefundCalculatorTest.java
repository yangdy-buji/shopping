package com.yuanyuan.pricing.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 专题“价格与金额一致性”§5.5 的示例作为黄金用例。 */
class RefundCalculatorTest {

    private static ComponentBalance bal(AmountComponent c, String original, String refunded) {
        return new ComponentBalance(c, "", null, Money.usd(original), Money.usd(refunded));
    }

    private static List<Money> amounts(List<ComponentAmount> parts) {
        return parts.stream().map(ComponentAmount::amount).toList();
    }

    /** 滤网 B 的原始组件：ITEM 30.00、满减 −2.73、券 −1.36、税 2.07，行实付 27.98。 */
    private static List<ComponentBalance> lineB() {
        return List.of(
                bal(AmountComponent.ITEM_PRICE, "30.00", "0"),
                bal(AmountComponent.ORDER_PROMO, "-2.73", "0"),
                bal(AmountComponent.COUPON, "-1.36", "0"),
                bal(AmountComponent.TAX, "2.07", "0"));
    }

    @Test
    void maxRefundableByQuantityAndRemaining() {
        Money pay = Money.usd("27.98");
        assertThat(RefundCalculator.maxRefundable(pay, pay, Quantity.of(1), Quantity.of(2), Quantity.of(2)))
                .isEqualTo(Money.usd("13.99"));
        // 剩余全部数量：取行余额
        assertThat(RefundCalculator.maxRefundable(
                        pay, Money.usd("13.99"), Quantity.of(1), Quantity.of(1), Quantity.of(2)))
                .isEqualTo(Money.usd("13.99"));
        // 按件向下取整：10.00 × 1 ÷ 3 = 3.33
        assertThat(RefundCalculator.maxRefundable(
                        Money.usd("10.00"), Money.usd("10.00"), Quantity.of(1), Quantity.of(3), Quantity.of(3)))
                .isEqualTo(Money.usd("3.33"));
        // 余额兜底（此前有非按件的部分退款）
        assertThat(RefundCalculator.maxRefundable(
                        Money.usd("10.00"), Money.usd("2.00"), Quantity.of(1), Quantity.of(3), Quantity.of(3)))
                .isEqualTo(Money.usd("2.00"));
    }

    @Test
    void maxRefundableRejectsInvalidQuantities() {
        Money m = Money.usd("1");
        assertThatThrownBy(() -> RefundCalculator.maxRefundable(m, m, Quantity.of(1), Quantity.of(1), Quantity.ZERO))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RefundCalculator.maxRefundable(m, m, Quantity.ZERO, Quantity.of(1), Quantity.of(1)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RefundCalculator.maxRefundable(m, m, Quantity.of(2), Quantity.of(1), Quantity.of(2)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void designExampleStepOnePartial() {
        List<ComponentAmount> parts = RefundCalculator.split(lineB(), Money.usd("13.99"), false);
        assertThat(amounts(parts))
                .containsExactly(Money.usd("15.00"), Money.usd("-1.36"), Money.usd("-0.68"), Money.usd("1.03"));
    }

    @Test
    void designExampleStepTwoTakeAll() {
        List<ComponentBalance> after = List.of(
                bal(AmountComponent.ITEM_PRICE, "30.00", "15.00"),
                bal(AmountComponent.ORDER_PROMO, "-2.73", "-1.36"),
                bal(AmountComponent.COUPON, "-1.36", "-0.68"),
                bal(AmountComponent.TAX, "2.07", "1.03"));
        assertThat(amounts(RefundCalculator.split(after, Money.usd("13.99"), true)))
                .containsExactly(Money.usd("15.00"), Money.usd("-1.37"), Money.usd("-0.68"), Money.usd("1.04"));
        // 同意金额等于行余额时按退完处理
        assertThat(amounts(RefundCalculator.split(after, Money.usd("13.99"), false)))
                .containsExactly(Money.usd("15.00"), Money.usd("-1.37"), Money.usd("-0.68"), Money.usd("1.04"));
    }

    @Test
    void differenceGoesToItemPrice() {
        // 补偿 5.00：比例 0.1787...，ITEM 5.36、满减 −0.48、券 −0.24、税 0.36，合计 5.00 → 无差额；换 7.77 制造差额
        List<ComponentAmount> parts = RefundCalculator.split(lineB(), Money.usd("7.77"), false);
        assertThat(parts.stream().map(ComponentAmount::amount).reduce(Money.zero(), Money::plus))
                .isEqualTo(Money.usd("7.77"));
        assertThat(parts.get(0).component()).isEqualTo(AmountComponent.ITEM_PRICE);
    }

    @Test
    void differenceSpillsToTaxWhenItemPriceExhausted() {
        // ITEM 只剩 0.01，差额无法全部计入 ITEM，余下计入 TAX
        List<ComponentBalance> balances = List.of(
                bal(AmountComponent.ITEM_PRICE, "10.00", "9.99"),
                bal(AmountComponent.ORDER_PROMO, "-0.03", "0"),
                bal(AmountComponent.TAX, "0.07", "0"));
        // 行余额 0.05；退 0.04：比例 0.8 → ITEM 0.008→0.00、满减 −0.024→−0.02、税 0.056→0.05，合计 0.03，差 0.01
        List<ComponentAmount> parts = RefundCalculator.split(balances, Money.usd("0.04"), false);
        assertThat(amounts(parts)).containsExactly(Money.usd("0.01"), Money.usd("-0.02"), Money.usd("0.05"));

        List<ComponentBalance> noItemRoom = List.of(
                bal(AmountComponent.ITEM_PRICE, "1.00", "1.00"),
                bal(AmountComponent.ORDER_PROMO, "-0.03", "0"),
                bal(AmountComponent.TAX, "0.07", "0"));
        // 行余额 0.04；退 0.03：比例 0.75 → ITEM 0、满减 −0.0225→−0.02、税 0.0525→0.05，合计 0.03 → 无差额
        assertThat(amounts(RefundCalculator.split(noItemRoom, Money.usd("0.03"), false)))
                .containsExactly(Money.usd("0.00"), Money.usd("-0.02"), Money.usd("0.05"));
        // 退 0.01：比例 0.25 → 满减 −0.0075→0.00、税 0.0175→0.01，合计 0.01
        assertThat(amounts(RefundCalculator.split(noItemRoom, Money.usd("0.01"), false)))
                .containsExactly(Money.usd("0.00"), Money.usd("0.00"), Money.usd("0.01"));
    }

    @Test
    void negativeDifferenceReducesItemPrice() {
        // 负数优惠向零取整会使合计偏大：ITEM 1.00、满减 −0.99、行余额 0.01，退 0.005 不合法；构造 ratio 使合计超出
        List<ComponentBalance> balances = List.of(
                bal(AmountComponent.ITEM_PRICE, "3.00", "0"),
                bal(AmountComponent.ORDER_PROMO, "-2.99", "0"),
                bal(AmountComponent.TAX, "0.02", "0"));
        // 行余额 0.03；退 0.01：比例 0.3333333333 → ITEM 0.99、满减 −0.99（−0.9966 向零）、税 0.00，合计 0.00，差 +0.01 → ITEM 1.00
        assertThat(amounts(RefundCalculator.split(balances, Money.usd("0.01"), false)))
                .containsExactly(Money.usd("1.00"), Money.usd("-0.99"), Money.usd("0.00"));
        List<ComponentBalance> b2 = List.of(
                bal(AmountComponent.ORDER_PROMO, "-0.55", "0"),
                bal(AmountComponent.ITEM_PRICE, "1.00", "0"),
                bal(AmountComponent.TAX, "0.10", "0"));
        // 行余额 0.55；退 0.50：比例 0.9090909090 → 满减 −0.49、ITEM 0.90、税 0.09，合计 0.50
        assertThat(amounts(RefundCalculator.split(b2, Money.usd("0.50"), false)))
                .containsExactly(Money.usd("-0.49"), Money.usd("0.90"), Money.usd("0.09"));
    }

    @Test
    void freightAbsorbsDifferenceBeforeTax() {
        // 退运费的组件里没有 ITEM_PRICE：免税运费 5.99 退 3.00，比例 0.5008347245 → 2.99，差 0.01 由运费本身吸收（全局 review C-02）
        assertThat(amounts(RefundCalculator.split(
                        List.of(bal(AmountComponent.FREIGHT, "5.99", "0")), Money.usd("3.00"), false)))
                .containsExactly(Money.usd("3.00"));
        // 有运费税：运费 8.00、运费优惠 −3.00、税 0.50，余额 5.50，退 2.75 → 4.00、−1.50、0.25；退 1.00 时差额进运费而不是税
        List<ComponentBalance> taxed = List.of(
                bal(AmountComponent.FREIGHT, "8.00", "0"),
                bal(AmountComponent.SHIPPING_PROMO, "-3.00", "0"),
                bal(AmountComponent.TAX, "0.50", "0"));
        // 比例 0.1818181818 → 运费 1.45、优惠 −0.54、税 0.09，合计 1.00
        assertThat(amounts(RefundCalculator.split(taxed, Money.usd("1.00"), false)))
                .containsExactly(Money.usd("1.45"), Money.usd("-0.54"), Money.usd("0.09"));
        // 退 0.99：比例 0.18 → 运费 1.44、优惠 −0.54、税 0.09，合计 0.99
        // 退 2.00：比例 0.3636363636 → 运费 2.90、优惠 −1.09、税 0.18，合计 1.99，差 0.01 → 运费 2.91，税不变
        assertThat(amounts(RefundCalculator.split(taxed, Money.usd("2.00"), false)))
                .containsExactly(Money.usd("2.91"), Money.usd("-1.09"), Money.usd("0.18"));
        // 多个运费组件：每项 0.333 → 0.33，合计 0.99，差 0.01 计入第一项
        List<ComponentBalance> three = List.of(
                bal(AmountComponent.FREIGHT, "1.00", "0"),
                bal(AmountComponent.FREIGHT, "1.00", "0"),
                bal(AmountComponent.FREIGHT, "1.00", "0"));
        assertThat(amounts(RefundCalculator.split(three, Money.usd("1.00"), false)))
                .containsExactly(Money.usd("0.34"), Money.usd("0.33"), Money.usd("0.33"));
    }

    @Test
    void cannotAbsorbWithoutItemFreightOrTax() {
        List<ComponentBalance> balances = List.of(
                bal(AmountComponent.REGULATORY_FEE, "1.00", "0"),
                bal(AmountComponent.REGULATORY_FEE, "1.00", "0"),
                bal(AmountComponent.REGULATORY_FEE, "1.00", "0"));
        // 每项 0.333 → 0.33，合计 0.99，差 0.01 无处吸收
        assertThatThrownBy(() -> RefundCalculator.split(balances, Money.usd("1.00"), false))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void rejectsOutOfRangeApproved() {
        assertThatThrownBy(() -> RefundCalculator.split(lineB(), Money.usd("28.00"), false))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RefundCalculator.split(lineB(), Money.usd("-1.00"), false))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void componentBalanceAndSourceIdsArePreserved() {
        ComponentBalance coupon =
                new ComponentBalance(AmountComponent.COUPON, "c-9", "PLATFORM", Money.usd("-1.00"), Money.usd("-0.25"));
        assertThat(coupon.balance()).isEqualTo(Money.usd("-0.75"));
        List<ComponentAmount> parts = RefundCalculator.split(
                List.of(bal(AmountComponent.ITEM_PRICE, "10.00", "0"), coupon), Money.usd("4.62"), false);
        assertThat(parts.get(1).sourceId()).isEqualTo("c-9");
        assertThat(parts.get(1).bearer()).isEqualTo("PLATFORM");
        assertThat(amounts(parts).stream().reduce(Money.zero(), Money::plus)).isEqualTo(Money.usd("4.62"));
    }

    /** 券用途随拆分透传（变更 iteration-4 #360）：部分退与全退都保留 purpose，旧构造器为空。 */
    @Test
    void splitKeepsCouponPurpose() {
        List<ComponentBalance> line = List.of(
                new ComponentBalance(AmountComponent.ITEM_PRICE, "", null, Money.usd("20.00"), Money.zero()),
                new ComponentBalance(
                        AmountComponent.COUPON, "c-1", "PLATFORM", Money.usd("-5.00"), Money.zero(), "COMPENSATION"));
        List<ComponentAmount> half = RefundCalculator.split(line, Money.usd("7.50"), false);
        assertThat(half.get(1).purpose()).isEqualTo("COMPENSATION");
        assertThat(half.get(0).purpose()).isNull();
        List<ComponentAmount> all = RefundCalculator.split(line, Money.usd("15.00"), true);
        assertThat(all.get(1).purpose()).isEqualTo("COMPENSATION");
        assertThat(all.get(1).amount()).isEqualTo(Money.usd("-5.00"));
        assertThat(new ComponentAmount(AmountComponent.TAX, "", null, Money.usd("1.00")).purpose())
                .isNull();
    }
}
