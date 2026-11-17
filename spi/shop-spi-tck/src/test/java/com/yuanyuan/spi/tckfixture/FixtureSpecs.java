package com.yuanyuan.spi.tckfixture;

import com.yuanyuan.spi.tck.ContractSpec;

/** 夹具契约的 TCK 规格：CATALOG_SYNC → catalog，PLACE_ORDER、CHANGE_ADDRESS → orders，WEBHOOKS 不对应端口。 */
public final class FixtureSpecs {

    public static final ContractSpec<FixtureProvider> FIXTURE = ContractSpec.of(FixtureProvider.class)
            .port("catalog", FixtureProvider::catalog, "CATALOG_SYNC")
            .port("orders", FixtureProvider::orders, "PLACE_ORDER", "CHANGE_ADDRESS")
            .capability("WEBHOOKS")
            .build();

    private FixtureSpecs() {}
}
