package com.yuanyuan.trade.application.pricing;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.channel.tax.api.TaxProvider;
import com.yuanyuan.common.Money;
import com.yuanyuan.pricing.core.TaxResult;
import java.math.BigDecimal;
import java.util.Currency;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** 价内含税（中国站 cn-#37）：渠道结果的价内税额与税率带进计价视图，应付税仍为 0、不是估算；旧快照（没有价内税字段）照常读出。 */
class TaxStepInclusiveTest {

    static final Currency CNY = Currency.getInstance("CNY");

    @Test
    void inclusiveSplitIsCarriedIntoTheTaxResult() {
        TaxProvider.GroupTax g = new TaxProvider.GroupTax(
                "G1",
                null,
                Map.of("L1", Money.zero(CNY), "L2", Money.zero(CNY)),
                Money.zero(CNY),
                Map.of(),
                false,
                null,
                new TaxProvider.Inclusive(
                        Map.of("L1", Money.of("26.00", CNY), "L2", Money.of("0", CNY)),
                        Map.of("L1", new BigDecimal("0.13"), "L2", new BigDecimal("0.13")),
                        Money.of("0.83", CNY),
                        new BigDecimal("0.09")));
        TaxResult r = TaxStep.map(new TaxProvider.TaxQuote(List.of(g), false, "CN_INCLUSIVE"));

        assertThat(r.estimated()).isFalse();
        assertThat(r.taxByLine().values()).allMatch(Money::isZero);
        assertThat(r.includedByLine())
                .containsEntry("L1", new TaxResult.IncludedTax(Money.of("26.00", CNY), new BigDecimal("0.13")))
                .containsEntry("L2", new TaxResult.IncludedTax(Money.of("0", CNY), new BigDecimal("0.13")));
        TaxResult.GroupTax group = r.groups().getFirst();
        assertThat(group.calculationId()).isNull();
        assertThat(group.freightTax().isZero()).isTrue();
        assertThat(group.includedFreight())
                .isEqualTo(new TaxResult.IncludedTax(Money.of("0.83", CNY), new BigDecimal("0.09")));
    }

    @Test
    void exclusiveQuoteHasNoIncludedTax() {
        TaxProvider.GroupTax g = new TaxProvider.GroupTax(
                "G1", "taxcalc_1", Map.of("L1", Money.usd("1.00")), Money.usd("0"), Map.of(), false, null);
        TaxResult r = TaxStep.map(new TaxProvider.TaxQuote(List.of(g), false, "STRIPE_TAX"));
        assertThat(r.includedByLine()).isEmpty();
        assertThat(r.groups().getFirst().includedFreight()).isNull();
    }

    @Test
    void snapshotWithoutIncludedFieldsStillReads() {
        JsonMapper json = com.yuanyuan.trade.infrastructure.TradeJson.MAPPER;
        String old = "{\"taxByLine\":{},\"groups\":[{\"groupKey\":\"G1\",\"calculationId\":null,"
                + "\"freightTax\":{\"amount\":0,\"currency\":\"USD\"},\"regulatoryFees\":{},\"estimated\":true}],"
                + "\"estimated\":true}";
        TaxResult r = json.readValue(old, TaxResult.class);
        assertThat(r.includedByLine()).isEmpty();
        assertThat(r.groups().getFirst().includedFreight()).isNull();
        assertThat(json.readValue(json.writeValueAsString(r), TaxResult.class)).isEqualTo(r);
    }
}
