package com.yuanyuan.report.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.report.api.TaxNexusApi.TaxNexusRow;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class TaxNexusTest {

    private static final LocalDate TODAY = LocalDate.of(2027, 6, 1);
    private static final TaxNexus.Thresholds T = new TaxNexus.Thresholds(
            new BigDecimal("100000"),
            200,
            new BigDecimal("0.8"),
            Map.of("CA", new TaxNexus.Threshold(new BigDecimal("500000"), null)));

    private static TaxNexus.StateTotal total(String state, String sales, int orders) {
        return new TaxNexus.StateTotal(state, new BigDecimal(sales), orders);
    }

    private static TaxNexusRow only(List<TaxNexusRow> rows) {
        assertThat(rows).hasSize(1);
        return rows.get(0);
    }

    @Test
    void salesOrOrdersReachingTheThresholdIsExceeded() {
        assertThat(only(TaxNexus.evaluate(List.of(total("NJ", "100000", 1)), T, Map.of(), TODAY))
                        .status())
                .isEqualTo("EXCEEDED");
        assertThat(only(TaxNexus.evaluate(List.of(total("NJ", "10", 200)), T, Map.of(), TODAY))
                        .status())
                .isEqualTo("EXCEEDED");
    }

    @Test
    void nearRatioAndBelow() {
        assertThat(only(TaxNexus.evaluate(List.of(total("NJ", "80000", 1)), T, Map.of(), TODAY))
                        .status())
                .isEqualTo("NEAR");
        assertThat(only(TaxNexus.evaluate(List.of(total("NJ", "79999.99", 159)), T, Map.of(), TODAY))
                        .status())
                .isEqualTo("OK");
    }

    @Test
    void stateOverrideWithoutOrderCountHasNoOrderStandard() {
        TaxNexusRow ca = only(TaxNexus.evaluate(List.of(total("CA", "100000", 5000)), T, Map.of(), TODAY));
        assertThat(ca.status()).isEqualTo("OK");
        assertThat(ca.ordersThreshold()).isNull();
    }

    @Test
    void registeredOnlyCountsOnceEffective() {
        assertThat(only(TaxNexus.evaluate(List.of(total("NJ", "1", 1)), T, Map.of("NJ", TODAY), TODAY))
                        .registered())
                .isTrue();
        TaxNexusRow future =
                only(TaxNexus.evaluate(List.of(total("NJ", "1", 1)), T, Map.of("NJ", TODAY.plusDays(1)), TODAY));
        assertThat(future.registered()).isFalse();
        assertThat(future.registeredFrom()).isEqualTo(TODAY.plusDays(1));
    }

    @Test
    void highestRatioFirst() {
        List<TaxNexusRow> rows =
                TaxNexus.evaluate(List.of(total("AA", "10", 1), total("BB", "90000", 1)), T, Map.of(), TODAY);
        assertThat(rows).extracting(TaxNexusRow::state).containsExactly("BB", "AA");
    }
}
