package com.yuanyuan.report.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.report.domain.OpeningValuation.Assessment;
import com.yuanyuan.report.domain.OpeningValuation.Line;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * 期初库存估值补记的判定（UAT E20，变更 iteration-5 #726）。dev 的构成：66 张无凭证的带成本入库 +100,462、12 个无 COGS 凭证的包裹 −1,200、
 * 11 件无成本退货回库按均价 +550，合计 99,812，与当前账实差额一致。
 */
class OpeningValuationTest {

    static BigDecimal d(String v) {
        return new BigDecimal(v);
    }

    static final List<Line> DEV = List.of(
            new Line(1, 1, "ADJUST", 66, d("1500"), d("100462.0000")),
            new Line(2, 1, "SHIP", 18, d("-18"), d("-1200.0000")),
            new Line(3, 1, "RESTORE_UNCOSTED", 11, d("11"), d("550.0000")));

    @Test
    void devGapIsExplainedByMovementsBeforeTheLedgerExisted() {
        Assessment a = OpeningValuation.assess(DEV, d("0"), d("356937.60"), d("456749.60"), d("4.29"));
        assertThat(a.computed()).isEqualByComparingTo("99812.00");
        assertThat(a.remaining()).isEqualByComparingTo("99812.00");
        assertThat(a.currentGap()).isEqualByComparingTo("99812.00");
        assertThat(a.consistent()).isTrue();
        assertThat(a.applicable()).isTrue();
        assertThat(a.byKind()).containsEntry("ADJUST", d("100462.00")).containsEntry("SHIP", d("-1200.00"));
    }

    @Test
    void afterPostingNothingRemains() {
        Assessment a = OpeningValuation.assess(DEV, d("99812.00"), d("456749.60"), d("456749.60"), d("4.29"));
        assertThat(a.remaining()).isEqualByComparingTo("0");
        assertThat(a.currentGap()).isEqualByComparingTo("0");
        assertThat(a.consistent()).isTrue();
        assertThat(a.applicable()).isFalse();
    }

    @Test
    void freshDatabaseIsANoOp() {
        Assessment a = OpeningValuation.assess(List.of(), d("0"), d("1000.00"), d("1000.00"), d("0.01"));
        assertThat(a.computed()).isEqualByComparingTo("0");
        assertThat(a.applicable()).isFalse();
    }

    @Test
    void otherDifferencesBlockTheBackfill() {
        // 估算出的期初与当前差额不一致（还有别的真实差异或在途），不补，避免把真实差异一起抹平
        Assessment a = OpeningValuation.assess(DEV, d("0"), d("356937.60"), d("456849.60"), d("4.29"));
        assertThat(a.consistent()).isFalse();
        assertThat(a.applicable()).isFalse();
    }
}
