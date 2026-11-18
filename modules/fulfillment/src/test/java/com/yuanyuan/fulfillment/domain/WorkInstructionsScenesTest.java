package com.yuanyuan.fulfillment.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.spi.BizIdentity;
import com.yuanyuan.spi.runtime.ext.ExtensionExecutor;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * 场景包按业务身份启用与停用（平台 SPI 计划 R4 验收）：根身份 {@code 2c} 启用大件、礼品单、锂电池；某个身份停用 {@code gift} 后，该身份（及其子身份）的
 * 礼品单不再产生礼品拣货指示，其他指示照常；其他身份不受影响。
 */
class WorkInstructionsScenesTest {

    private static final ExtensionExecutor EXECUTOR = WorkInstructionsTest.scenes(Map.of(
            "2c", List.of("oversize", "gift", "lithium"),
            "dropship.self.vsmall.2c", List.of("-gift")));

    private static final List<WorkInstructions.Line> LINES = List.of(
            new WorkInstructions.Line("Tent", Map.of("plat.packing_slip", "GIFT")),
            new WorkInstructions.Line("Sofa", Map.of("plat.oversize", "")),
            new WorkInstructions.Line("Drill", Map.of("plat.lithium_battery", "")));

    private static List<String> instructions(String identity, Map<String, String> orderAttrs) {
        return WorkInstructions.of(EXECUTOR, BizIdentity.of(identity), LINES, orderAttrs);
    }

    @Test
    void anIdentityThatDisablesGiftGetsNoGiftInstructions() {
        assertThat(instructions("dropship.self.vsmall.2c", Map.of()))
                .containsExactly("OVERSIZE, two-person handling: Sofa", "LITHIUM BATTERY label required: Drill");
        assertThat(instructions("dropship.self.vsmall.2c", Map.of("plat.gift_order", "true")))
                .containsExactly("OVERSIZE, two-person handling: Sofa", "LITHIUM BATTERY label required: Drill");
    }

    @Test
    void otherIdentitiesStillGetGiftInstructions() {
        for (String identity : List.of("self.vsmall.2c", "voucher.self.vsmall.2c", "vsmall.2c", "s1024.vsmall.2c")) {
            assertThat(instructions(identity, Map.of()))
                    .as(identity)
                    .containsExactly(
                            "GIFT SLIP, no prices: Tent",
                            "OVERSIZE, two-person handling: Sofa",
                            "LITHIUM BATTERY label required: Drill");
            assertThat(instructions(identity, Map.of("plat.gift_order", "true")))
                    .as(identity)
                    .containsExactly(
                            "GIFT ORDER: gift packing slip, no prices",
                            "OVERSIZE, two-person handling: Sofa",
                            "LITHIUM BATTERY label required: Drill");
        }
    }

    @Test
    void identitiesOutsideTheEnabledTreeGetNoSceneInstructions() {
        assertThat(instructions("2b", Map.of("plat.gift_order", "true"))).isEmpty();
    }
}
