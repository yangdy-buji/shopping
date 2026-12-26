package com.yuanyuan.fulfillment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.yuanyuan.channel.logistics.api.ChannelLogisticsApi;
import com.yuanyuan.common.event.ConsumedEventGuard;
import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.events.fulfillment.DelayNoticeResponded;
import com.yuanyuan.events.fulfillment.PackageLost;
import com.yuanyuan.fulfillment.infrastructure.DelayNoticeMapper;
import com.yuanyuan.fulfillment.infrastructure.DelayNoticeRow;
import com.yuanyuan.fulfillment.infrastructure.DeliveryOrderRow;
import com.yuanyuan.fulfillment.infrastructure.PackageRow;
import com.yuanyuan.fulfillment.infrastructure.TrackingEventMapper;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** 回归（全面 review 缺陷）：扫表任务逐条隔离异常、丢件判定翻页扫完候选，一条坏数据不再卡住整批。 */
@SuppressWarnings("unchecked")
class FulfillmentJobRowsTest {

    final StoreFixture f = new StoreFixture();

    @Test
    void packageLostSkipsBrokenRowsAndKeepsPaging() {
        TrackingService tracking = new TrackingService(
                f.store,
                mock(TrackingEventMapper.class),
                mock(ShipmentProgress.class),
                mock(VoidService.class),
                mock(ConsumedEventGuard.class),
                mock(ChannelLogisticsApi.class),
                mock(ShippingCosts.class),
                f.tx);
        LocalDateTime longAgo = LocalDateTime.of(2026, 10, 1, 0, 0);
        PackageRow broken = pkg(1, "PK1", "DL1", longAgo);
        PackageRow orphan = pkg(2, "PK2", "DL-missing", longAgo);
        PackageRow lost = pkg(3, "PK3", "DL3", longAgo);
        when(f.packages.selectList(any(Wrapper.class)))
                .thenReturn(List.of(broken, orphan, lost))
                .thenReturn(List.of());
        when(f.deliveries.selectList(any(Wrapper.class))).thenReturn(List.of(delivery("DL1"), delivery("DL3")));
        when(f.packages.update(isNull(), any(Wrapper.class))).thenReturn(1);
        when(f.packageItems.selectList(any(Wrapper.class)))
                .thenThrow(new IllegalStateException("broken row"))
                .thenReturn(List.of());

        assertThat(tracking.markLost(3)).isEqualTo(1);

        ArgumentCaptor<Object> event = ArgumentCaptor.forClass(Object.class);
        verify(f.publisher).publishEvent(event.capture());
        assertThat(event.getValue())
                .isInstanceOfSatisfying(
                        PackageLost.class, e -> assertThat(e.packageNo()).isEqualTo("PK3"));
        // 满页后继续取下一页（id > 3）
        verify(f.packages, times(2)).selectList(any(Wrapper.class));
    }

    @Test
    void delayConsentResolvesLaterNoticesWhenOneFails() {
        DelayNoticeMapper notices = mock(DelayNoticeMapper.class);
        DelayService delays =
                new DelayService(f.store, notices, f.tx, mock(com.yuanyuan.common.crypto.SecurityKeys.class));
        when(notices.selectList(any(Wrapper.class))).thenReturn(List.of(notice(1, "DL-missing"), notice(2, "DL2")));
        DeliveryOrderRow d2 = delivery("DL2");
        d2.status = "PENDING_LABEL";
        d2.delaySeq = 1;
        // 第一张通知的发货单不存在（deliveryForUpdate 抛 FUL_DELIVERY_NOT_FOUND），第二张照常视为同意
        when(f.deliveries.selectOne(any(Wrapper.class))).thenReturn(null).thenReturn(d2);
        when(notices.update(isNull(), any(Wrapper.class))).thenReturn(1);
        when(f.deliveries.update(isNull(), any(Wrapper.class))).thenReturn(1);

        assertThat(delays.resolveExpired(10)).isEqualTo(2);

        ArgumentCaptor<Object> event = ArgumentCaptor.forClass(Object.class);
        verify(f.publisher).publishEvent(event.capture());
        assertThat(event.getValue())
                .isInstanceOfSatisfying(
                        DelayNoticeResponded.class,
                        e -> assertThat(e.deliveryNo()).isEqualTo("DL2"));
    }

    static PackageRow pkg(long id, String no, String deliveryNo, LocalDateTime outboundAt) {
        PackageRow p = new PackageRow();
        p.id = id;
        p.packageNo = no;
        p.bizNo = deliveryNo;
        p.direction = "OUTBOUND";
        p.status = "OUTBOUND";
        p.outboundAt = outboundAt;
        return p;
    }

    static DeliveryOrderRow delivery(String no) {
        DeliveryOrderRow d = new DeliveryOrderRow();
        d.deliveryNo = no;
        d.orderNo = "O-" + no;
        d.buyerId = 9L;
        d.sellerId = 1L;
        d.deliveryBy = DeliveryBy.PLATFORM;
        return d;
    }

    static DelayNoticeRow notice(long id, String deliveryNo) {
        DelayNoticeRow n = new DelayNoticeRow();
        n.id = id;
        n.deliveryNo = deliveryNo;
        n.seq = 1;
        n.consentRequired = false;
        return n;
    }
}
