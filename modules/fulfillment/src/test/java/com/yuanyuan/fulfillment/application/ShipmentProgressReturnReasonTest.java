package com.yuanyuan.fulfillment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.yuanyuan.fulfillment.domain.ReturnToSenderReasons.Reason;
import com.yuanyuan.fulfillment.infrastructure.PackageRow;
import com.yuanyuan.fulfillment.infrastructure.TrackingEventMapper;
import com.yuanyuan.fulfillment.infrastructure.TrackingEventRow;
import com.yuanyuan.inventory.api.StockApi;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 仓库扫到退回包裹时按该包裹轨迹判定退回原因（一期收尾切片 F，变更 iteration-4 #394；原先写死 OTHER）。 */
class ShipmentProgressReturnReasonTest {

    final StoreFixture f = new StoreFixture();
    final TrackingEventMapper events = mock(TrackingEventMapper.class);
    final ShipmentProgress progress = new ShipmentProgress(f.store, mock(StockApi.class), events);

    static TrackingEventRow ev(String raw, String description) {
        TrackingEventRow r = new TrackingEventRow();
        r.rawCode = raw;
        r.description = description;
        return r;
    }

    static PackageRow pkg() {
        PackageRow p = new PackageRow();
        p.packageNo = "PK1";
        p.carrierCode = "USPS";
        p.trackingNo = "9400000000000000000001";
        return p;
    }

    @Test
    void addressReasonFromTheCarrierText() {
        when(events.selectList(any(Wrapper.class)))
                .thenReturn(List.of(ev("return_to_sender/return", "Return to Sender - Insufficient Address")));
        assertThat(progress.returnReason(pkg())).isEqualTo(Reason.ADDRESS);
    }

    @Test
    void refusedFromStatusDetail() {
        when(events.selectList(any(Wrapper.class))).thenReturn(List.of(ev("return_to_sender/refused", "Returned")));
        assertThat(progress.returnReason(pkg())).isEqualTo(Reason.REFUSED);
    }

    @Test
    void genericReturnIsOther() {
        when(events.selectList(any(Wrapper.class)))
                .thenReturn(List.of(ev("return_to_sender/return", "Delivery Attempted - Returning to Sender")));
        assertThat(progress.returnReason(pkg())).isEqualTo(Reason.OTHER);
    }

    @Test
    void packageWithoutTrackingNumberIsOtherWithoutQuerying() {
        PackageRow p = pkg();
        p.trackingNo = null;
        assertThat(progress.returnReason(p)).isEqualTo(Reason.OTHER);
        verify(events, never()).selectList(any(Wrapper.class));
    }
}
