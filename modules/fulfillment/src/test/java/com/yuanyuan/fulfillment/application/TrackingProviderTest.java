package com.yuanyuan.fulfillment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuanyuan.channel.logistics.api.ChannelLogisticsApi;
import com.yuanyuan.fulfillment.infrastructure.PackageRow;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 切换当前物流提供方后，已有包裹仍走自己记录的提供方（cn-#126）。 */
class TrackingProviderTest {

    private final FulfillmentStore store = new StoreFixture().store;

    @BeforeEach
    void switchedToSf() {
        ChannelLogisticsApi channel = mock(ChannelLogisticsApi.class);
        when(channel.siteProvider()).thenReturn("sf");
        when(channel.defaultProvider()).thenReturn("kdniao");
        store.logistics(channel);
    }

    @Test
    void packagesKeepTheirOwnProvider() {
        assertThat(store.provider()).isEqualTo("sf");
        assertThat(store.trackingProviderOf(pkg("kdniao", null))).isEqualTo("kdniao");
        assertThat(store.trackingProviderOf(pkg(null, "sf"))).isEqualTo("sf");
    }

    @Test
    void oldPackagesWithoutARecordUseTheDeploymentDefaultNotTheCurrentOne() {
        assertThat(store.trackingProviderOf(pkg(null, null))).isEqualTo("kdniao");
        assertThat(store.providerOf(null)).isEqualTo("kdniao");
    }

    private static PackageRow pkg(String provider, String trackingProvider) {
        PackageRow p = new PackageRow();
        p.provider = provider;
        p.trackingProvider = trackingProvider;
        return p;
    }
}
