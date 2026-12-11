package com.yuanyuan.settlement.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.common.Money;
import com.yuanyuan.events.inventory.StockValueChanged;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 库存价值变动记账（永续盘存，变更 iteration-4 #403–#406）。 */
class InventoryPostingRulesTest {

    static StockValueChanged.Line line(String reason, String qty, String unit, String amount) {
        return new StockValueChanged.Line(7L, 1L, reason, new BigDecimal(qty), new BigDecimal(unit), Money.usd(amount));
    }

    static StockValueChanged event(long sellerId, String source, List<StockValueChanged.Line> lines) {
        return new StockValueChanged("e1", "ADJ1", Instant.EPOCH, sellerId, source, lines, null);
    }

    static BigDecimal posting(Journal j, String account, String direction) {
        return j.postings().stream()
                .filter(p -> p.accountCode().equals(account) && p.direction().equals(direction))
                .map(p -> p.amount().amount())
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    @Test
    void purchaseDebitsInventoryAndCreditsPurchasePayable() {
        Journal j = InventoryPostingRules.forStockValue(event(
                1,
                "INBOUND",
                List.of(
                        line(StockValueChanged.PURCHASE, "10", "5.0000", "50.00"),
                        line(StockValueChanged.COST_ADOPTION, "3", "5.0000", "15.00"))));
        assertThat(j.bizType()).isEqualTo("INVENTORY");
        assertThat(j.bizNo()).isEqualTo("ADJ1");
        assertThat(j.sourceEventId()).isEqualTo("e1");
        assertThat(posting(j, "INVENTORY_ASSET", "D")).isEqualByComparingTo("65.00");
        assertThat(posting(j, "PURCHASE_PAYABLE", "C")).isEqualByComparingTo("50.00");
        // 首次定价补记：非期初时对方为存货盘盈盘亏
        assertThat(posting(j, "INVENTORY_GAIN_LOSS", "C")).isEqualByComparingTo("15.00");
    }

    @Test
    void openingCreditsOpeningBalanceEquityIncludingAdoption() {
        Journal j = InventoryPostingRules.forStockValue(event(
                1,
                "OPENING",
                List.of(
                        line(StockValueChanged.OPENING, "4", "2.5000", "10.00"),
                        line(StockValueChanged.COST_ADOPTION, "2", "2.5000", "5.00"))));
        assertThat(posting(j, "INVENTORY_ASSET", "D")).isEqualByComparingTo("15.00");
        assertThat(posting(j, "OPENING_BALANCE_EQUITY", "C")).isEqualByComparingTo("15.00");
    }

    @Test
    void stocktakeGainAndLossAreBookedGrossAndDamageIsALoss() {
        Journal j = InventoryPostingRules.forStockValue(event(
                1,
                "STOCKTAKE",
                List.of(
                        line(StockValueChanged.COUNT, "2", "6.0000", "12.00"),
                        line(StockValueChanged.COUNT, "-1", "3.0000", "-3.00"))));
        assertThat(posting(j, "INVENTORY_ASSET", "D")).isEqualByComparingTo("12.00");
        assertThat(posting(j, "INVENTORY_GAIN_LOSS", "C")).isEqualByComparingTo("12.00");
        assertThat(posting(j, "INVENTORY_GAIN_LOSS", "D")).isEqualByComparingTo("3.00");
        assertThat(posting(j, "INVENTORY_ASSET", "C")).isEqualByComparingTo("3.00");

        Journal damage = InventoryPostingRules.forStockValue(
                event(1, "DAMAGE", List.of(line(StockValueChanged.DAMAGE, "-2", "6.0000", "-12.00"))));
        assertThat(posting(damage, "INVENTORY_GAIN_LOSS", "D")).isEqualByComparingTo("12.00");
        assertThat(posting(damage, "INVENTORY_ASSET", "C")).isEqualByComparingTo("12.00");
    }

    @Test
    void nonSelfSellerOrZeroLinesPostNothing() {
        assertThat(InventoryPostingRules.forStockValue(
                        event(2, "INBOUND", List.of(line(StockValueChanged.PURCHASE, "1", "1", "1.00")))))
                .isNull();
        assertThat(InventoryPostingRules.forStockValue(
                        event(1, "ADJUST", List.of(line(StockValueChanged.COUNT, "1", "0", "0.00")))))
                .isNull();
        assertThat(InventoryPostingRules.forStockValue(event(1, "ADJUST", List.of())))
                .isNull();
    }
}
