package com.yuanyuan.report.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.report.domain.InventoryReconRules.CheckType;
import com.yuanyuan.report.domain.InventoryReconRules.Diff;
import com.yuanyuan.report.domain.InventoryReconRules.Key;
import com.yuanyuan.report.domain.InventoryReconRules.Quantities;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class InventoryReconRulesTest {

    static Quantities q(String a, String l, String c, String d) {
        return new Quantities(new BigDecimal(a), new BigDecimal(l), new BigDecimal(c), new BigDecimal(d));
    }

    @Test
    void consistentFactsHaveNoDiffEvenWithDifferentScales() {
        Key k = new Key(1, 10);
        List<Diff> diffs = InventoryReconRules.compare(
                Map.of(k, q("8.000", "2.000", "3.000", "0.000")),
                Map.of(k, q("8", "2", "3", "0")),
                Map.of(1L, new BigDecimal("2")),
                Map.of(k, new BigDecimal("3.0")));
        assertThat(diffs).isEmpty();
    }

    @Test
    void ledgerLockedAndCommittedDiffsAreReported() {
        Key a = new Key(1, 10);
        Key b = new Key(1, 20);
        Key orphan = new Key(2, 10);
        List<Diff> diffs = InventoryReconRules.compare(
                Map.of(a, q("8", "2", "3", "1"), b, q("5", "1", "0", "0")),
                Map.of(a, q("9", "2", "3", "0"), b, q("5", "1", "0", "0"), orphan, q("1", "0", "0", "0")),
                Map.of(1L, new BigDecimal("2")),
                Map.of(a, new BigDecimal("3"), b, new BigDecimal("1")));
        assertThat(diffs)
                .extracting(
                        d -> d.type() + ":" + d.key().offerId() + ":" + d.key().warehouseId())
                .containsExactly("LEDGER:1:10", "LEDGER:2:10", "LOCKED:1:0", "COMMITTED:1:20");
        Diff ledger = diffs.getFirst();
        assertThat(ledger.detail()).isEqualTo("available,defective");
        assertThat(ledger.expected()).isEqualByComparingTo("9");
        assertThat(ledger.actual()).isEqualByComparingTo("9");
        Diff locked = diffs.get(2);
        assertThat(locked.expected()).isEqualByComparingTo("2");
        assertThat(locked.actual()).isEqualByComparingTo("3");
        Diff committed = diffs.get(3);
        assertThat(committed.expected()).isEqualByComparingTo("1");
        assertThat(committed.actual()).isEqualByComparingTo("0");
    }

    @Test
    void pendingOrdersWithoutLockedStockAreReported() {
        List<Diff> diffs = InventoryReconRules.compare(
                Map.of(), Map.of(), Map.of(7L, BigDecimal.ONE), Map.of(new Key(7, 3), BigDecimal.TEN));
        assertThat(diffs).extracting(Diff::type).containsExactly(CheckType.LOCKED, CheckType.COMMITTED);
    }

    @Test
    void ledgerDiffsConfirmImmediatelyOthersNeedTwoDays() {
        Diff ledger = new Diff(CheckType.LEDGER, new Key(1, 10), BigDecimal.ONE, BigDecimal.ZERO, "available");
        Diff locked = new Diff(CheckType.LOCKED, new Key(1, 0), BigDecimal.ONE, BigDecimal.ZERO, "");
        assertThat(InventoryReconRules.confirmed(ledger, Set.of())).isTrue();
        assertThat(InventoryReconRules.confirmed(locked, Set.of())).isFalse();
        assertThat(InventoryReconRules.confirmed(locked, Set.of("LOCKED:1:0"))).isTrue();
        assertThat(InventoryReconRules.keyOf("COMMITTED", new Key(3, 4))).isEqualTo("COMMITTED:3:4");
    }

    // ---------------------------------------------------------------- 账实核对（变更 iteration-4 #408）

    @Test
    void valuationWithinRoundingToleranceIsNotADiff() {
        BigDecimal tol = InventoryReconRules.valuationTolerance(4, new BigDecimal("30"));
        // 0.005 × 4 + 0.00005 × 30 = 0.0215 → 向上取 2 位 0.03
        assertThat(tol).isEqualByComparingTo("0.03");
        assertThat(InventoryReconRules.valuation(new BigDecimal("120.00"), new BigDecimal("120.0230"), tol))
                .isEmpty();
        assertThat(InventoryReconRules.valuationTolerance(0, BigDecimal.ZERO)).isEqualByComparingTo("0.01");
    }

    @Test
    void valuationBeyondToleranceIsAConfirmOnSecondDayDiff() {
        BigDecimal tol = InventoryReconRules.valuationTolerance(2, BigDecimal.ZERO);
        Diff d = InventoryReconRules.valuation(new BigDecimal("-15.00"), new BigDecimal("60.0000"), tol)
                .orElseThrow();
        assertThat(d.type()).isEqualTo(CheckType.VALUATION);
        assertThat(d.key()).isEqualTo(new Key(0, 0));
        assertThat(d.expected()).isEqualByComparingTo("-15.00");
        assertThat(d.actual()).isEqualByComparingTo("60.00");
        assertThat(d.detail()).isEqualTo("tolerance=0.01");
        // 结算异步记账的在途：连续两个业务日才确认
        assertThat(InventoryReconRules.confirmed(d, Set.of())).isFalse();
        assertThat(InventoryReconRules.confirmed(d, Set.of(InventoryReconRules.keyOf("VALUATION", new Key(0, 0)))))
                .isTrue();
    }
}
