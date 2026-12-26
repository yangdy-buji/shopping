package com.yuanyuan.config.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.common.BizException;
import com.yuanyuan.config.api.ExtDefinitionAdminApi.DefineCommand;
import com.yuanyuan.config.api.ExtDefinitionView;
import com.yuanyuan.config.api.ExtValues;
import com.yuanyuan.spi.ext.Capability;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class ExtDefinitionRulesTest {

    private static DefineCommand cmd(
            String code, String kind, String type, Map<String, Boolean> caps, boolean required) {
        return new DefineCommand(
                code,
                kind,
                type,
                "ENUM".equals(type) ? List.of(new ExtDefinitionView.EnumOption("A", "a")) : null,
                Set.of("OFFER"),
                Set.of("OPS", "BUYER"),
                false,
                true,
                List.of(),
                caps,
                required,
                null,
                7L);
    }

    @Test
    void acceptsPlatformDefinitionsAndRejectsSellerOrFreeForm() {
        ExtDefinitionRules.validate(cmd("plat.no_search", "TAG", "BOOL", Map.of("SEARCHABLE", false), false));
        for (String bad : List.of("seller.1.x", "plat.", "PLAT.X", "plat.Upper", "free text")) {
            assertThatThrownBy(() -> ExtDefinitionRules.validate(cmd(bad, "TAG", "BOOL", null, false)))
                    .isInstanceOf(BizException.class);
        }
    }

    @Test
    void capabilitiesCanOnlyDenyKnownCapabilities() {
        assertThatThrownBy(() -> ExtDefinitionRules.validateCapabilities(Map.of("SEARCHABLE", true)))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() -> ExtDefinitionRules.validateCapabilities(Map.of("FLY", false)))
                .isInstanceOf(BizException.class);
        assertThat(Capability.denyMask(Map.of("SEARCHABLE", false, "SHOW_PRICE", false)))
                .isEqualTo(0b1001L);
    }

    @Test
    void requiredOnlyForBuyerWritableAttribute() {
        assertThatThrownBy(() -> ExtDefinitionRules.validate(cmd("plat.x", "TAG", "BOOL", null, true)))
                .isInstanceOf(BizException.class);
        ExtDefinitionRules.validate(cmd("plat.x", "ATTRIBUTE", "ENUM", null, true));
    }

    @Test
    void audienceIsForPlainGoodsTagsOnly() {
        ExtDefinitionRules.validate(audience("TAG", Set.of("PRODUCT", "OFFER")));
        assertThatThrownBy(() -> ExtDefinitionRules.validate(audience("TAG", Set.of("ORDER"))))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() -> ExtDefinitionRules.validate(audience("ATTRIBUTE", Set.of("OFFER"))))
                .isInstanceOf(BizException.class);
    }

    private static DefineCommand audience(String kind, Set<String> targets) {
        return new DefineCommand(
                "plat.vip_only",
                kind,
                "BOOL",
                null,
                targets,
                Set.of("OPS"),
                false,
                true,
                List.of(),
                Map.of(),
                false,
                null,
                7L,
                "plat.vip");
    }

    @Test
    void valuesFollowTheDefinition() {
        ExtDefinitionView e = view("ENUM", List.of(new ExtDefinitionView.EnumOption("GIFT", "Gift")), null);
        assertThat(ExtValues.normalize(e, " GIFT ")).isEqualTo("GIFT");
        assertThatThrownBy(() -> ExtValues.normalize(e, "OTHER")).isInstanceOf(BizException.class);
        assertThat(ExtValues.normalize(view("BOOL", null, null), "true")).isEmpty();
        assertThatThrownBy(() -> ExtValues.normalize(view("BOOL", null, null), "yes"))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() -> ExtValues.normalize(view("NUMBER", null, null), "x"))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() -> ExtValues.normalize(view("JSON", null, null), "{"))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() -> ExtValues.normalize(view("STRING", null, 3), "abcd"))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() -> ExtValues.normalize(view("STRING", null, null), ""))
                .isInstanceOf(BizException.class);
    }

    private static ExtDefinitionView view(String type, List<ExtDefinitionView.EnumOption> opts, Integer max) {
        return new ExtDefinitionView(
                "plat.x",
                "PLATFORM",
                0,
                "ATTRIBUTE",
                type,
                opts,
                Set.of("OFFER"),
                Set.of("OPS"),
                false,
                true,
                List.of(),
                Map.of(),
                false,
                max,
                "ACTIVE",
                1,
                null,
                null,
                0,
                null);
    }
}
