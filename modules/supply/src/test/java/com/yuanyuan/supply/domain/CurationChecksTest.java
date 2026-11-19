package com.yuanyuan.supply.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.supply.domain.CurationChecks.Check;
import com.yuanyuan.supply.domain.CurationChecks.Input;
import com.yuanyuan.supply.domain.CurationChecks.Variant;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class CurationChecksTest {

    private static final Variant GOOD = new Variant("V1", 450, "200x150x80", new BigDecimal("7.80"), 40L);

    private static Map<String, String> results(List<Check> checks) {
        return checks.stream().collect(Collectors.toMap(Check::code, Check::result));
    }

    @Test
    void cleanCandidatePassesEverything() {
        List<Check> checks = CurationChecks.run(new Input("Ceramic mug", false, Map.of(), List.of(GOOD), 3, 5, 10));
        assertThat(results(checks))
                .containsExactlyInAnyOrderEntriesOf(Map.of(
                        "CATEGORY", "PASS",
                        "BRAND", "PASS",
                        "WEIGHT_DIMENSIONS", "PASS",
                        "STOCK", "PASS",
                        "LEAD_TIME", "PASS",
                        "FEED", "PASS"));
        assertThat(CurationChecks.overall(checks)).isEqualTo("PASS");
    }

    @Test
    void blockedCategoryMissingDimensionsLowStockSlowShippingAndNoCostFail() {
        Variant bad = new Variant("V2", null, "", null, 3L);
        List<Check> checks = CurationChecks.run(new Input("", true, Map.of(), List.of(GOOD, bad), 9, 5, 10));
        assertThat(results(checks))
                .containsEntry("CATEGORY", "FAIL")
                .containsEntry("WEIGHT_DIMENSIONS", "FAIL")
                .containsEntry("STOCK", "FAIL")
                .containsEntry("LEAD_TIME", "FAIL")
                .containsEntry("FEED", "FAIL");
        assertThat(checks.stream()
                        .filter(c -> c.code().equals("STOCK"))
                        .findFirst()
                        .orElseThrow()
                        .detail())
                .isEqualTo("below 10: V2");
        assertThat(CurationChecks.overall(checks)).isEqualTo("FAIL");
    }

    @Test
    void unmappedCategoryThirdPartyBrandAndNoStockDataOnlyWarn() {
        Variant noStock = new Variant("V1", 450, "200x150x80", new BigDecimal("7.80"), null);
        List<Check> checks =
                CurationChecks.run(new Input("Mug", null, Map.of("Brand", "Acme"), List.of(noStock), 3, 5, 10));
        assertThat(results(checks))
                .containsEntry("CATEGORY", "WARN")
                .containsEntry("BRAND", "WARN")
                .containsEntry("STOCK", "WARN");
        assertThat(CurationChecks.overall(checks)).isEqualTo("WARN");
    }

    @Test
    void genericBrandIsNotAThirdPartyBrand() {
        List<Check> checks =
                CurationChecks.run(new Input("Mug", false, Map.of("brand", "Generic"), List.of(GOOD), 3, 5, 10));
        assertThat(results(checks)).containsEntry("BRAND", "PASS");
    }
}
