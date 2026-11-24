package com.yuanyuan.fulfillment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.events.fulfillment.ReturnToSenderReceived;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.ReturnReceiveResult;
import com.yuanyuan.fulfillment.api.SellerFulfillmentApi.ScanOutboundCommand;
import com.yuanyuan.fulfillment.api.TrackStatus;
import com.yuanyuan.fulfillment.infrastructure.DeliveryOrderRow;
import com.yuanyuan.fulfillment.infrastructure.PackageRow;
import com.yuanyuan.fulfillment.infrastructure.TrackingEventMapper;
import com.yuanyuan.inventory.api.StockApi;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 退回签收（变更 iteration-5 #747）：独立入口只收退回件，扫码出库遇到退回件拒绝并提示走退回签收。 */
class ReturnToSenderReceivingTest {

    final StoreFixture f = new StoreFixture();
    final TrackingEventMapper events = mock(TrackingEventMapper.class);
    final ShipmentProgress progress = new ShipmentProgress(f.store, mock(StockApi.class), events);
    final ScanOutboundCommand cmd = new ScanOutboundCommand(1L, " 9400111 ", 7L);

    void givenPackage(TrackStatus track) {
        PackageRow p = new PackageRow();
        p.packageNo = "PK1";
        p.bizNo = "DL1";
        p.carrierCode = "USPS";
        p.trackingNo = "9400111";
        p.trackStatus = track.name();
        p.status = "OUTBOUND";
        when(f.packages.selectOne(any(Wrapper.class))).thenReturn(p);
        DeliveryOrderRow d = new DeliveryOrderRow();
        d.deliveryNo = "DL1";
        d.orderNo = "O1";
        d.warehouseId = 3L;
        d.status = "SHIPPED";
        when(f.deliveries.selectOne(any(Wrapper.class))).thenReturn(d);
        when(f.packageItems.selectList(any(Wrapper.class))).thenReturn(List.of());
        when(events.selectList(any(Wrapper.class))).thenReturn(List.of());
    }

    @Test
    void receivesAReturnedPackageOnce() {
        givenPackage(TrackStatus.RETURN_TO_SENDER);
        when(f.packages.update(isNull(), any(Wrapper.class))).thenReturn(1);
        ReturnReceiveResult r = progress.receiveReturnToSender(cmd);
        assertThat(r).isEqualTo(new ReturnReceiveResult("PK1", "DL1", "O1", false));
        verify(f.publisher).publishEvent(any(ReturnToSenderReceived.class));
    }

    @Test
    void repeatedScanIsIdempotent() {
        givenPackage(TrackStatus.RETURN_TO_SENDER);
        when(f.packages.update(isNull(), any(Wrapper.class))).thenReturn(0);
        assertThat(progress.receiveReturnToSender(cmd).alreadyReceived()).isTrue();
        verify(f.publisher, never()).publishEvent(any(Object.class));
    }

    @Test
    void rejectsPackagesThatAreNotReturning() {
        givenPackage(TrackStatus.IN_TRANSIT);
        assertThatThrownBy(() -> progress.receiveReturnToSender(cmd))
                .isInstanceOf(BizException.class)
                .hasFieldOrPropertyWithValue("code", "FUL_STATE_INVALID");
        verify(f.publisher, never()).publishEvent(any(Object.class));
    }

    @Test
    void outboundScanRejectsAReturnedPackage() {
        givenPackage(TrackStatus.RETURN_TO_SENDER);
        assertThatThrownBy(() -> progress.confirmOutbound(cmd))
                .isInstanceOf(BizException.class)
                .hasFieldOrPropertyWithValue("code", "FUL_STATE_INVALID");
        verify(f.publisher, never()).publishEvent(any(Object.class));
    }

    /** 直发包裹退回供应商、平台仓扫不到：轨迹报退回时自动登记一次；自营包裹仍等仓库退回签收（平台 SPI S11）。 */
    @Test
    void dropshipPackageIsRegisteredFromTrackingButOwnPackageWaitsForTheWarehouse() {
        givenPackage(TrackStatus.RETURN_TO_SENDER);
        PackageRow p = f.packages.selectOne(new QueryWrapper<>());
        DeliveryOrderRow own = f.deliveries.selectOne(new QueryWrapper<>());
        own.shipMode = "CARRIER";
        progress.registerReturnToSupplier(p, own);
        verify(f.publisher, never()).publishEvent(any(Object.class));

        own.shipMode = SupplierShipMode.SUPPLIER;
        when(f.packages.update(isNull(), any(Wrapper.class))).thenReturn(1, 0);
        progress.registerReturnToSupplier(p, own);
        progress.registerReturnToSupplier(p, own);
        verify(f.publisher).publishEvent(any(ReturnToSenderReceived.class));
    }

    @Test
    void unknownTracking() {
        assertThatThrownBy(() -> progress.receiveReturnToSender(cmd))
                .isInstanceOf(BizException.class)
                .hasFieldOrPropertyWithValue("code", "FUL_TRACKING_NOT_FOUND");
    }
}
