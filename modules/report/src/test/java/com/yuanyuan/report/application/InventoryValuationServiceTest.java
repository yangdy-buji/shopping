package com.yuanyuan.report.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuanyuan.report.api.InventoryValuationApi.OpeningComponent;
import com.yuanyuan.report.api.InventoryValuationApi.OpeningValuationView;
import com.yuanyuan.report.domain.OpeningValuation;
import com.yuanyuan.report.infrastructure.readonly.InventoryReconQueries;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 期初库存估值试算（变更 iteration-5 #726）：按种类汇总、容差与对账同一公式、一致才可补记、全新库空操作。 */
class InventoryValuationServiceTest {

    final InventoryReconQueries queries = mock(InventoryReconQueries.class);
    final InventoryValuationService service = new InventoryValuationService(queries);

    static BigDecimal d(String v) {
        return new BigDecimal(v);
    }

    @Test
    void componentsAreGroupedByKindAndTheGapMustMatch() {
        when(queries.openingFacts())
                .thenReturn(new InventoryReconQueries.OpeningFacts(
                        Instant.parse("2026-11-04T05:20:16Z"),
                        List.of(
                                new OpeningValuation.Line(1, 1, "ADJUST", 40, d("800"), d("60000.0000")),
                                new OpeningValuation.Line(2, 1, "ADJUST", 26, d("478"), d("40462.0000")),
                                new OpeningValuation.Line(3, 1, "SHIP", 18, d("-24"), d("-1200.0000")),
                                new OpeningValuation.Line(4, 1, "RESTORE_UNCOSTED", 11, d("11"), d("550.0000"))),
                        d("0"),
                        new InventoryReconQueries.Valuation(d("356937.60"), d("456749.60"), 858, d("0"))));

        OpeningValuationView v = service.openingBackfill();

        assertThat(v.components())
                .extracting(OpeningComponent::kind)
                .containsExactly("ADJUST", "RESTORE_UNCOSTED", "SHIP");
        OpeningComponent adjust = v.components().get(0);
        assertThat(adjust.rows()).isEqualTo(66);
        assertThat(adjust.quantity()).isEqualTo("1278.000");
        assertThat(adjust.amount().toPlainString()).isEqualTo("100462.00");
        assertThat(v.computed().toPlainString()).isEqualTo("99812.00");
        assertThat(v.remaining().toPlainString()).isEqualTo("99812.00");
        assertThat(v.currentGap().toPlainString()).isEqualTo("99812.00");
        assertThat(v.tolerance().toPlainString()).isEqualTo("4.29");
        assertThat(v.consistent()).isTrue();
        assertThat(v.applicable()).isTrue();
    }

    @Test
    void freshDatabaseHasNothingToPost() {
        when(queries.openingFacts())
                .thenReturn(new InventoryReconQueries.OpeningFacts(
                        null, List.of(), d("0"), new InventoryReconQueries.Valuation(d("0"), d("0"), 0, d("0"))));

        OpeningValuationView v = service.openingBackfill();

        assertThat(v.ledgerStart()).isNull();
        assertThat(v.components()).isEmpty();
        assertThat(v.remaining().toPlainString()).isEqualTo("0.00");
        assertThat(v.applicable()).isFalse();
    }
}
