package com.yuanyuan.aftersale.domain;

import static org.assertj.core.api.Assertions.assertThat;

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
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * 未收到货 / 丢件退运费（E27，变更 iteration-5 #710）：只对原因 NOT_RECEIVED / PACKAGE_LOST 的退款生效，
 * 本单退完子单剩余全部商品（GOODS）时退运费余额（运费 − 已退运费，含运费优惠与运费税），否则不退；拒收 / 地址原因的退回发件人不退。
 */
class NotReceivedFreightRuleTest {

    static Money usd(String v) {
        return Money.usd(v);
    }

    static ComponentBalance c(AmountComponent comp, String src, String original, String refunded) {
        return new ComponentBalance(comp, src, "PLATFORM", usd(original), usd(refunded));
    }

    /** dev 实测订单：$12 商品（税 0.35）+ $5.95 运费（运费税 0.29），实付 18.59。 */
    static LineFacts devLine(String refundedQty) {
        return new LineFacts(
                1L,
                ItemType.GOODS,
                null,
                Quantity.of(1),
                Quantity.of(refundedQty),
                usd("12.35"),
                usd("0.00"),
                List.of(
                        c(AmountComponent.ITEM_PRICE, "", "12.00", "0.00"),
                        c(AmountComponent.TAX, "", "0.35", "0.00")));
    }

    static OrderFacts devOrder(String freightRefunded, String taxRefunded) {
        return new OrderFacts(
                usd("18.59"),
                usd("0.00"),
                List.of(
                        c(AmountComponent.FREIGHT, "", "5.95", freightRefunded),
                        c(AmountComponent.TAX, "", "0.29", taxRefunded)),
                usd("18.59"));
    }

    static LineFacts goods(long id, int qty, int refunded) {
        return new LineFacts(
                id,
                ItemType.GOODS,
                null,
                Quantity.of(qty),
                Quantity.of(refunded),
                usd("10.00"),
                usd("0.00"),
                List.of());
    }

    @Test
    void appliesOnlyToNotReceivedAndLostReasons() {
        assertThat(NotReceivedFreightRule.applies("NOT_RECEIVED")).isTrue();
        assertThat(NotReceivedFreightRule.applies("PACKAGE_LOST")).isTrue();
        assertThat(NotReceivedFreightRule.applies("RETURN_TO_SENDER")).isFalse();
        assertThat(NotReceivedFreightRule.applies("DAMAGED")).isFalse();
        assertThat(NotReceivedFreightRule.applies(null)).isFalse();
    }

    @Test
    void wholeSubOrderNotReceivedRefundsTheFullFreightIncludingFreightTax() {
        OrderFacts o = devOrder("0.00", "0.00");
        Money f = NotReceivedFreightRule.freight("NOT_RECEIVED", List.of(devLine("0")), Map.of(1L, BigDecimal.ONE), o);
        assertThat(f).isEqualTo(usd("6.24"));
        // 运费拆为 FREIGHT 与运费税；退款总额 = 商品行实付 + 运费 + 运费税 = 订单实付
        List<ComponentAmount> splits = RefundMath.splitFreight(o, f);
        assertThat(splits)
                .extracting(ComponentAmount::component, ComponentAmount::amount)
                .containsExactlyInAnyOrder(
                        org.assertj.core.groups.Tuple.tuple(AmountComponent.FREIGHT, usd("5.95")),
                        org.assertj.core.groups.Tuple.tuple(AmountComponent.TAX, usd("0.29")));
        Preview p = RefundMath.preview(
                List.of(new LineRequest(devLine("0"), Quantity.of(1), usd("12.35"))), f, Money.zero(), Money.zero(), o);
        assertThat(p.valid()).isTrue();
        assertThat(p.refundTotal()).isEqualTo(usd("18.59"));
    }

    @Test
    void shippingPromoIsNettedIntoTheFreightRefund() {
        OrderFacts o = new OrderFacts(
                usd("20.00"),
                usd("0.00"),
                List.of(
                        c(AmountComponent.FREIGHT, "", "8.00", "0.00"),
                        c(AmountComponent.SHIPPING_PROMO, "S1", "-3.00", "0.00"),
                        c(AmountComponent.TAX, "", "0.50", "0.00")),
                null);
        Money f =
                NotReceivedFreightRule.freight("PACKAGE_LOST", List.of(goods(1, 1, 0)), Map.of(1L, BigDecimal.ONE), o);
        assertThat(f).isEqualTo(usd("5.50"));
        assertThat(RefundMath.splitFreight(o, f))
                .extracting(ComponentAmount::component)
                .containsExactlyInAnyOrder(
                        AmountComponent.FREIGHT, AmountComponent.SHIPPING_PROMO, AmountComponent.TAX);
    }

    @Test
    void partialNotReceivedDoesNotRefundFreightUntilTheLastGoodsAreCovered() {
        OrderFacts o = devOrder("0.00", "0.00");
        List<LineFacts> lines = List.of(goods(1, 2, 0), goods(2, 1, 0));
        // 只退行 1 的 1 件：不退运费
        assertThat(NotReceivedFreightRule.freight("NOT_RECEIVED", lines, Map.of(1L, BigDecimal.ONE), o))
                .isEqualTo(Money.zero());
        // 退行 1 全部，行 2 未退：不退运费
        assertThat(NotReceivedFreightRule.freight("NOT_RECEIVED", lines, Map.of(1L, new BigDecimal("2")), o))
                .isEqualTo(Money.zero());
        // 行 1 已退 2 件（前一张单），本单退完行 2：子单最后一张，退运费余额
        List<LineFacts> after = List.of(goods(1, 2, 2), goods(2, 1, 0));
        assertThat(NotReceivedFreightRule.freight("NOT_RECEIVED", after, Map.of(2L, BigDecimal.ONE), o))
                .isEqualTo(usd("6.24"));
    }

    @Test
    void giftAndServiceLinesDoNotBlockTheFreightRefund() {
        OrderFacts o = devOrder("0.00", "0.00");
        LineFacts gift = new LineFacts(
                9L, ItemType.GIFT, 1L, Quantity.of(1), Quantity.ZERO, usd("0.00"), usd("0.00"), List.of());
        LineFacts service = new LineFacts(
                8L, ItemType.SERVICE, 1L, Quantity.of(1), Quantity.ZERO, usd("30.00"), usd("0.00"), List.of());
        assertThat(NotReceivedFreightRule.freight(
                        "NOT_RECEIVED", List.of(goods(1, 1, 0), gift, service), Map.of(1L, BigDecimal.ONE), o))
                .isEqualTo(usd("6.24"));
    }

    @Test
    void freightNeverExceedsTheRemainingFreightBalance() {
        // 已退过部分运费（如改地址差额或客服追加）：只退剩余
        OrderFacts o = devOrder("2.00", "0.00");
        assertThat(NotReceivedFreightRule.freight("NOT_RECEIVED", List.of(devLine("0")), Map.of(1L, BigDecimal.ONE), o))
                .isEqualTo(usd("4.24"));
        // 运费已全退：0
        OrderFacts done = devOrder("5.95", "0.29");
        assertThat(NotReceivedFreightRule.freight(
                        "NOT_RECEIVED", List.of(devLine("0")), Map.of(1L, BigDecimal.ONE), done))
                .isEqualTo(Money.zero());
    }

    @Test
    void otherReasonsNeverRefundFreight() {
        OrderFacts o = devOrder("0.00", "0.00");
        assertThat(NotReceivedFreightRule.freight(
                        "RETURN_TO_SENDER", List.of(devLine("0")), Map.of(1L, BigDecimal.ONE), o))
                .isEqualTo(Money.zero());
        assertThat(NotReceivedFreightRule.freight("DEFECTIVE", List.of(devLine("0")), Map.of(1L, BigDecimal.ONE), o))
                .isEqualTo(Money.zero());
    }
}
