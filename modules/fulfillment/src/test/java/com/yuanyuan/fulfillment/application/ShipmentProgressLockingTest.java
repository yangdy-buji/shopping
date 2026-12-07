package com.yuanyuan.fulfillment.application;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.yuanyuan.fulfillment.api.DeliveryStatus;
import com.yuanyuan.fulfillment.infrastructure.DeliveryOrderRow;
import com.yuanyuan.fulfillment.infrastructure.FulfillmentOrderRow;
import com.yuanyuan.fulfillment.infrastructure.PackageRow;
import com.yuanyuan.fulfillment.infrastructure.TrackingEventMapper;
import com.yuanyuan.inventory.api.StockApi;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatcher;
import org.mockito.InOrder;

/**
 * 进度汇总先加锁再读兄弟行（全局 review H1，变更 iteration-5 #815）：并发事务在 READ_COMMITTED 下看不到彼此未提交的写入，
 * 不加锁会两边都判成“未全部完成”。这里守住顺序：签收检查先锁发货单再读包裹；子单重算先锁履约单再重读发货单。
 */
class ShipmentProgressLockingTest {

    final StoreFixture f = new StoreFixture();
    final ShipmentProgress progress =
            new ShipmentProgress(f.store, mock(StockApi.class), mock(TrackingEventMapper.class));

    static <T> ArgumentMatcher<Wrapper<T>> locking() {
        return w -> w != null && String.valueOf(w.getSqlSegment()).contains("FOR UPDATE");
    }

    static DeliveryOrderRow delivery(String status) {
        DeliveryOrderRow d = new DeliveryOrderRow();
        d.deliveryNo = "D1";
        d.orderNo = "O1";
        d.fulfillmentNo = "F1";
        d.deliveryType = "NORMAL";
        d.status = status;
        return d;
    }

    @Test
    void deliveredCheckLocksTheDeliveryBeforeReadingItsPackages() {
        when(f.deliveries.selectOne(argThat(ShipmentProgressLockingTest.<DeliveryOrderRow>locking())))
                .thenReturn(delivery(DeliveryStatus.SHIPPED.name()));
        PackageRow open = new PackageRow();
        open.status = "OUTBOUND";
        open.trackStatus = "IN_TRANSIT";
        when(f.packages.selectList(any(Wrapper.class))).thenReturn(List.of(open));

        progress.deliveryDeliveredCheck("D1", Instant.parse("2026-12-01T12:00:00Z"));

        InOrder order = inOrder(f.deliveries, f.packages);
        order.verify(f.deliveries).selectOne(argThat(ShipmentProgressLockingTest.<DeliveryOrderRow>locking()));
        order.verify(f.packages).selectList(any(Wrapper.class));
        verify(f.deliveries, never()).update(any(), any(Wrapper.class));
    }

    @Test
    void recomputeLocksTheFulfillmentOrderThenRereadsDeliveries() {
        when(f.deliveries.selectList(any(Wrapper.class))).thenReturn(List.of(delivery(DeliveryStatus.LABELED.name())));
        FulfillmentOrderRow fo = new FulfillmentOrderRow();
        fo.id = 1L;
        fo.fulfillmentNo = "F1";
        when(f.orders.selectOne(argThat(ShipmentProgressLockingTest.<FulfillmentOrderRow>locking())))
                .thenReturn(fo);

        progress.recompute("O1");

        InOrder order = inOrder(f.deliveries, f.orders);
        order.verify(f.deliveries).selectList(any(Wrapper.class));
        order.verify(f.orders).selectOne(argThat(ShipmentProgressLockingTest.<FulfillmentOrderRow>locking()));
        order.verify(f.deliveries).selectList(any(Wrapper.class));
        verify(f.orders, never()).update(any(), any(Wrapper.class));
    }
}
