package com.yuanyuan.product.domain.offer;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.config.api.ExtDefinitionView;
import com.yuanyuan.product.api.Compliance;
import com.yuanyuan.product.api.EntityTagApi.TagRuleCondition;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class TagMaterializerTest {

    static final Instant NOW = Instant.parse("2026-11-04T00:00:00Z");

    static ExtDefinitionView def(String code, Map<String, Boolean> caps, String status) {
        return new ExtDefinitionView(
                code,
                "PLATFORM",
                0,
                "TAG",
                "BOOL",
                List.of(),
                Set.of("OFFER"),
                Set.of("OPS"),
                false,
                true,
                List.of(),
                caps,
                false,
                null,
                status,
                1,
                null,
                null,
                0,
                null);
    }

    final Map<String, ExtDefinitionView> defs = Map.of(
            "plat.no_search", def("plat.no_search", Map.of("SEARCHABLE", false), "ACTIVE"),
            "plat.hide_price", def("plat.hide_price", Map.of("SHOW_PRICE", false), "DEPRECATED"),
            "plat.gone", def("plat.gone", Map.of("BUYABLE", false), "RETIRED"),
            "plat.oversize", def("plat.oversize", Map.of(), "ACTIVE"));

    @Test
    void expiredAndRetiredInstancesDoNotTakeEffect() {
        Map<String, String> m = TagMaterializer.effective(
                List.of(
                        new TagMaterializer.Instance("plat.no_search", "", NOW.minusSeconds(1)),
                        new TagMaterializer.Instance("plat.gone", "", null),
                        new TagMaterializer.Instance("plat.unknown", "", null),
                        new TagMaterializer.Instance("plat.hide_price", "", NOW.plusSeconds(60)),
                        new TagMaterializer.Instance("plat.oversize", null, null)),
                defs,
                NOW);
        assertThat(m).containsOnlyKeys("plat.hide_price", "plat.oversize");
    }

    @Test
    void denyWinsAcrossProductAndOffer() {
        long flags = TagMaterializer.capFlags(Map.of("plat.oversize", ""), Map.of("plat.no_search", ""), defs);
        assertThat(CapFlags.has(flags, CapFlags.NOT_SEARCHABLE)).isTrue();
        assertThat(TagMaterializer.capFlags(Map.of("plat.hide_price", ""), Map.of("plat.no_search", ""), defs))
                .isEqualTo(CapFlags.NOT_SEARCHABLE | CapFlags.HIDE_PRICE);
    }

    @Test
    void offerOverridesProductValue() {
        assertThat(TagMaterializer.merge(Map.of("a", "p", "b", "p"), Map.of("a", "o")))
                .containsEntry("a", "o")
                .containsEntry("b", "p");
    }

    @Test
    void ruleConditionsIntersectAcrossKindsAndNeverMatchEmpty() {
        Compliance lithium = new Compliance(
                null, null, new Compliance.Batteries("LITHIUM_ION", "IN_EQUIPMENT", null), null, null, null);
        assertThat(TagMaterializer.matches(new TagRuleCondition(List.of(), List.of(), List.of()), "/1/", 2L, lithium))
                .isFalse();
        assertThat(TagMaterializer.matches(null, "/1/", 2L, lithium)).isFalse();
        // 类目含子类目（path）
        assertThat(TagMaterializer.matches(new TagRuleCondition(List.of(1L), null, null), "/1/5/", 2L, null))
                .isTrue();
        assertThat(TagMaterializer.matches(new TagRuleCondition(List.of(15L), null, null), "/1/5/", 2L, null))
                .isFalse();
        // 不同种类取交集
        assertThat(TagMaterializer.matches(new TagRuleCondition(List.of(1L), List.of(3L), null), "/1/", 2L, null))
                .isFalse();
        assertThat(TagMaterializer.matches(
                        new TagRuleCondition(null, List.of(2L), List.of("LITHIUM_BATTERY")), "/1/", 2L, lithium))
                .isTrue();
        assertThat(TagMaterializer.matches(new TagRuleCondition(null, null, List.of("HAZMAT")), "/1/", 2L, lithium))
                .isFalse();
    }
}
