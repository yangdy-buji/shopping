package com.yuanyuan.settlement.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.events.fulfillment.PackageLineBrief;
import com.yuanyuan.events.fulfillment.PackageShipped;
import com.yuanyuan.events.inventory.ReturnRestocked;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 自营 COGS 记账规则（检查表 D3；变更 iteration-4 #400）。 */
class CogsPostingRulesTest {

    static PackageShipped shipped(long sellerId, List<PackageLineBrief> lines) {
        return new PackageShipped(
                "e-ship",
                "PK1",
                Instant.EPOCH,
                "S1",
                "P1",
                42L,
                sellerId,
                "D1",
                "PK1",
                "USPS",
                "GROUND",
                "9400",
                null,
                null,
                null,
                Instant.EPOCH,
                lines,
                "self.vsmall.2c");
    }

    static PackageLineBrief line(long itemId, int qty, String unit, String cost) {
        return new PackageLineBrief(
                itemId,
                7L,
                8L,
                "Kettle",
                Quantity.of(qty),
                unit == null ? null : new BigDecimal(unit),
                cost == null ? null : Money.usd(cost));
    }

    static ReturnRestocked restocked(long sellerId, boolean resellable, String cost) {
        return new ReturnRestocked(
                "e-ret",
                "AS1",
                Instant.EPOCH,
                "AS1",
                "S1",
                sellerId,
                11L,
                7L,
                3L,
                BigDecimal.ONE,
                cost == null ? null : new BigDecimal(cost),
                cost == null ? null : Money.usd(cost),
                resellable,
                ReturnRestocked.COST_STOCK,
                "self.vsmall.2c");
    }

    @Test
    void shipmentDebitsCogsAndCreditsInventoryForLinesWithCost() {
        Journal j = InventoryPostingRules.forShipmentCost(
                shipped(1L, List.of(line(11L, 2, "15.1250", "30.25"), line(12L, 1, null, null))));
        assertThat(j.bizType()).isEqualTo("COGS");
        assertThat(j.bizNo()).isEqualTo("PK1");
        assertThat(j.sourceEventId()).isEqualTo("e-ship");
        assertThat(RevenuePostingRulesTest.amount(j, "SELF_COGS", "D")).isEqualTo(Money.usd("30.25"));
        assertThat(RevenuePostingRulesTest.amount(j, "INVENTORY_ASSET", "C")).isEqualTo(Money.usd("30.25"));
    }

    @Test
    void shipmentWithoutAnyCostOrOldEventOrNonSelfPostsNothing() {
        assertThat(InventoryPostingRules.forShipmentCost(shipped(1L, List.of(line(12L, 1, null, null)))))
                .isNull();
        assertThat(InventoryPostingRules.forShipmentCost(
                        shipped(1L, List.of(new PackageLineBrief(1, 2, 3, "Old", Quantity.of(1))))))
                .isNull();
        assertThat(InventoryPostingRules.forShipmentCost(shipped(1L, null))).isNull();
        assertThat(InventoryPostingRules.forShipmentCost(shipped(9L, List.of(line(11L, 1, "15", "15.00")))))
                .isNull();
    }

    @Test
    void resellableReturnReversesCogsAtOriginalCost() {
        Journal j = InventoryPostingRules.forReturnRestocked(restocked(1L, true, "15.00"));
        assertThat(j.bizType()).isEqualTo("COGS");
        assertThat(j.bizNo()).isEqualTo("AS1");
        assertThat(RevenuePostingRulesTest.amount(j, "INVENTORY_ASSET", "D")).isEqualTo(Money.usd("15.00"));
        assertThat(RevenuePostingRulesTest.amount(j, "SELF_COGS", "C")).isEqualTo(Money.usd("15.00"));
    }

    @Test
    void defectiveOrCostlessOrNonSelfReturnPostsNothing() {
        assertThat(InventoryPostingRules.forReturnRestocked(restocked(1L, false, "15.00")))
                .isNull();
        assertThat(InventoryPostingRules.forReturnRestocked(restocked(1L, true, null)))
                .isNull();
        assertThat(InventoryPostingRules.forReturnRestocked(restocked(9L, true, "15.00")))
                .isNull();
    }

    /** 直发退货（平台 SPI S11）：已确认过直发成本的冲 DROPSHIP_COGS；没有确认过的贷盘盈盘亏；残次、无成本不出凭证。 */
    @Test
    void dropshipReturnCreditsDropshipCogsOnlyWhenItWasBooked() {
        Journal booked = InventoryPostingRules.forDropshipReturnRestocked(restocked(1L, true, "9.00"), true);
        assertThat(booked.bizType()).isEqualTo("COGS");
        assertThat(booked.bizNo()).isEqualTo("AS1");
        assertThat(RevenuePostingRulesTest.amount(booked, "INVENTORY_ASSET", "D"))
                .isEqualTo(Money.usd("9.00"));
        assertThat(RevenuePostingRulesTest.amount(booked, "DROPSHIP_COGS", "C")).isEqualTo(Money.usd("9.00"));

        Journal unbooked = InventoryPostingRules.forDropshipReturnRestocked(restocked(1L, true, "9.00"), false);
        assertThat(RevenuePostingRulesTest.amount(unbooked, "INVENTORY_GAIN_LOSS", "C"))
                .isEqualTo(Money.usd("9.00"));

        assertThat(InventoryPostingRules.forDropshipReturnRestocked(restocked(1L, false, "9.00"), true))
                .isNull();
        assertThat(InventoryPostingRules.forDropshipReturnRestocked(restocked(1L, true, null), true))
                .isNull();
    }

    /** 旧登记事件没有 costSource：按自有库存成本冲 SELF_COGS。 */
    @Test
    void restockedEventWithoutCostSourceIsStockCost() {
        ReturnRestocked e = new ReturnRestocked(
                "e", "AS1", Instant.EPOCH, "AS1", "S1", 1L, 11L, 7L, 3L, BigDecimal.ONE, null, null, true, null, null);
        assertThat(e.costSource()).isEqualTo(ReturnRestocked.COST_STOCK);
        assertThat(e.bizCode()).isEmpty();
    }
}
