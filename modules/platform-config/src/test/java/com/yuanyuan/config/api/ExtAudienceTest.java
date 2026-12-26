package com.yuanyuan.config.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** 受众判定（变更 iteration-5 #1056）：判不准时不开放测试商品。 */
class ExtAudienceTest {

    static ExtDefinitionView def(String code, String status, String audience) {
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
                Map.of(),
                false,
                null,
                status,
                1,
                null,
                null,
                0,
                null,
                audience);
    }

    @Test
    void onlyViewersWithEveryRequiredTagAreAllowed() {
        var defs = Map.of(
                "plat.vip_only", def("plat.vip_only", "ACTIVE", "plat.vip"),
                "plat.test", def("plat.test", "ACTIVE", "plat.test"),
                "plat.oversize", def("plat.oversize", "ACTIVE", null));
        assertThat(ExtAudience.allowed(defs, Set.of("plat.oversize"), Set.of())).isTrue();
        assertThat(ExtAudience.allowed(defs, null, Set.of())).isTrue();
        assertThat(ExtAudience.allowed(defs, Set.of("plat.vip_only"), Set.of())).isFalse();
        assertThat(ExtAudience.allowed(defs, Set.of("plat.vip_only"), null)).isFalse();
        assertThat(ExtAudience.allowed(defs, Set.of("plat.vip_only"), Set.of("plat.vip")))
                .isTrue();
        assertThat(ExtAudience.allowed(defs, Set.of("plat.vip_only", "plat.test"), Set.of("plat.vip")))
                .isFalse();
    }

    @Test
    void deprecatedStillRestrictsAndRetiredDoesNot() {
        assertThat(ExtAudience.required(Map.of("plat.a", def("plat.a", "DEPRECATED", "plat.vip")), Set.of("plat.a")))
                .containsExactly("plat.vip");
        assertThat(ExtAudience.required(Map.of("plat.a", def("plat.a", "RETIRED", "plat.vip")), Set.of("plat.a")))
                .isEmpty();
    }

    @Test
    void testGoodsStayClosedEvenWithoutADefinition() {
        assertThat(ExtAudience.allowed(Map.of(), Set.of("plat.test"), Set.of())).isFalse();
        assertThat(ExtAudience.allowed(null, Set.of("plat.test"), Set.of("plat.test")))
                .isTrue();
        assertThat(ExtAudience.isTest(Map.of("plat.test", ""))).isTrue();
        assertThat(ExtAudience.isTest(null)).isFalse();
    }
}
