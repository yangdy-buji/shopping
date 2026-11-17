package com.yuanyuan.plugin.tckgood;

import com.yuanyuan.common.Money;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.HealthStatus;
import com.yuanyuan.spi.ProviderDescriptor;
import com.yuanyuan.spi.tckfixture.FixtureProvider;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;

/** 合规的提供方：声明 CATALOG_SYNC 与 WEBHOOKS，提供 catalog 端口；用到共享的 Money。 */
public class GoodProvider implements FixtureProvider {

    static final Money ZERO = Money.zero();

    @Override
    public ProviderDescriptor descriptor() {
        return new ProviderDescriptor("good", "good", "1.1", Set.of("CATALOG_SYNC", "WEBHOOKS"));
    }

    @Override
    public HealthStatus health(CallContext ctx) {
        return HealthStatus.up(Instant.EPOCH);
    }

    @Override
    public Optional<CatalogPort> catalog() {
        return Optional.of(() -> "synced " + ZERO);
    }
}
