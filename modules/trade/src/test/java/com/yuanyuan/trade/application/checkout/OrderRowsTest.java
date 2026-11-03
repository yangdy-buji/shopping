package com.yuanyuan.trade.application.checkout;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.common.Money;
import com.yuanyuan.pricing.core.AmountComponent;
import com.yuanyuan.pricing.core.AmountDetail;
import com.yuanyuan.pricing.core.ItemType;
import com.yuanyuan.pricing.core.PriceResult;
import com.yuanyuan.pricing.core.PricingMode;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** 只缺赠品时去掉被放弃的赠品行：子单与父单金额与落库的行、明细之和一致（iteration-4 #281）。 */
class OrderRowsTest {

    static Money usd(String v) {
        return Money.usd(v);
    }

    static PriceResult.LineResult line(String key, ItemType type, String item, String discount, String tax) {
        Money i = usd(item);
        Money d = usd(discount);
        Money t = usd(tax);
        return new PriceResult.LineResult(
                key,
                type,
                null,
                "G1",
                1L,
                2L,
                i,
                i,
                "LIST",
                1,
                i,
                d,
                t,
                i.minus(d).plus(t));
    }

    static PriceResult result() {
        List<PriceResult.LineResult> lines = List.of(
                line("L1", ItemType.GOODS, "20.00", "2.00", "1.44"),
                line("gift:9:20", ItemType.GIFT, "5.00", "5.00", "0.00"));
        PriceResult.GroupResult g = new PriceResult.GroupResult(
                "G1",
                1L,
                usd("25.00"),
                usd("7.00"),
                usd("5.99"),
                usd("0.00"),
                usd("0.00"),
                usd("0.00"),
                usd("1.44"),
                usd("25.43"));
        PriceResult.Totals totals = new PriceResult.Totals(
                usd("25.00"), usd("7.00"), usd("5.99"), usd("0.00"), usd("1.44"), usd("0.00"), usd("25.43"));
        List<AmountDetail> details = List.of(
                new AmountDetail("L1", "G1", AmountComponent.ITEM_PRICE, usd("20.00"), null, null, null, null),
                new AmountDetail("L1", "G1", AmountComponent.ORDER_PROMO, usd("-2.00"), null, null, null, null),
                new AmountDetail("L1", "G1", AmountComponent.TAX, usd("1.44"), null, null, null, null),
                new AmountDetail("gift:9:20", "G1", AmountComponent.ITEM_PRICE, usd("5.00"), null, null, null, null),
                new AmountDetail("gift:9:20", "G1", AmountComponent.GIFT_PROMO, usd("-5.00"), null, null, null, null),
                new AmountDetail(null, "G1", AmountComponent.FREIGHT, usd("5.99"), null, null, null, null));
        return new PriceResult(
                PricingMode.SUBMIT, lines, List.of(g), totals, details, List.of(), Map.of(), false, "q", "v");
    }

    @Test
    void droppedGiftIsRemovedFromOrderAndParentAmounts() {
        PriceResult r = OrderRows.withoutLines(result(), Set.of("gift:9:20"));

        PriceResult.GroupResult g = r.groups().getFirst();
        assertThat(g.itemAmount()).isEqualTo(usd("20.00"));
        assertThat(g.discount()).isEqualTo(usd("2.00"));
        assertThat(g.freight()).isEqualTo(usd("5.99"));
        assertThat(g.tax()).isEqualTo(usd("1.44"));
        assertThat(g.payAmount()).isEqualTo(usd("25.43"));
        assertThat(r.totals().item()).isEqualTo(usd("20.00"));
        assertThat(r.totals().discount()).isEqualTo(usd("2.00"));
        assertThat(r.totals().pay()).isEqualTo(usd("25.43"));
        assertThat(r.lines()).extracting(PriceResult.LineResult::lineKey).containsExactly("L1");
        assertThat(r.details()).noneMatch(d -> "gift:9:20".equals(d.lineKey()));

        // 恒等式：子单金额 = 留下的明细之和
        Money sum = r.details().stream().map(AmountDetail::amount).reduce(Money.zero(), Money::plus);
        assertThat(sum).isEqualTo(g.payAmount());
        Money items = r.details().stream()
                .filter(d -> d.component() == AmountComponent.ITEM_PRICE)
                .map(AmountDetail::amount)
                .reduce(Money.zero(), Money::plus);
        assertThat(items).isEqualTo(g.itemAmount());
    }

    @Test
    void nothingDroppedKeepsTheResult() {
        PriceResult r = result();
        assertThat(OrderRows.withoutLines(r, Set.of())).isSameAs(r);
    }
}
