package com.yuanyuan.pricing.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.common.Money;
import com.yuanyuan.pricing.core.DisputeSplit.Part;
import com.yuanyuan.pricing.core.DisputeSplit.Share;
import java.util.List;
import org.junit.jupiter.api.Test;

class DisputeSplitTest {

    private static Share share(String key, String paid, String tax) {
        return new Share(key, Money.usd(paid), Money.usd(tax));
    }

    @Test
    void singleOrderFullDisputeReversesAllTax() {
        // 资金与结算 §5 示例：实付 109.59，其中税 7.60；全额拒付 → 税冲回 7.60、损失 101.99
        List<Part> parts = DisputeSplit.split(Money.usd("109.59"), List.of(share("S1", "109.59", "7.60")));
        assertThat(parts).containsExactly(new Part("S1", Money.usd("109.59"), Money.usd("7.60")));
    }

    @Test
    void splitsByPaidAcrossSubOrdersSortedByKeyAndSumsExactly() {
        List<Part> parts = DisputeSplit.split(
                Money.usd("50.00"), List.of(share("S2", "30.00", "0.00"), share("S1", "80.00", "6.40")));
        assertThat(parts).extracting(Part::key).containsExactly("S1", "S2");
        // 50 按 80 : 30 → 36.36 / 13.64；S1 的税 = 36.36 × 6.40 / 80 = 2.9088 → 2.91，S2 免税
        assertThat(parts.get(0).amount()).isEqualTo(Money.usd("36.36"));
        assertThat(parts.get(1).amount()).isEqualTo(Money.usd("13.64"));
        assertThat(parts.get(0).tax()).isEqualTo(Money.usd("2.91"));
        assertThat(parts.get(1).tax()).isEqualTo(Money.usd("0.00"));
        assertThat(parts.get(0).amount().plus(parts.get(1).amount())).isEqualTo(Money.usd("50.00"));
    }

    @Test
    void inputOrderDoesNotChangeResult() {
        List<Share> a = List.of(share("A", "10.01", "0.71"), share("B", "20.02", "1.42"), share("C", "0.03", "0.00"));
        List<Share> b = List.of(a.get(2), a.get(0), a.get(1));
        assertThat(DisputeSplit.split(Money.usd("17.77"), a)).isEqualTo(DisputeSplit.split(Money.usd("17.77"), b));
    }

    @Test
    void zeroPaidOrderAndZeroAmountGetNothing() {
        List<Part> parts = DisputeSplit.split(
                Money.usd("10.00"), List.of(share("A", "10.00", "1.00"), share("B", "0.00", "0.00")));
        assertThat(parts.get(1).amount()).isEqualTo(Money.usd("0.00"));
        assertThat(parts.get(1).tax()).isEqualTo(Money.usd("0.00"));
        assertThat(DisputeSplit.split(Money.usd("0.00"), List.of(share("A", "10.00", "1.00")))
                        .get(0)
                        .tax())
                .isEqualTo(Money.usd("0.00"));
    }

    @Test
    void allTaxShareMeansWholeAmountIsTax() {
        assertThat(DisputeSplit.split(Money.usd("3.00"), List.of(share("A", "5.00", "5.00")))
                        .get(0)
                        .tax())
                .isEqualTo(Money.usd("3.00"));
    }

    @Test
    void remainingSharesAfterPartialRefund() {
        // 实付 160.45（税 13.10）已退 26.00（其中税 1.00）→ 剩余 134.45 / 12.10；按剩余额拒付全部冲回剩余税
        List<DisputeSplit.Part> parts = DisputeSplit.split(Money.usd("134.45"), List.of(share("A", "134.45", "12.10")));
        assertThat(parts.get(0).amount()).isEqualTo(Money.usd("134.45"));
        assertThat(parts.get(0).tax()).isEqualTo(Money.usd("12.10"));
    }

    @Test
    void disputeAboveRemainingCapsTaxAtRemainingTax() {
        // 部分退款后买家仍按原额 160.45 拒付：税额不超过剩余税 12.10
        assertThat(DisputeSplit.split(Money.usd("160.45"), List.of(share("A", "134.45", "12.10")))
                        .get(0)
                        .tax())
                .isEqualTo(Money.usd("12.10"));
        assertThat(DisputeSplit.split(Money.usd("8.00"), List.of(share("A", "5.00", "5.00")))
                        .get(0)
                        .tax())
                .isEqualTo(Money.usd("5.00"));
    }

    @Test
    void rejectsInvalidInput() {
        assertThatThrownBy(() -> DisputeSplit.split(Money.usd("-1.00"), List.of(share("A", "1.00", "0.00"))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> DisputeSplit.split(Money.usd("1.00"), List.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> DisputeSplit.split(Money.usd("1.00"), List.of(share("A", "0.00", "0.00"))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> share("A", "1.00", "2.00")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> share("A", "-1.00", "0.00")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> share("A", "1.00", "-0.01")).isInstanceOf(IllegalArgumentException.class);
    }
}
