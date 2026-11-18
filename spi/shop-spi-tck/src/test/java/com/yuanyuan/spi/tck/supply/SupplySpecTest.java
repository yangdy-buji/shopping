package com.yuanyuan.spi.tck.supply;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.spi.supply.SupplierCapability;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

class SupplySpecTest {

    @Test
    void everySupplyCapabilityIsInTheSpecAndOnlyFourPortsAreBidirectional() {
        assertThat(SupplierProviderTck.SPEC.capabilities())
                .containsExactlyInAnyOrderElementsOf(Arrays.stream(SupplierCapability.values())
                        .map(Enum::name)
                        .toList());
        assertThat(SupplierProviderTck.SPEC.ports())
                .extracting(p -> p.name())
                .containsExactly("catalog", "inventory", "quotes", "claims");
    }
}
