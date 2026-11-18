package com.yuanyuan.fulfillment.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.config.api.BizIdentityApi;
import com.yuanyuan.scene.gift.GiftScene;
import com.yuanyuan.scene.lithium.LithiumScene;
import com.yuanyuan.scene.oversize.OversizeScene;
import com.yuanyuan.spi.runtime.ext.ExtensionExecutor;
import com.yuanyuan.spi.runtime.ext.ScenePackages;
import com.yuanyuan.spi.runtime.ext.SceneSettings;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class WorkInstructionsTest {

    /** 礼品单、大件、锂电池三个场景包在根身份启用（平台 SPI 计划 R4 起实现在场景包里；与 app 的 shop.biz.identities.2c.scenes 相同）。 */
    static ExtensionExecutor scenes(Map<String, List<String>> scenesByIdentity) {
        return ExtensionExecutor.of(
                List.of(),
                ScenePackages.of(
                        SceneSettings.of(scenesByIdentity, Map.of()),
                        List.of(new OversizeScene(), new GiftScene(), new LithiumScene())));
    }

    private static final ExtensionExecutor STANDARD = scenes(Map.of("2c", List.of("oversize", "gift", "lithium")));

    /** 原纯函数入口的等价物：站点身份（商家未知）。 */
    private static List<String> of(List<WorkInstructions.Line> lines, Map<String, String> orderAttrs) {
        return WorkInstructions.of(STANDARD, BizIdentityApi.forExtensions(null, 0L, null), lines, orderAttrs);
    }

    @Test
    void giftSlipOversizeAndBatteryProduceInstructions() {
        assertThat(of(
                        List.of(
                                new WorkInstructions.Line("Tent", Map.of("plat.packing_slip", "GIFT")),
                                new WorkInstructions.Line("Sofa", Map.of("plat.oversize", "")),
                                new WorkInstructions.Line("Drill", Map.of("plat.lithium_battery", "")),
                                new WorkInstructions.Line("Cup", Map.of("plat.packing_slip", "STANDARD"))),
                        Map.of()))
                .containsExactly(
                        "GIFT SLIP, no prices: Tent",
                        "OVERSIZE, two-person handling: Sofa",
                        "LITHIUM BATTERY label required: Drill");
    }

    @Test
    void giftOrderCoversAllLinesOnce() {
        assertThat(of(
                        List.of(new WorkInstructions.Line("Tent", Map.of("plat.packing_slip", "GIFT"))),
                        Map.of("plat.gift_order", "true")))
                .containsExactly("GIFT ORDER: gift packing slip, no prices");
        assertThat(of(List.of(new WorkInstructions.Line("Tent", null)), null)).isEmpty();
    }

    @Test
    void jsonRoundTrip() {
        assertThat(WorkInstructions.fromJson(WorkInstructions.toJson(List.of("a"))))
                .containsExactly("a");
        assertThat(WorkInstructions.fromJson(null)).isEmpty();
    }
}
