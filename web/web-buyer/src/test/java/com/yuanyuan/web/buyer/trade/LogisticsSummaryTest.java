package com.yuanyuan.web.buyer.trade;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.fulfillment.api.BuyerFulfillmentApi.PackageTrackingView;
import com.yuanyuan.fulfillment.api.BuyerFulfillmentApi.TrackingEventView;
import com.yuanyuan.fulfillment.api.TrackStatus;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class LogisticsSummaryTest {

    static PackageTrackingView pkg(String trackingNo, List<TrackingEventView> events) {
        return new PackageTrackingView(
                "P-" + trackingNo,
                "SF",
                "顺丰速运",
                null,
                trackingNo,
                null,
                TrackStatus.IN_TRANSIT,
                null,
                null,
                null,
                List.of(),
                events);
    }

    @Test
    void latestEventAcrossPackagesAndFirstPackageCarrier() {
        Instant t1 = Instant.parse("2026-12-07T01:00:00Z");
        Instant t2 = Instant.parse("2026-12-07T05:00:00Z");
        var s = OrderResponses.LogisticsSummary.of(List.of(
                pkg("SF1", List.of(new TrackingEventView(t1, TrackStatus.PICKED_UP, "已揽收", "杭州"))),
                pkg("SF2", List.of(new TrackingEventView(t2, TrackStatus.IN_TRANSIT, "运输中", "上海")))));
        assertThat(s.packageCount()).isEqualTo(2);
        assertThat(s.carrierName()).isEqualTo("顺丰速运");
        assertThat(s.trackingNo()).isEqualTo("SF1");
        assertThat(s.latestText()).isEqualTo("运输中");
        assertThat(s.latestStatus()).isEqualTo("IN_TRANSIT");
        assertThat(s.latestAt()).isEqualTo(t2);
    }

    @Test
    void noPackagesMeansNoSummaryAndNoEventsMeansEmptyLatest() {
        assertThat(OrderResponses.LogisticsSummary.of(List.of())).isNull();
        var s = OrderResponses.LogisticsSummary.of(List.of(pkg("SF9", List.of())));
        assertThat(s.packageCount()).isEqualTo(1);
        assertThat(s.latestText()).isNull();
        assertThat(s.latestAt()).isNull();
    }
}
