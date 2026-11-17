package com.yuanyuan.plugin.tckgood;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.CapabilityProvider;
import com.yuanyuan.spi.HealthStatus;
import com.yuanyuan.spi.ProviderDescriptor;
import java.time.Instant;
import java.util.Set;

/** 不实现契约的探针提供方（模板包的形状）。 */
public class ProbeProvider implements CapabilityProvider {

    @Override
    public ProviderDescriptor descriptor() {
        return new ProviderDescriptor("probe", "probe", "1.0", Set.of());
    }

    @Override
    public HealthStatus health(CallContext ctx) {
        return HealthStatus.up(Instant.EPOCH);
    }
}
