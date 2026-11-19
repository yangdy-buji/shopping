package com.yuanyuan.selection.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.common.Money;
import java.math.BigDecimal;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/** 到手成本与毛利（平台 SPI X2 验收：每个成本项单独为 0 / 非 0、尾数与 .99 取整）。 */
class LandedCostTest {

    static final Money ZERO = Money.zero();

    static LandedCost.Params params(String feeRate, String fixed, String reserve, String cac) {
        return new LandedCost.Params(
                new BigDecimal(feeRate),
                Money.usd(fixed),
                new BigDecimal(reserve),
                Money.usd(cac),
                new BigDecimal("0.30"),
                new BigDecimal("4.0"));
    }

    /** 售价 20.00，每次只有一个成本项非 0。 */
    static Stream<Arguments> eachCostItem() {
        return Stream.of(
                Arguments.of("all zero", ZERO, ZERO, params("0", "0", "0", "0"), "0.00", "20.00", "1.0000"),
                Arguments.of(
                        "source cost", Money.usd("5.00"), ZERO, params("0", "0", "0", "0"), "5.00", "15.00", "0.7500"),
                Arguments.of(
                        "shipping", ZERO, Money.usd("2.00"), params("0", "0", "0", "0"), "2.00", "18.00", "0.9000"),
                Arguments.of("payment fee rate", ZERO, ZERO, params("0.029", "0", "0", "0"), "0.58", "19.42", "0.9710"),
                Arguments.of("payment fee fixed", ZERO, ZERO, params("0", "0.30", "0", "0"), "0.30", "19.70", "0.9850"),
                Arguments.of("return reserve", ZERO, ZERO, params("0", "0", "0.05", "0"), "1.00", "19.00", "0.9500"),
                Arguments.of("cac", ZERO, ZERO, params("0", "0", "0", "3.00"), "3.00", "17.00", "0.8500"),
                Arguments.of(
                        "all together",
                        Money.usd("5.00"),
                        Money.usd("2.00"),
                        params("0.029", "0.30", "0.05", "3.00"),
                        "11.88",
                        "8.12",
                        "0.4060"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("eachCostItem")
    void eachCostItemCounts(
            String name, Money cost, Money ship, LandedCost.Params p, String landed, String margin, String rate) {
        LandedCost.Breakdown b = LandedCost.at(cost, ship, Money.usd("20.00"), p);
        assertThat(b.landedCost()).isEqualTo(Money.usd(landed));
        assertThat(b.marginAmount()).isEqualTo(Money.usd(margin));
        assertThat(b.marginRate()).isEqualByComparingTo(rate);
        assertThat(b.sourceCost()
                        .plus(b.shipping())
                        .plus(b.paymentFee())
                        .plus(b.returnReserve())
                        .plus(b.cac()))
                .as("landed cost is the sum of its items")
                .isEqualTo(b.landedCost());
    }

    @Test
    void feeRoundsHalfUpToCents() {
        // 16.99 × 2.9% = 0.49271 → 0.49；16.99 × 5% = 0.8495 → 0.85
        LandedCost.Breakdown b =
                LandedCost.at(Money.usd("5.00"), Money.usd("2.00"), Money.usd("16.99"), LandedCost.Params.defaults());
        assertThat(b.paymentFee()).isEqualTo(Money.usd("0.79"));
        assertThat(b.returnReserve()).isEqualTo(Money.usd("0.85"));
        assertThat(b.landedCost()).isEqualTo(Money.usd("11.64"));
        assertThat(b.marginAmount()).isEqualTo(Money.usd("5.35"));
        assertThat(b.marginRate()).isEqualByComparingTo("0.3149");
    }

    @Test
    void suggestedPriceIsTheLowest99ThatMeetsTheFloor() {
        // (5 + 2 + 0.30 + 3) ÷ (1 − 0.029 − 0.05 − 0.30) = 16.586… → 16.99
        LandedCost.Result r = LandedCost.evaluate(
                Money.usd("5.00"), Money.usd("2.00"), Optional.empty(), LandedCost.Params.defaults());
        assertThat(r.floorPrice()).contains(Money.usd("16.99"));
        assertThat(r.ceiling()).isEqualTo(Money.usd("28.00"));
        assertThat(r.suggested().price()).isEqualTo(Money.usd("16.99"));
        assertThat(r.meetsFloor()).isTrue();
        assertThat(r.suggested().marginRate()).isGreaterThanOrEqualTo(new BigDecimal("0.30"));
        // 低一档（15.99）就达不到底线
        assertThat(LandedCost.at(Money.usd("5.00"), Money.usd("2.00"), Money.usd("15.99"), LandedCost.Params.defaults())
                        .marginRate())
                .isLessThan(new BigDecimal("0.30"));
    }

    @Test
    void marketPriceBelowTheFloorMeansMarginBelowFloor() {
        LandedCost.Result r = LandedCost.evaluate(
                Money.usd("5.00"), Money.usd("2.00"), Optional.of(Money.usd("12.00")), LandedCost.Params.defaults());
        assertThat(r.ceiling()).isEqualTo(Money.usd("12.00"));
        assertThat(r.suggested().price()).isEqualTo(Money.usd("11.99"));
        assertThat(r.meetsFloor()).isFalse();
    }

    @Test
    void cheapItemsCannotCarryTheAcquisitionCost() {
        // (0.60 + 0.40 + 0.30 + 3) ÷ 0.621 = 6.92 → 6.99，但上限 (0.60 + 0.40) × 4 = 4.00 → 3.99
        LandedCost.Result r = LandedCost.evaluate(
                Money.usd("0.60"), Money.usd("0.40"), Optional.empty(), LandedCost.Params.defaults());
        assertThat(r.floorPrice()).contains(Money.usd("6.99"));
        assertThat(r.suggested().price()).isEqualTo(Money.usd("3.99"));
        assertThat(r.meetsFloor()).isFalse();
    }

    @Test
    void infeasibleFloorHasNoFloorPrice() {
        LandedCost.Params p = new LandedCost.Params(
                new BigDecimal("0.029"),
                Money.usd("0.30"),
                new BigDecimal("0.05"),
                Money.usd("3.00"),
                new BigDecimal("0.95"),
                new BigDecimal("4.0"));
        LandedCost.Result r = LandedCost.evaluate(Money.usd("5.00"), Money.usd("2.00"), Optional.empty(), p);
        assertThat(r.floorPrice()).isEmpty();
        assertThat(r.suggested().price()).isEqualTo(Money.usd("27.99"));
        assertThat(r.meetsFloor()).isFalse();
    }

    @Test
    void rounding99() {
        assertThat(LandedCost.roundUp99(new BigDecimal("16.5861"))).isEqualTo(Money.usd("16.99"));
        assertThat(LandedCost.roundUp99(new BigDecimal("16.99"))).isEqualTo(Money.usd("16.99"));
        assertThat(LandedCost.roundUp99(new BigDecimal("16.991"))).isEqualTo(Money.usd("17.99"));
        assertThat(LandedCost.roundUp99(new BigDecimal("17.00"))).isEqualTo(Money.usd("17.99"));
        assertThat(LandedCost.roundUp99(new BigDecimal("0.50"))).isEqualTo(Money.usd("0.99"));
        assertThat(LandedCost.roundDown99(Money.usd("28.00"))).isEqualTo(Money.usd("27.99"));
        assertThat(LandedCost.roundDown99(Money.usd("27.99"))).isEqualTo(Money.usd("27.99"));
        assertThat(LandedCost.roundDown99(Money.usd("0.50"))).isEqualTo(Money.zero());
    }
}
