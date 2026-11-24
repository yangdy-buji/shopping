package com.yuanyuan.supply.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.common.Money;
import com.yuanyuan.spi.supply.CostBreakdown;
import com.yuanyuan.spi.supply.LineCost;
import com.yuanyuan.supply.infrastructure.PurchaseOrderRepository.LineRow;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 实付按行分摊、退避与库存同步请求号。 */
class PurchaseOrderWriterTest {

    static LineRow line(long id, String lineNo, int orderQty, int qty, String unit) {
        return new LineRow(
                id,
                7,
                1,
                lineNo,
                Long.parseLong(lineNo),
                100 + id,
                1,
                1,
                "V" + id,
                orderQty,
                qty,
                new BigDecimal(unit),
                null,
                "USD");
    }

    @Test
    void allocatesLineCostsAndShippingSoThatTheSumEqualsTheTotal() {
        List<LineRow> lines = List.of(line(1, "11", 1, 1, "3.00"), line(2, "12", 2, 2, "1.00"));
        CostBreakdown cost = new CostBreakdown(
                Money.usd("5.00"),
                Money.usd("1.00"),
                null,
                null,
                List.of(
                        new LineCost("11", "V1", 1, Money.usd("3.00")),
                        new LineCost("12", "V2", 2, Money.usd("1.00"))));
        Map<Long, Money> out = PurchaseOrderWriter.allocate(lines, cost);
        assertThat(out.get(1L)).isEqualTo(Money.usd("3.60"));
        assertThat(out.get(2L)).isEqualTo(Money.usd("2.40"));
        assertThat(out.get(1L).plus(out.get(2L))).isEqualTo(cost.total());
    }

    @Test
    void withoutLineCostsUsesExpectedCostsAndLastLineTakesTheRemainder() {
        List<LineRow> lines =
                List.of(line(1, "11", 1, 1, "1.00"), line(2, "12", 1, 1, "1.00"), line(3, "13", 1, 1, "1.00"));
        Map<Long, Money> out = PurchaseOrderWriter.allocate(lines, CostBreakdown.totalOnly(Money.usd("10.00")));
        assertThat(out.get(1L)).isEqualTo(Money.usd("3.33"));
        assertThat(out.get(2L)).isEqualTo(Money.usd("3.33"));
        assertThat(out.get(3L)).isEqualTo(Money.usd("3.34"));
    }

    @Test
    void backoffDoublesUpToTheCap() {
        Duration max = Duration.ofHours(1);
        assertThat(PurchaseOrderSubmitter.backoffFor(0, max)).isEqualTo(Duration.ofSeconds(30));
        assertThat(PurchaseOrderSubmitter.backoffFor(3, max)).isEqualTo(Duration.ofMinutes(4));
        assertThat(PurchaseOrderSubmitter.backoffFor(10, max)).isEqualTo(max);
        assertThat(PurchaseOrderSubmitter.backoffFor(99, max)).isEqualTo(max);
    }

    @Test
    void stockSyncRequestIdIsStableAndShort() {
        String a = StockSyncer.requestId("msg-1", 5, 9);
        assertThat(a)
                .isEqualTo(StockSyncer.requestId("msg-1", 5, 9))
                .startsWith("sup-")
                .hasSize(44);
        assertThat(a).isNotEqualTo(StockSyncer.requestId("msg-1", 5, 10));
    }

    /** 每件货款（直发退货计价，S11）：不含运费；只录总额且预期货款高于实付时以实付为上限；除不尽向下取。 */
    @Test
    void goodsUnitCostExcludesFreightAndNeverExceedsThePaidLine() {
        List<LineRow> lines = List.of(line(1, "11", 1, 1, "3.00"), line(2, "12", 2, 2, "1.00"));
        CostBreakdown cost = new CostBreakdown(
                Money.usd("5.00"),
                Money.usd("1.00"),
                null,
                null,
                List.of(
                        new LineCost("11", "V1", 1, Money.usd("3.00")),
                        new LineCost("12", "V2", 2, Money.usd("1.00"))));
        Map<Long, Money> goods = PurchaseOrderWriter.goodsTotals(lines, cost);
        Map<Long, Money> paid = PurchaseOrderWriter.allocate(lines, cost);
        assertThat(PurchaseOrderWriter.goodsUnitCost(goods.get(1L), paid.get(1L), 1))
                .isEqualTo(Money.usd("3.00"));
        assertThat(PurchaseOrderWriter.goodsUnitCost(goods.get(2L), paid.get(2L), 2))
                .isEqualTo(Money.usd("1.00"));
        assertThat(PurchaseOrderWriter.goodsUnitCost(Money.usd("12.00"), Money.usd("10.00"), 1))
                .isEqualTo(Money.usd("10.00"));
        assertThat(PurchaseOrderWriter.goodsUnitCost(Money.usd("10.00"), Money.usd("11.00"), 3))
                .isEqualTo(Money.usd("3.33"));
    }
}
