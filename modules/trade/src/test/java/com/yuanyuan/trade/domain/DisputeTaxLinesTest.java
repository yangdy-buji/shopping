package com.yuanyuan.trade.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.common.Money;
import com.yuanyuan.pricing.core.DisputeSplit;
import com.yuanyuan.trade.domain.DisputeTaxLines.Detail;
import com.yuanyuan.trade.domain.DisputeTaxLines.Line;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 拒付败诉税务冲回行（变更 iteration-4 #47）。 */
class DisputeTaxLinesTest {

    static Detail d(Long itemId, String component, String amount) {
        return new Detail(itemId, component, Money.usd(amount));
    }

    final Map<Long, String> keys = Map.of(1L, "L1", 2L, "L2");

    @Test
    void fullDisputeReversesEachLineAndShipping() {
        List<Detail> details = List.of(
                d(1L, "ITEM_PRICE", "60.00"),
                d(1L, "TAX", "4.80"),
                d(2L, "ITEM_PRICE", "40.00"),
                d(2L, "ORDER_PROMO", "-10.00"),
                d(2L, "TAX", "2.40"),
                d(null, "FREIGHT", "5.00"),
                d(null, "TAX", "0.40"));
        // 实付 102.60、税 7.60；全额拒付
        DisputeSplit.Part part = new DisputeSplit.Part("S1", Money.usd("102.60"), Money.usd("7.60"));
        List<Line> lines = DisputeTaxLines.lines("S1", keys, details, part);
        assertThat(lines)
                .containsExactly(
                        new Line("L1", Money.usd("60.00"), Money.usd("4.80")),
                        new Line("L2", Money.usd("30.00"), Money.usd("2.40")),
                        new Line("SHIPPING:S1", Money.usd("5.00"), Money.usd("0.40")));
    }

    @Test
    void regulatoryFeeShareIsNotSubmitted() {
        List<Detail> details =
                List.of(d(1L, "ITEM_PRICE", "100.00"), d(1L, "TAX", "8.00"), d(null, "REGULATORY_FEE", "0.28"));
        DisputeSplit.Part part = new DisputeSplit.Part("S1", Money.usd("108.28"), Money.usd("8.28"));
        List<Line> lines = DisputeTaxLines.lines("S1", keys, details, part);
        assertThat(lines).containsExactly(new Line("L1", Money.usd("100.00"), Money.usd("8.00")));
    }

    @Test
    void noTaxMeansNoLines() {
        List<Detail> details = List.of(d(1L, "ITEM_PRICE", "10.00"));
        assertThat(DisputeTaxLines.lines(
                        "S1", keys, details, new DisputeSplit.Part("S1", Money.usd("10.00"), Money.usd("0.00"))))
                .isEmpty();
        // 只有州规定费用：税额全部落在费用那一份，不提交
        assertThat(DisputeTaxLines.lines(
                        "S1",
                        keys,
                        List.of(d(1L, "ITEM_PRICE", "10.00"), d(null, "REGULATORY_FEE", "0.28")),
                        new DisputeSplit.Part("S1", Money.usd("10.28"), Money.usd("0.28"))))
                .isEmpty();
        // 行键未知（明细引用不存在的行）且无运费
        assertThat(DisputeTaxLines.lines(
                        "S1",
                        keys,
                        List.of(d(9L, "TAX", "1.00")),
                        new DisputeSplit.Part("S1", Money.usd("1.00"), Money.usd("1.00"))))
                .isEmpty();
    }

    @Test
    void allTaxNoBase() {
        List<Line> lines = DisputeTaxLines.lines(
                "S1",
                keys,
                List.of(d(1L, "TAX", "1.00")),
                new DisputeSplit.Part("S1", Money.usd("1.00"), Money.usd("1.00")));
        assertThat(lines).containsExactly(new Line("L1", Money.usd("0.00"), Money.usd("1.00")));
    }
}
