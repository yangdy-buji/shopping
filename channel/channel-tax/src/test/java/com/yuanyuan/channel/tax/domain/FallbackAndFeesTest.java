package com.yuanyuan.channel.tax.domain;

import static com.yuanyuan.channel.tax.TaxFixtures.DENVER;
import static com.yuanyuan.channel.tax.TaxFixtures.caGroup;
import static com.yuanyuan.channel.tax.TaxFixtures.line;
import static com.yuanyuan.channel.tax.TaxFixtures.njGroup;
import static com.yuanyuan.channel.tax.TaxFixtures.request;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.channel.tax.api.TaxError;
import com.yuanyuan.channel.tax.api.TaxProvider.GroupTax;
import com.yuanyuan.channel.tax.api.TaxProvider.TaxAddress;
import com.yuanyuan.channel.tax.api.TaxProvider.TaxGroup;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class FallbackAndFeesTest {

    static final FallbackRates RATES = new FallbackRates(
            Map.of(
                    "CO",
                    new BigDecimal("2.90"),
                    "NY",
                    new BigDecimal("4.00"),
                    "OR",
                    BigDecimal.ZERO,
                    "MN",
                    new BigDecimal("6.875")),
            Set.of("NY", "MN"),
            Set.of("txcd_00000000"));
    static final TaxAddress NYC = new TaxAddress("1 Broadway", null, "New York", "ny", "10004", "US");
    static final TaxAddress PORTLAND = new TaxAddress("2 Oak", null, "Portland", "OR", "97201", "US");
    static final TaxAddress GUAM = new TaxAddress("3 Marine", null, "Hagatna", "GU", "96910", "US");
    static final LocalDate DAY = LocalDate.of(2026, 11, 20);

    @Test
    void groupTaxIsRoundedOnceThenAllocated() {
        // CO 2.9%：74.28 + 27.86 = 102.14 → 2.96206 → 2.96；按 74.28 : 27.86 分摊 2.1541 / 0.8079 → 2.15 / 0.81
        GroupTax gt = FallbackTaxCalculator.quote(DENVER, caGroup(), RATES);
        assertThat(gt.estimated()).isTrue();
        assertThat(gt.calculationId()).isNull();
        assertThat(gt.taxByLine())
                .containsExactly(Map.entry("A", Money.usd("2.15")), Map.entry("B", Money.usd("0.81")));
        // CO 运费不随商品计税
        assertThat(gt.freightTax()).isEqualTo(Money.zero());
    }

    @Test
    void fallbackTaxFollowsTheRequestCurrency() {
        // 中国站设计 §5.1 第 4 条（cn-#1）：按请求币种算，不取站点币种
        java.util.Currency cny = java.util.Currency.getInstance("CNY");
        TaxGroup group = new TaxGroup(
                "g",
                null,
                List.of(new com.yuanyuan.channel.tax.api.TaxProvider.TaxLine(
                        "X", com.yuanyuan.common.Quantity.of(1), Money.of("100.00", cny), null, null)),
                Money.of("10.00", cny));
        GroupTax gt = FallbackTaxCalculator.quote(NYC, group, RATES);
        assertThat(gt.taxByLine()).containsExactly(Map.entry("X", Money.of("4.00", cny)));
        assertThat(gt.freightTax()).isEqualTo(Money.of("0.40", cny));
        TaxGroup empty = new TaxGroup("e", null, List.of(), null);
        assertThat(FallbackTaxCalculator.quote(NYC, empty, RATES).freightTax().currency())
                .isEqualTo(com.yuanyuan.common.site.SiteContext.currency());
    }

    @Test
    void freightTaxableStateAndLowercaseState() {
        GroupTax gt = FallbackTaxCalculator.quote(NYC, caGroup(), RATES);
        assertThat(gt.freightTax()).isEqualTo(Money.usd("0.26")); // 6.50 × 4%
        assertThat(gt.taxByLine().values().stream().reduce(Money.zero(), Money::plus))
                .isEqualTo(Money.usd("4.09"));
    }

    @Test
    void exemptStateNontaxableCodeAndMissingState() {
        GroupTax or = FallbackTaxCalculator.quote(PORTLAND, caGroup(), RATES);
        assertThat(or.taxByLine().values()).allMatch(Money::isZero);
        assertThat(or.freightTax()).isEqualTo(Money.zero());

        TaxGroup nontaxable = new TaxGroup(
                "g",
                null,
                List.of(new com.yuanyuan.channel.tax.api.TaxProvider.TaxLine(
                        "X", com.yuanyuan.common.Quantity.of(1), Money.usd("10"), null, "txcd_00000000")),
                null);
        assertThat(FallbackTaxCalculator.quote(NYC, nontaxable, RATES).taxByLine())
                .containsExactly(Map.entry("X", Money.zero()));
        // 赠品：原价与 100% 折扣，应税基数为 0；折扣超过原价按 0
        TaxGroup gift = new TaxGroup(
                "g", null, List.of(line("G", 1, "5.00", "5.00"), line("H", 1, "1.00", "2.00")), Money.zero());
        assertThat(FallbackTaxCalculator.quote(NYC, gift, RATES).taxByLine().values())
                .allMatch(Money::isZero);

        assertThatThrownBy(() -> FallbackTaxCalculator.quote(GUAM, caGroup(), RATES))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.code()).isEqualTo(TaxError.CHANNEL_TAX_UNAVAILABLE.code()));
        assertThat(RATES.rate(null)).isEmpty();
        assertThat(RATES.freightTaxable(null)).isFalse();
        assertThat(FallbackRates.empty().rate("CA")).isEmpty();
    }

    static RegulatoryFeeRule co(RegulatoryFeeRule.Scope scope, String min) {
        return new RegulatoryFeeRule(
                "CO_RETAIL_DELIVERY_FEE",
                "CO",
                Money.usd("0.29"),
                scope,
                Money.usd(min),
                LocalDate.of(2025, 7, 1),
                null);
    }

    @Test
    void orderScopeFeeLandsOnFirstQualifyingGroup() {
        Map<String, Map<String, Money>> fees = RegulatoryFees.compute(
                request(DENVER, caGroup(), njGroup()), List.of(co(RegulatoryFeeRule.Scope.ORDER, "0.01")), RATES, DAY);
        assertThat(fees).containsOnlyKeys("1-CA");
        assertThat(fees.get("1-CA")).containsExactly(Map.entry("CO_RETAIL_DELIVERY_FEE", Money.usd("0.29")));
    }

    @Test
    void shipmentScopeThresholdsEffectiveDatesAndNonPhysical() {
        // SHIPMENT：每个子单各收一次；门槛按子单应税金额（CA 102.14、NJ 92.85）
        Map<String, Map<String, Money>> each = RegulatoryFees.compute(
                request(DENVER, caGroup(), njGroup()),
                List.of(co(RegulatoryFeeRule.Scope.SHIPMENT, "100")),
                RATES,
                DAY);
        assertThat(each).containsOnlyKeys("1-CA");
        // ORDER 门槛按父单合计
        RegulatoryFeeRule mn = new RegulatoryFeeRule(
                "MN_RETAIL_DELIVERY_FEE",
                "MN",
                Money.usd("0.50"),
                RegulatoryFeeRule.Scope.ORDER,
                Money.usd("190"),
                null,
                null);
        TaxAddress minneapolis = new TaxAddress("1 Main", null, "Minneapolis", "MN", "55401", "US");
        assertThat(RegulatoryFees.compute(request(minneapolis, caGroup(), njGroup()), List.of(mn), RATES, DAY))
                .containsOnlyKeys("1-CA");
        assertThat(RegulatoryFees.compute(request(minneapolis, caGroup()), List.of(mn), RATES, DAY))
                .isEmpty();
        // 未生效 / 已失效 / 其他州 / 无地址
        RegulatoryFeeRule expired = new RegulatoryFeeRule(
                "CO_RETAIL_DELIVERY_FEE",
                "CO",
                Money.usd("0.27"),
                RegulatoryFeeRule.Scope.ORDER,
                Money.zero(),
                LocalDate.of(2022, 7, 1),
                LocalDate.of(2025, 7, 1));
        RegulatoryFeeRule future = new RegulatoryFeeRule(
                "CO_RETAIL_DELIVERY_FEE",
                "CO",
                Money.usd("0.30"),
                RegulatoryFeeRule.Scope.ORDER,
                Money.zero(),
                LocalDate.of(2027, 7, 1),
                null);
        assertThat(RegulatoryFees.compute(request(DENVER, caGroup()), List.of(expired, future), RATES, DAY))
                .isEmpty();
        assertThat(RegulatoryFees.compute(
                        request(NYC, caGroup()), List.of(co(RegulatoryFeeRule.Scope.ORDER, "0")), RATES, DAY))
                .isEmpty();
        assertThat(RegulatoryFees.compute(
                        new com.yuanyuan.channel.tax.api.TaxProvider.TaxRequest(
                                "CONFIRM", "USD", null, List.of(caGroup())),
                        List.of(co(RegulatoryFeeRule.Scope.ORDER, "0")),
                        RATES,
                        DAY))
                .isEmpty();
        // 非实物分组（无发货地）与无应税商品不收
        TaxGroup digital = new TaxGroup("v", null, List.of(line("V", 1, "20.00", null)), null);
        TaxGroup giftOnly = new TaxGroup("g", TaxFixturesHolder.WAREHOUSE, List.of(line("G", 1, "5.00", "5.00")), null);
        assertThat(RegulatoryFees.compute(
                        request(DENVER, digital, giftOnly),
                        List.of(co(RegulatoryFeeRule.Scope.ORDER, "0.01")),
                        RATES,
                        DAY))
                .isEmpty();
    }

    /** 避免与静态导入重名。 */
    static final class TaxFixturesHolder {
        static final TaxAddress WAREHOUSE = com.yuanyuan.channel.tax.TaxFixtures.CA_WAREHOUSE;
    }
}
