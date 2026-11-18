package com.yuanyuan.supply.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.common.Money;
import com.yuanyuan.supply.domain.SourceRouter.Candidate;
import com.yuanyuan.supply.domain.SourceRouter.DemandLine;
import com.yuanyuan.supply.domain.SourceRouter.Route;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** 货源路由（卡 S3 步骤 5）。 */
class SourceRouterTest {

    static final long WH = 900;
    static final BigDecimal OVERRUN = new BigDecimal("0.05");

    static Candidate c(
            long binding, long supplier, long offer, String variant, int pack, int priority, long wh, String cost) {
        return new Candidate(
                binding, supplier, offer, binding * 10, variant, pack, priority, wh, true, Money.usd(cost));
    }

    @Test
    void picksLowestPriorityAndConvertsPackQty() {
        List<DemandLine> demand = List.of(new DemandLine(1, 100, 2), new DemandLine(2, 200, 1));
        List<Candidate> cs = List.of(
                c(1, 7, 100, "A-1", 3, 20, WH, "2.00"),
                c(2, 7, 100, "A-2", 1, 10, WH, "5.00"),
                c(3, 7, 200, "B-1", 1, 10, WH, "4.10"));
        Route r =
                SourceRouter.route(WH, demand, cs, Set.of(), Set.of(), OVERRUN).orElseThrow();
        assertThat(r.supplierId()).isEqualTo(7);
        assertThat(r.lines()).extracting(l -> l.source().extVariantId()).containsExactly("A-2", "B-1");
        assertThat(r.expectedTotal()).isEqualTo(Money.usd("14.10"));
        // 14.10 × 1.05 = 14.805 → 14.81
        assertThat(r.maxAcceptableTotal()).isEqualTo(Money.usd("14.81"));
    }

    @Test
    void packQtyMultipliesSourceQuantity() {
        Route r = SourceRouter.route(
                        WH,
                        List.of(new DemandLine(1, 100, 2)),
                        List.of(c(1, 7, 100, "A-1", 3, 10, WH, "2.00")),
                        Set.of(),
                        Set.of(),
                        OVERRUN)
                .orElseThrow();
        assertThat(r.lines().getFirst().sourceQty()).isEqualTo(6);
        assertThat(r.expectedTotal()).isEqualTo(Money.usd("12.00"));
    }

    @Test
    void onlySuppliersCoveringAllLinesInTheDeliveryWarehouse() {
        List<DemandLine> demand = List.of(new DemandLine(1, 100, 1), new DemandLine(2, 200, 1));
        List<Candidate> cs = List.of(
                c(1, 7, 100, "A", 1, 1, WH, "1.00"), // 供应商 7 缺 offer 200
                c(2, 8, 100, "B", 1, 50, WH, "1.00"),
                c(3, 8, 200, "C", 1, 50, WH, "1.00"),
                c(4, 9, 100, "D", 1, 1, 901, "1.00"), // 别的仓
                c(5, 9, 200, "E", 1, 1, 901, "1.00"));
        assertThat(SourceRouter.route(WH, demand, cs, Set.of(), Set.of(), OVERRUN))
                .map(Route::supplierId)
                .contains(8L);
    }

    @Test
    void switchingExcludesTriedBindingsAndSuspendedSuppliers() {
        List<DemandLine> demand = List.of(new DemandLine(1, 100, 1));
        List<Candidate> cs = List.of(
                c(1, 7, 100, "A", 1, 1, WH, "1.00"),
                c(2, 7, 100, "B", 1, 2, WH, "1.20"),
                c(3, 8, 100, "C", 1, 3, WH, "1.30"));
        assertThat(SourceRouter.route(WH, demand, cs, Set.of(1L), Set.of(), OVERRUN)
                        .map(r -> r.lines().getFirst().source().extVariantId()))
                .contains("B");
        assertThat(SourceRouter.route(WH, demand, cs, Set.of(1L), Set.of(7L), OVERRUN)
                        .map(r -> r.lines().getFirst().source().extVariantId()))
                .contains("C");
        assertThat(SourceRouter.route(WH, demand, cs, Set.of(1L, 2L, 3L), Set.of(), OVERRUN))
                .isEqualTo(Optional.empty());
    }

    @Test
    void unusableCandidatesAreSkipped() {
        Candidate delisted = new Candidate(1, 7, 100, 10, "A", 1, 1, WH, false, Money.usd("1.00"));
        assertThat(SourceRouter.route(
                        WH, List.of(new DemandLine(1, 100, 1)), List.of(delisted), Set.of(), Set.of(), OVERRUN))
                .isEmpty();
    }

    @Test
    void maxAcceptableRoundsHalfUpAndIgnoresNegativeOverrun() {
        assertThat(SourceRouter.maxAcceptable(Money.usd("10.00"), new BigDecimal("0.055")))
                .isEqualTo(Money.usd("10.55"));
        assertThat(SourceRouter.maxAcceptable(Money.usd("10.00"), new BigDecimal("-1")))
                .isEqualTo(Money.usd("10.00"));
    }
}
