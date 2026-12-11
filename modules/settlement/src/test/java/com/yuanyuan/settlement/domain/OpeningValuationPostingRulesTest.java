package com.yuanyuan.settlement.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.common.Money;
import java.math.BigDecimal;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/** 期初库存估值补记（UAT E20，变更 iteration-5 #726）：固定来源键只能记一次，正数借 INVENTORY_ASSET、负数贷，对方 OPENING_BALANCE_EQUITY。 */
class OpeningValuationPostingRulesTest {

    static final Instant AT = Instant.parse("2026-11-12T18:00:00Z");

    @Test
    void positiveGapDebitsInventoryAgainstOpeningEquity() {
        Journal j = InventoryPostingRules.forOpeningValuation(Money.usd("99812.00"), AT);
        assertThat(j.bizType()).isEqualTo(PostingRules.INVENTORY);
        assertThat(j.bizNo()).isEqualTo(InventoryPostingRules.OPENING_VALUATION_BIZ_NO);
        assertThat(j.sourceEventId()).isEqualTo(InventoryPostingRules.OPENING_VALUATION_SOURCE);
        assertThat(j.occurredAt()).isEqualTo(AT);
        assertThat(InventoryPostingRulesTest.posting(j, PostingRules.INVENTORY_ASSET, "D"))
                .isEqualByComparingTo("99812.00");
        assertThat(InventoryPostingRulesTest.posting(j, PostingRules.OPENING_BALANCE_EQUITY, "C"))
                .isEqualByComparingTo("99812.00");
    }

    @Test
    void negativeGapCreditsInventory() {
        Journal j = InventoryPostingRules.forOpeningValuation(Money.usd("-12.34"), AT);
        assertThat(InventoryPostingRulesTest.posting(j, PostingRules.INVENTORY_ASSET, "C"))
                .isEqualByComparingTo("12.34");
        assertThat(InventoryPostingRulesTest.posting(j, PostingRules.OPENING_BALANCE_EQUITY, "D"))
                .isEqualByComparingTo("12.34");
    }

    @Test
    void zeroGapHasNoJournal() {
        assertThat(InventoryPostingRules.forOpeningValuation(Money.usd("0.00"), AT))
                .isNull();
        assertThat(InventoryPostingRules.forOpeningValuation(null, AT)).isNull();
        assertThat(BigDecimal.ZERO).isZero();
    }
}
