package com.yuanyuan.fulfillment.application;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.yuanyuan.fulfillment.infrastructure.PackageRow;
import com.yuanyuan.fulfillment.infrastructure.TrackingEventMapper;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 我们作废的单，承运商回“已取消”时不当成物流异常（顺丰会推送取消状态，cn-#126）。 */
class TrackingVoidedPackageTest {

    @Test
    void cancellationOfAVoidedPackageIsNotAnException() {
        StoreFixture f = new StoreFixture();
        PackageRow p = new PackageRow();
        p.packageNo = "PK1";
        p.status = "VOIDED";
        p.trackStatus = "PRE_TRANSIT";
        when(f.packages.selectOne(any())).thenReturn(p);
        TrackingEventMapper events = mock(TrackingEventMapper.class);
        TrackingService service = new TrackingService(f.store, events, null, null, null, null, null, f.tx);

        service.apply(
                "sf",
                "SF",
                "SF1",
                List.of(new TrackingService.Point(
                        f.clock.instant(), "EXCEPTION", "128", "已取消", null, null, false, false)));

        verifyNoInteractions(events, f.publisher);
    }
}
