package com.yuanyuan.inventory.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.common.Money;
import com.yuanyuan.events.supply.SupplierCostIncurred;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 直发采购货款单价按订单行合并（平台 SPI S11）。 */
class DropshipCostListenerTest {

    static SupplierCostIncurred event(SupplierCostIncurred.Line... lines) {
        return new SupplierCostIncurred(
                "e",
                "PO1",
                Instant.EPOCH,
                "PO1",
                "DL1",
                "S1",
                1L,
                2L,
                Money.usd("20.00"),
                List.of(lines),
                "PREPAID_WALLET",
                "dropship.self.vsmall.2c");
    }

    @Test
    void usesGoodsCostWeightedByQuantityAndFallsBackToPaidCostForOldEvents() {
        Map<Long, DropshipCostListener.Cost> m = DropshipCostListener.byItem(event(
                new SupplierCostIncurred.Line(11L, 7L, 1, Money.usd("5.00"), Money.usd("4.00")),
                new SupplierCostIncurred.Line(11L, 7L, 3, Money.usd("5.00"), Money.usd("2.00")),
                new SupplierCostIncurred.Line(12L, 8L, 2, Money.usd("6.00"), null),
                new SupplierCostIncurred.Line(13L, 9L, 0, Money.usd("6.00"), Money.usd("6.00"))));
        assertThat(m.keySet()).containsExactly(11L, 12L);
        assertThat(m.get(11L).quantity()).isEqualByComparingTo("4");
        assertThat(m.get(11L).amount()).isEqualByComparingTo("10.00");
        assertThat(m.get(12L).amount()).isEqualByComparingTo("12.00");
    }
}
