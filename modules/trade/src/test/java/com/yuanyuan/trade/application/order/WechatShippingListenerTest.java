package com.yuanyuan.trade.application.order;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.event.ConsumedEventGuard;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.fulfillment.api.DeliveryStatus;
import com.yuanyuan.fulfillment.api.Direction;
import com.yuanyuan.fulfillment.api.FulfillmentApi;
import com.yuanyuan.payment.api.PaymentShippingApi;
import com.yuanyuan.trade.infrastructure.OrderItemRow;
import com.yuanyuan.trade.infrastructure.TradeOrderRow;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** 小程序发货信息上传的编排（cn-#36）：父单全部实物子单发完才登记；补发、退货、无运单号的包裹不参与；联系方式掩码。 */
class WechatShippingListenerTest {

    private final OrderLines orders = mock(OrderLines.class);
    private final FulfillmentApi fulfillment = mock(FulfillmentApi.class);
    private final PaymentShippingApi shipping = mock(PaymentShippingApi.class);
    private final WechatShippingListener listener =
            new WechatShippingListener(mock(ConsumedEventGuard.class), orders, fulfillment, shipping);

    private static TradeOrderRow order(String no, FulfillmentType type, String status) {
        TradeOrderRow o = new TradeOrderRow();
        o.orderNo = no;
        o.parentOrderNo = "P1";
        o.fulfillmentType = type;
        o.status = status;
        o.receiverSnapshot =
                com.yuanyuan.trade.infrastructure.TradeJson.write(new com.yuanyuan.trade.api.ReceiverSnapshot(
                        "张三",
                        "13812341234",
                        null,
                        "文三路 1 号",
                        null,
                        "杭州市",
                        "浙江省",
                        "310000",
                        "CN",
                        true,
                        false,
                        false,
                        null,
                        null,
                        "西湖区",
                        "330106"));
        return o;
    }

    private static FulfillmentApi.DeliveryView delivery(String no, String orderNo, String type, DeliveryStatus status) {
        return new FulfillmentApi.DeliveryView(
                no, orderNo, 1L, 1L, null, type, status, null, null, false, 1, null, null, null, null, null, List.of());
    }

    private static FulfillmentApi.PackageView pkg(String bizNo, Direction dir, String carrier, String tracking) {
        return new FulfillmentApi.PackageView(
                "PK-" + bizNo + "-" + tracking,
                dir,
                bizNo,
                carrier,
                null,
                tracking,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                false,
                false,
                false,
                List.of(new FulfillmentApi.PackageItemView(11L, Quantity.of(2))));
    }

    private static OrderItemRow item() {
        OrderItemRow i = new OrderItemRow();
        i.itemId = 11L;
        i.title = "保温杯";
        return i;
    }

    @Test
    void registersTrackedOutboundPackagesOnceEveryPhysicalSubOrderShipped() {
        when(orders.ordersOf("P1"))
                .thenReturn(List.of(
                        order("O1", FulfillmentType.PHYSICAL, "SHIPPED"),
                        order("O2", null, "WAIT_SHIP"),
                        order("O3", FulfillmentType.VOUCHER, "COMPLETED"),
                        order("O4", FulfillmentType.PHYSICAL, "CLOSED")));
        when(orders.itemsOf("O1")).thenReturn(List.of(item()));
        when(orders.itemsOf("O2")).thenReturn(List.of(item()));
        when(fulfillment.listDeliveries("O1"))
                .thenReturn(List.of(
                        delivery("D1", "O1", "NORMAL", DeliveryStatus.SHIPPED),
                        delivery("D1R", "O1", "RESHIP", DeliveryStatus.PENDING_LABEL),
                        delivery("D1X", "O1", "NORMAL", DeliveryStatus.CANCELLED)));
        when(fulfillment.listDeliveries("O2"))
                .thenReturn(List.of(delivery("D2", "O2", "NORMAL", DeliveryStatus.DELIVERED)));
        when(fulfillment.listPackages("O1"))
                .thenReturn(List.of(
                        pkg("D1", Direction.OUTBOUND, "SF", "SF001"),
                        pkg("D1R", Direction.OUTBOUND, "SF", "SF009"),
                        pkg("AS1", Direction.RETURN, "SF", "SF777")));
        when(fulfillment.listPackages("O2"))
                .thenReturn(
                        List.of(pkg("D2", Direction.OUTBOUND, "YD", "YD002"), pkg("D2", Direction.OUTBOUND, "YD", "")));
        when(shipping.requestShippingUpload(any())).thenReturn(PaymentShippingApi.RequestOutcome.REQUESTED);

        listener.request("P1");

        ArgumentCaptor<PaymentShippingApi.ShippingUploadRequest> c =
                ArgumentCaptor.forClass(PaymentShippingApi.ShippingUploadRequest.class);
        verify(shipping).requestShippingUpload(c.capture());
        assertThat(c.getValue().logisticsType()).isEqualTo("EXPRESS");
        assertThat(c.getValue().packages())
                .containsExactly(
                        new PaymentShippingApi.ShippingPackage("SF001", "SF", "保温杯*2", "+86-138****1234", "O1"),
                        new PaymentShippingApi.ShippingPackage("YD002", "YD", "保温杯*2", "+86-138****1234", "O2"));
    }

    /** 超过 15 个包裹时轮流取：排在后面的商家也要有包裹，否则微信会当他没发货（iteration-5 #1072）。 */
    @Test
    void everySubOrderKeepsAPackageWhenThereAreTooMany() {
        List<PaymentShippingApi.ShippingPackage> all = new java.util.ArrayList<>();
        for (int i = 0; i < 20; i++) {
            all.add(new PaymentShippingApi.ShippingPackage("A" + i, "SF", "x", null, "O1"));
        }
        all.add(new PaymentShippingApi.ShippingPackage("B0", "SF", "x", null, "O2"));

        assertThat(WechatShippingListener.limit(all))
                .hasSize(15)
                .extracting(PaymentShippingApi.ShippingPackage::trackingNo)
                .contains("A0", "A13", "B0")
                .doesNotContain("A14");
    }

    @Test
    void instantDeliveryIsRegisteredAsSameCityWithoutCarrier() {
        TradeOrderRow o = order("O1", FulfillmentType.PHYSICAL, "SHIPPED");
        o.shipMode = "INSTANT";
        OrderItemRow line = item();
        line.quantity = java.math.BigDecimal.ONE;
        when(orders.ordersOf("P1")).thenReturn(List.of(o));
        when(orders.itemsOf("O1")).thenReturn(List.of(line));
        when(fulfillment.listDeliveries("O1"))
                .thenReturn(List.of(delivery("D1", "O1", "NORMAL", DeliveryStatus.SHIPPED)));

        listener.request("P1");

        ArgumentCaptor<PaymentShippingApi.ShippingUploadRequest> c =
                ArgumentCaptor.forClass(PaymentShippingApi.ShippingUploadRequest.class);
        verify(shipping).requestShippingUpload(c.capture());
        assertThat(c.getValue().logisticsType()).isEqualTo("SAME_CITY");
        assertThat(c.getValue().packages())
                .containsExactly(new PaymentShippingApi.ShippingPackage(null, null, "保温杯*1", null));
    }

    @Test
    void pickedUpOrdersAreRegisteredAsPickupWithoutCarrier() {
        TradeOrderRow o = order("O1", FulfillmentType.PHYSICAL, "SHIPPED");
        o.shipMode = "PICKUP";
        OrderItemRow line = item();
        line.quantity = java.math.BigDecimal.ONE;
        when(orders.ordersOf("P1")).thenReturn(List.of(o));
        when(orders.itemsOf("O1")).thenReturn(List.of(line));
        when(fulfillment.listDeliveries("O1"))
                .thenReturn(List.of(delivery("D1", "O1", "NORMAL", DeliveryStatus.DELIVERED)));

        listener.request("P1");

        ArgumentCaptor<PaymentShippingApi.ShippingUploadRequest> c =
                ArgumentCaptor.forClass(PaymentShippingApi.ShippingUploadRequest.class);
        verify(shipping).requestShippingUpload(c.capture());
        assertThat(c.getValue().logisticsType()).isEqualTo("PICKUP");
        assertThat(c.getValue().packages())
                .containsExactly(new PaymentShippingApi.ShippingPackage(null, null, "保温杯*1", null));
    }

    @Test
    void waitsWhileAnotherPhysicalSubOrderIsStillUnshipped() {
        when(orders.ordersOf("P1"))
                .thenReturn(List.of(
                        order("O1", FulfillmentType.PHYSICAL, "SHIPPED"),
                        order("O2", FulfillmentType.PHYSICAL, "WAIT_SHIP")));
        when(orders.itemsOf("O1")).thenReturn(List.of(item()));
        when(fulfillment.listDeliveries("O1"))
                .thenReturn(List.of(delivery("D1", "O1", "NORMAL", DeliveryStatus.SHIPPED)));
        when(fulfillment.listPackages("O1")).thenReturn(List.of(pkg("D1", Direction.OUTBOUND, "SF", "SF001")));
        when(fulfillment.listDeliveries("O2"))
                .thenReturn(List.of(delivery("D2", "O2", "NORMAL", DeliveryStatus.LABELED)));

        listener.request("P1");

        verify(shipping, never()).requestShippingUpload(any());
    }

    @Test
    void ordersWithoutATrackedPackageAreNotRegistered() {
        when(orders.ordersOf("P1")).thenReturn(List.of(order("O1", FulfillmentType.PHYSICAL, "SHIPPED")));
        when(fulfillment.listDeliveries("O1"))
                .thenReturn(List.of(delivery("D1", "O1", "NORMAL", DeliveryStatus.SHIPPED)));
        when(fulfillment.listPackages("O1")).thenReturn(List.of());

        listener.request("P1");

        verify(shipping, never()).requestShippingUpload(any());
    }

    private static FulfillmentApi.VirtualOrderState virtual(String orderNo, FulfillmentType type, boolean issued) {
        return new FulfillmentApi.VirtualOrderState(
                orderNo, type, issued ? "SUCCEEDED" : "PENDING", issued, false, false, 1, null, 3);
    }

    private static OrderItemRow item(String title, String qty) {
        OrderItemRow i = new OrderItemRow();
        i.itemId = 21L;
        i.title = title;
        i.quantity = new java.math.BigDecimal(qty);
        return i;
    }

    @Test
    void pureVirtualParentIsRegisteredAsVirtualDeliveryOnceEveryVirtualSubOrderIsIssued() {
        when(orders.ordersOf("P1"))
                .thenReturn(List.of(
                        order("O1", FulfillmentType.VOUCHER, "SHIPPED"),
                        order("O2", FulfillmentType.CREDENTIAL, "WAIT_SHIP"),
                        order("O3", FulfillmentType.PHYSICAL, "CLOSED")));
        when(fulfillment.virtualState("O1")).thenReturn(virtual("O1", FulfillmentType.VOUCHER, true));
        when(fulfillment.virtualState("O2")).thenReturn(virtual("O2", FulfillmentType.CREDENTIAL, true));
        when(orders.itemsOf("O1")).thenReturn(List.of(item("洗车次卡", "1.000")));
        when(orders.itemsOf("O2")).thenReturn(List.of(item("视频会员月卡", "2")));
        when(shipping.requestShippingUpload(any())).thenReturn(PaymentShippingApi.RequestOutcome.REQUESTED);

        listener.requestVirtual("P1");

        ArgumentCaptor<PaymentShippingApi.ShippingUploadRequest> c =
                ArgumentCaptor.forClass(PaymentShippingApi.ShippingUploadRequest.class);
        verify(shipping).requestShippingUpload(c.capture());
        assertThat(c.getValue().parentOrderNo()).isEqualTo("P1");
        assertThat(c.getValue().logisticsType()).isEqualTo("VIRTUAL");
        assertThat(c.getValue().packages())
                .containsExactly(new PaymentShippingApi.ShippingPackage(null, null, "洗车次卡*1；视频会员月卡*2", null));
    }

    @Test
    void virtualWaitsWhileAnotherVirtualSubOrderIsNotIssued() {
        when(orders.ordersOf("P1"))
                .thenReturn(List.of(
                        order("O1", FulfillmentType.VOUCHER, "SHIPPED"),
                        order("O2", FulfillmentType.CREDENTIAL, "WAIT_SHIP")));
        when(fulfillment.virtualState("O1")).thenReturn(virtual("O1", FulfillmentType.VOUCHER, true));
        when(fulfillment.virtualState("O2")).thenReturn(virtual("O2", FulfillmentType.CREDENTIAL, false));
        when(orders.itemsOf("O1")).thenReturn(List.of(item("洗车次卡", "1")));

        listener.requestVirtual("P1");

        verify(shipping, never()).requestShippingUpload(any());
    }

    @Test
    void mixedParentIsLeftToTheExpressPath() {
        when(orders.ordersOf("P1"))
                .thenReturn(List.of(order("O1", FulfillmentType.VOUCHER, "SHIPPED"), order("O2", null, "WAIT_SHIP")));
        when(fulfillment.virtualState("O1")).thenReturn(virtual("O1", FulfillmentType.VOUCHER, true));

        listener.requestVirtual("P1");

        verify(shipping, never()).requestShippingUpload(any());
    }

    @Test
    void closingTheLastUnshippedSubOrderRegistersTheOnesAlreadyShipped() {
        when(orders.ordersOf("P1"))
                .thenReturn(List.of(
                        order("O1", FulfillmentType.PHYSICAL, "SHIPPED"),
                        order("O2", FulfillmentType.PHYSICAL, "CLOSED")));
        when(orders.itemsOf("O1")).thenReturn(List.of(item()));
        when(fulfillment.listDeliveries("O1"))
                .thenReturn(List.of(delivery("D1", "O1", "NORMAL", DeliveryStatus.SHIPPED)));
        when(fulfillment.listPackages("O1")).thenReturn(List.of(pkg("D1", Direction.OUTBOUND, "SF", "SF001")));

        listener.requestAfterClose("P1");

        ArgumentCaptor<PaymentShippingApi.ShippingUploadRequest> c =
                ArgumentCaptor.forClass(PaymentShippingApi.ShippingUploadRequest.class);
        verify(shipping).requestShippingUpload(c.capture());
        assertThat(c.getValue().logisticsType()).isEqualTo("EXPRESS");
        assertThat(c.getValue().packages())
                .containsExactly(
                        new PaymentShippingApi.ShippingPackage("SF001", "SF", "保温杯*2", "+86-138****1234", "O1"));
    }

    @Test
    void closingASubOrderWaitsWhileAnotherIsNotFullyShipped() {
        when(orders.ordersOf("P1"))
                .thenReturn(List.of(
                        order("O1", FulfillmentType.PHYSICAL, "WAIT_SHIP"),
                        order("O2", FulfillmentType.PHYSICAL, "CLOSED")));
        when(orders.itemsOf("O1")).thenReturn(List.of(item()));
        when(fulfillment.listDeliveries("O1"))
                .thenReturn(List.of(delivery("D1", "O1", "NORMAL", DeliveryStatus.SHIPPED)));
        when(fulfillment.listPackages("O1")).thenReturn(List.of(pkg("D1", Direction.OUTBOUND, "SF", "SF001")));

        listener.requestAfterClose("P1");

        verify(shipping, never()).requestShippingUpload(any());
    }

    @Test
    void closingTheOnlyPhysicalSubOrderFallsBackToVirtualDelivery() {
        when(orders.ordersOf("P1"))
                .thenReturn(List.of(
                        order("O1", FulfillmentType.VOUCHER, "SHIPPED"),
                        order("O2", FulfillmentType.PHYSICAL, "CLOSED")));
        when(fulfillment.virtualState("O1")).thenReturn(virtual("O1", FulfillmentType.VOUCHER, true));
        when(orders.itemsOf("O1")).thenReturn(List.of(item("洗车次卡", "1")));

        listener.requestAfterClose("P1");

        ArgumentCaptor<PaymentShippingApi.ShippingUploadRequest> c =
                ArgumentCaptor.forClass(PaymentShippingApi.ShippingUploadRequest.class);
        verify(shipping).requestShippingUpload(c.capture());
        assertThat(c.getValue().logisticsType()).isEqualTo("VIRTUAL");
    }

    @Test
    void closingEverySubOrderRegistersNothing() {
        when(orders.ordersOf("P1")).thenReturn(List.of(order("O1", FulfillmentType.PHYSICAL, "CLOSED")));

        listener.requestAfterClose("P1");

        verify(shipping, never()).requestShippingUpload(any());
    }
}
