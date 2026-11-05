package com.yuanyuan.fulfillment.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class WorkInstructionsTest {

    @Test
    void giftSlipOversizeAndBatteryProduceInstructions() {
        assertThat(WorkInstructions.of(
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
        assertThat(WorkInstructions.of(
                        List.of(new WorkInstructions.Line("Tent", Map.of("plat.packing_slip", "GIFT"))),
                        Map.of("plat.gift_order", "true")))
                .containsExactly("GIFT ORDER: gift packing slip, no prices");
        assertThat(WorkInstructions.of(List.of(new WorkInstructions.Line("Tent", null)), null))
                .isEmpty();
    }

    @Test
    void jsonRoundTrip() {
        assertThat(WorkInstructions.fromJson(WorkInstructions.toJson(List.of("a"))))
                .containsExactly("a");
        assertThat(WorkInstructions.fromJson(null)).isEmpty();
    }
}
