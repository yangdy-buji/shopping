package com.yuanyuan.fulfillment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.channel.logistics.api.InstantDeliveryApi;
import com.yuanyuan.channel.logistics.api.InstantDeliveryApi.Cancelled;
import com.yuanyuan.channel.logistics.api.InstantDeliveryApi.Dispatched;
import com.yuanyuan.channel.logistics.api.InstantDeliveryApi.Lookup;
import com.yuanyuan.channel.logistics.api.InstantDeliveryApi.Quote;
import com.yuanyuan.channel.logistics.api.InstantDeliveryApi.Quotes;
import com.yuanyuan.channel.logistics.api.InstantDeliveryApi.Unavailable;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.event.ConsumedEventGuard;
import com.yuanyuan.events.channel.logistics.ChannelInstantDeliveryEvent;
import com.yuanyuan.events.fulfillment.ShippingLabelCharged;
import com.yuanyuan.fulfillment.api.FulfillmentApi.PostalAddressDto;
import com.yuanyuan.fulfillment.api.InstantDeskApi.DeskCommand;
import com.yuanyuan.fulfillment.infrastructure.DeliveryItemRow;
import com.yuanyuan.fulfillment.infrastructure.DeliveryOrderRow;
import com.yuanyuan.fulfillment.infrastructure.InstantDispatchMapper;
import com.yuanyuan.fulfillment.infrastructure.InstantDispatchRow;
import com.yuanyuan.fulfillment.infrastructure.InstantOrderMapper;
import com.yuanyuan.fulfillment.infrastructure.InstantOrderRow;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.merchant.api.MerchantApi.PickupSettings;
import com.yuanyuan.merchant.api.MerchantApi.StorePlace;
import com.yuanyuan.merchant.api.MerchantApi.StoreView;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Currency;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

/** 叫骑手的状态推进（cn-#170）：结果不明不重叫、推送先到或乱序、撤回与取消的先后、费用记账。行对象就是“库”，mapper 只返回它们。 */
class InstantRidersTest {

    private static final Currency CNY = com.yuanyuan.common.site.SiteContext.currency();

    private final StoreFixture f = new StoreFixture();
    private final InstantOrderMapper orders = mock(InstantOrderMapper.class);
    private final InstantDispatchMapper dispatches = mock(InstantDispatchMapper.class);
    private final InstantDeliveryApi couriers = mock(InstantDeliveryApi.class);
    private final MerchantApi merchants = mock(MerchantApi.class);
    private final ShipmentProgress progress = mock(ShipmentProgress.class);
    private final DeliveryIntercepts intercepts = mock(DeliveryIntercepts.class);
    private final ConsumedEventGuard guard = mock(ConsumedEventGuard.class);
    private final InstantDispatchStore store = new InstantDispatchStore(orders, dispatches, f.store);
    private final InstantRiders riders =
            new InstantRiders(f.store, store, couriers, merchants, progress, intercepts, guard, f.txManager);
    private final InstantDesk desk = new InstantDesk(f.store, store, riders, progress, couriers);
    private final DeskCommand cmd = new DeskCommand(1L, "D1", 7L);

    private final DeliveryOrderRow d = new DeliveryOrderRow();
    private final InstantOrderRow io = new InstantOrderRow();
    private final List<InstantDispatchRow> calls = new ArrayList<>();

    @BeforeEach
    void setUp() {
        d.deliveryNo = "D1";
        d.orderNo = "O1";
        d.sellerId = 1L;
        d.buyerId = 9L;
        d.bizCode = "";
        d.shipMode = "INSTANT";
        d.status = "READY_FOR_RIDER";
        d.riskHold = false;
        when(f.cipher.encrypt(any())).thenAnswer(i -> i.getArgument(0));
        when(f.cipher.decrypt(any())).thenAnswer(i -> i.getArgument(0));
        d.receiverSnapshot = f.store.encrypt(
                new PostalAddressDto(
                        "王五",
                        null,
                        "文一西路 2 号",
                        null,
                        "杭州市",
                        "浙江省",
                        null,
                        "CN",
                        "13800000000",
                        "余杭区",
                        "330110",
                        new BigDecimal("119.978"),
                        new BigDecimal("30.283")),
                null);
        io.id = 1L;
        io.deliveryNo = "D1";
        io.orderNo = "O1";
        io.sellerId = 1L;
        io.buyerId = 9L;
        io.storeId = 5L;
        io.storeName = "余杭店";
        io.packageCount = 1;
        io.dispatchSeq = 0;
        io.redial = false;
        DeliveryItemRow item = new DeliveryItemRow();
        item.itemId = 11L;
        item.title = "保温杯";
        item.quantity = new BigDecimal("2");
        item.shippedQuantity = BigDecimal.ZERO;
        item.interceptedQuantity = BigDecimal.ZERO;
        item.weightLb = new BigDecimal("3");
        item.payAmount = new BigDecimal("40");
        item.currency = CNY.getCurrencyCode();
        when(f.deliveries.selectOne(any())).thenReturn(d);
        when(f.deliveryItems.selectList(any())).thenReturn(List.of(item));
        when(orders.selectOne(any())).thenReturn(io);
        when(dispatches.selectOne(any())).thenAnswer(i -> calls.isEmpty() ? null : calls.getLast());
        when(dispatches.insert(any(InstantDispatchRow.class))).thenAnswer(i -> {
            calls.add(i.getArgument(0));
            return 1;
        });
        // 第一条查询取到期的，第二条取没人接单的
        when(dispatches.selectList(any())).thenAnswer(i -> List.of());
        StoreView shop = mock(StoreView.class);
        PickupSettings pickup = new PickupSettings(
                null,
                null,
                3L,
                true,
                true,
                30,
                null,
                null,
                null,
                new StorePlace(new BigDecimal("119.97"), new BigDecimal("30.24"), null));
        when(shop.name()).thenReturn("余杭店");
        when(shop.address()).thenReturn("文一西路 1 号");
        when(shop.phone()).thenReturn("0571-3");
        when(shop.pickup()).thenReturn(pickup);
        when(merchants.getStores(any())).thenReturn(List.of(shop));
        when(progress.insertUntrackedPackage(any(), anyString(), any())).thenReturn("P1");
        when(progress.shipPackage(anyString(), any())).thenAnswer(i -> {
            d.status = "SHIPPED";
            return true;
        });
        when(guard.firstTime(anyString(), anyString())).thenReturn(true);
        quotes(new Quote("DADA", cny("15"), 3000, "q1"), new Quote("SF_INTRA_CITY", cny("12.5"), 3000, "q2"));
        answer(Dispatched.Result.ACCEPTED, null);
    }

    @Test
    void picksTheCheapestCourierAndWaitsForARider() {
        store.call(io);
        act();

        ArgumentCaptor<InstantDeliveryApi.DispatchCommand> c =
                ArgumentCaptor.forClass(InstantDeliveryApi.DispatchCommand.class);
        verify(couriers).dispatch(c.capture());
        assertThat(c.getValue().deliveryNo()).isEqualTo("D1-1");
        assertThat(c.getValue().courier()).isEqualTo("SF_INTRA_CITY");
        assertThat(c.getValue().parcel().weightKg()).isEqualByComparingTo("2.72");
        assertThat(c.getValue().parcel().items()).containsExactly(new InstantDeliveryApi.Item("保温杯", 2, cny("20.00")));
        assertThat(io.riderStatus).isEqualTo("PENDING");
        assertThat(call().providerOrderNo).isEqualTo("K1");
    }

    @Test
    void unknownOutcomeIsNeverCalledAgainUntilTheStoreConfirms() {
        answer(Dispatched.Result.UNKNOWN, null);
        store.call(io);
        act();
        assertThat(io.riderStatus).isEqualTo("UNKNOWN");
        assertThat(io.attention).isEqualTo("CALL_UNKNOWN");
        assertThat(call().nextActionAt).isNull();
        assertThatThrownBy(() -> desk.redial(cmd)).isInstanceOf(BizException.class);
        assertThatThrownBy(() -> desk.recordDelivered(cmd, "自己送的")).isInstanceOf(BizException.class);

        desk.confirmNoRider(cmd, "已电话核实");
        assertThat(io.riderStatus).isEqualTo("FAILED");
        desk.redial(cmd);
        assertThat(io.dispatchNo).isEqualTo("D1-2");
        verify(couriers, times(1)).dispatch(any());
    }

    @Test
    void latePushSettlesAnUnknownOutcome() {
        answer(Dispatched.Result.UNKNOWN, null);
        store.call(io);
        act();
        push("ACCEPTED", 10, null);
        assertThat(io.attention).isNull();
        assertThat(call().providerOrderNo).isEqualTo("K1");
        // 乱序：更早的推送不改状态；骑手取消后重新派单是倒退，要照实记
        push("PENDING", 5, null);
        assertThat(io.riderStatus).isEqualTo("ACCEPTED");
        push("PENDING", 20, null);
        assertThat(io.riderStatus).isEqualTo("PENDING");
    }

    @Test
    void crashedCallCountsAsUnknown() {
        store.call(io);
        call().status = "SENDING";
        act();
        assertThat(io.riderStatus).isEqualTo("UNKNOWN");
        verify(couriers, never()).dispatch(any());
    }

    @Test
    void keepsAskingWithoutCapacityButStopsOnHopelessOrExpensiveQuotes() {
        when(couriers.quote(any(), any()))
                .thenReturn(new Quotes(true, List.of(), List.of(new Unavailable("DADA", "NO_COURIER"))));
        store.call(io);
        act();
        assertThat(io.riderStatus).isEqualTo("CALLING");
        assertThat(call().reason).isEqualTo("NO_COURIER");
        when(couriers.quote(any(), any())).thenReturn(new Quotes(false, List.of(), List.of()));
        act();
        assertThat(io.riderStatus).isEqualTo("CALLING");

        when(couriers.quote(any(), any()))
                .thenReturn(new Quotes(true, List.of(), List.of(new Unavailable("DADA", "OVERWEIGHT"))));
        act();
        assertThat(io.attention).isEqualTo("CALL_FAILED");
        assertThat(call().reason).isEqualTo("OVERWEIGHT");

        desk.redial(cmd);
        quotes(new Quote("DADA", cny("50.01"), 3000, null));
        act();
        assertThat(call().reason).isEqualTo("TOO_EXPENSIVE");
        verify(couriers, never()).dispatch(any());
    }

    @Test
    void retriesWithTheSameNumberOnlyWhenTheRequestNeverTookEffect() {
        answer(Dispatched.Result.RETRY, "RATE_LIMITED");
        store.call(io);
        act();
        assertThat(io.riderStatus).isEqualTo("CALLING");
        assertThat(io.dispatchNo).isEqualTo("D1-1");
        answer(Dispatched.Result.REJECTED, "INSUFFICIENT_BALANCE");
        act();
        assertThat(io.attention).isEqualTo("CALL_FAILED");
        assertThat(call().reason).isEqualTo("INSUFFICIENT_BALANCE");
    }

    @Test
    void heldOrRefundingOrdersAreNotCalled() {
        store.call(io);
        d.disputeHold = "DP1";
        act();
        assertThat(io.riderStatus).isEqualTo("CALLING");
        d.disputeHold = null;
        io.refundRequestedAt = f.store.nowLdt();
        act();
        assertThat(call().nextActionAt).isNull();
        verify(couriers, never()).quote(any(), any());

        desk.resume("D1"); // 退款没做成：继续叫
        assertThat(io.refundRequestedAt).isNull();
        assertThat(call().nextActionAt).isNotNull();
    }

    @Test
    void buyerCancelWaitsForTheRecall() {
        accepted();
        assertThat(store.deferCancel("AS1", List.of(d))).isTrue();
        when(couriers.cancel(any())).thenReturn(new Cancelled(Cancelled.Result.UNKNOWN, null, null));
        act();
        verify(intercepts, never()).resolveShelfCheck(anyString(), any(Boolean.class));
        when(couriers.cancel(any())).thenReturn(new Cancelled(Cancelled.Result.CANCELLED, cny("2"), null));
        act();
        verify(intercepts).resolveShelfCheck("AS1", true);
        assertThat(io.cancelAftersaleNo).isNull();
        // 违约金记成本
        ArgumentCaptor<Object> e = ArgumentCaptor.forClass(Object.class);
        verify(f.publisher).publishEvent(e.capture());
        assertThat(e.getValue()).isInstanceOfSatisfying(ShippingLabelCharged.class, v -> {
            assertThat(v.amount()).isEqualTo(cny("2"));
            assertThat(v.chargeType()).isEqualTo("PURCHASE");
        });
    }

    @Test
    void buyerCancelLosesToARiderWhoAlreadyHasTheParcel() {
        accepted();
        store.deferCancel("AS1", List.of(d));
        when(couriers.cancel(any())).thenReturn(new Cancelled(Cancelled.Result.REFUSED, null, "TOO_LATE"));
        when(couriers.query("K1")).thenReturn(new Lookup(Lookup.Found.RETRY, null));
        act();
        assertThat(d.status).isEqualTo("SHIPPED");
        verify(intercepts).resolveShelfCheck("AS1", false);
    }

    @Test
    void cancelBeforeTheCallNeedsNoRecallAndCancelDuringTheCallIsRecalledAfterwards() {
        store.call(io);
        assertThat(store.deferCancel("AS1", List.of(d))).isFalse();
        assertThat(io.riderStatus).isEqualTo("CANCELLED");

        desk.redial(cmd);
        call().status = "SENDING";
        assertThat(store.deferCancel("AS2", List.of(d))).isTrue();
        push("PENDING", 5, null);
        when(couriers.cancel(any())).thenReturn(new Cancelled(Cancelled.Result.CANCELLED, null, null));
        act();
        verify(intercepts).resolveShelfCheck("AS2", true);
    }

    @Test
    void redialRecallsTheCurrentRiderFirst() {
        accepted();
        desk.redial(cmd);
        assertThat(io.dispatchNo).isEqualTo("D1-1");
        when(couriers.cancel(any())).thenReturn(new Cancelled(Cancelled.Result.REFUSED, null, "OTHER"));
        when(couriers.query("K1")).thenReturn(new Lookup(Lookup.Found.FOUND, delivery("ACCEPTED")));
        act();
        assertThat(io.attention).isEqualTo("RECALL_REFUSED");
        when(couriers.cancel(any())).thenReturn(new Cancelled(Cancelled.Result.CANCELLED, null, null));
        act();
        assertThat(io.dispatchNo).isEqualTo("D1-2");
        assertThat(io.riderStatus).isEqualTo("CALLING");
        assertThat(io.attention).isNull();
    }

    @Test
    void deliveredWithoutAPickupPushStillShipsOnceAndBooksLateFees() {
        accepted();
        push("DELIVERED", 30, null);
        verify(progress).shipPackage(eq("P1"), any());
        verify(progress).deliverUntracked(eq(d), any());
        d.status = "DELIVERED";
        push(null, 40, cny("12.5"));
        push(null, 50, cny("13"));
        assertThat(call().bookedCost).isEqualByComparingTo("13");
        ArgumentCaptor<Object> e = ArgumentCaptor.forClass(Object.class);
        verify(f.publisher, times(2)).publishEvent(e.capture());
        assertThat(((ShippingLabelCharged) e.getValue()).amount()).isEqualTo(cny("0.50"));
        assertThat(((ShippingLabelCharged) e.getValue()).chargeType()).isEqualTo("ADJUSTMENT");
    }

    @Test
    void pollFillsInLostPushesAndFailuresOnTheWayNeedAttention() {
        accepted();
        when(couriers.query("K1")).thenReturn(new Lookup(Lookup.Found.FOUND, delivery("DELIVERING")));
        act();
        assertThat(d.status).isEqualTo("SHIPPED");
        when(couriers.query("K1")).thenReturn(new Lookup(Lookup.Found.RETRY, null));
        act();
        assertThat(io.riderStatus).isEqualTo("DELIVERING");
        push("FAILED", 60, null);
        assertThat(io.attention).isEqualTo("FAILED_ON_WAY");
        desk.recordDelivered(cmd, "门店补送");
        assertThat(io.attention).isNull();
        verify(progress).deliverUntracked(eq(d), any());
    }

    @Test
    void riderForAClosedOrderRaisesAnAlert() {
        accepted();
        push("CANCELLED", 10, null);
        assertThat(io.attention).isEqualTo("RIDER_CANCELLED");
        d.status = "INTERCEPTED";
        push("ACCEPTED", 20, null);
        assertThat(io.attention).isEqualTo("EXTRA_RIDER");
    }

    @Test
    void remindsTheStoreWhenNobodyTakesTheOrder() {
        store.call(io);
        call().status = "PENDING";
        when(dispatches.selectList(any())).thenReturn(List.of(), List.of(call()));
        riders.run(10);
        assertThat(io.attention).isEqualTo("NO_RIDER");
        verify(f.publisher).publishEvent(any(com.yuanyuan.events.fulfillment.InstantRiderDelayed.class));
    }

    @Test
    void storeCanDeliverItselfOnceNoRiderIsActive() {
        accepted();
        assertThatThrownBy(() -> desk.recordDelivered(cmd, "自己送的")).isInstanceOf(BizException.class);
        push("CANCELLED", 10, null);
        desk.recordDelivered(cmd, "自己送的");
        verify(progress).shipPackage(eq("P1"), any());
        verify(progress).deliverUntracked(eq(d), any());
    }

    @Test
    void storeStopsCallingToDeliverItself() {
        store.call(io);
        desk.stopRider(cmd); // 还没叫到：马上停
        assertThat(io.riderStatus).isEqualTo("FAILED");
        desk.stopRider(cmd); // 重复点没有影响
        desk.redial(cmd);
        act();
        push("ACCEPTED", 1, null);
        desk.stopRider(cmd); // 已有骑手：先撤回，成功后不再自动叫
        when(couriers.cancel(any())).thenReturn(new Cancelled(Cancelled.Result.CANCELLED, null, null));
        act();
        assertThat(io.dispatchNo).isEqualTo("D1-2");
        assertThat(io.riderStatus).isEqualTo("CANCELLED");
        desk.recordDelivered(cmd, "自己送的");
        verify(progress).deliverUntracked(eq(d), any());
    }

    private void accepted() {
        store.call(io);
        act();
        push("ACCEPTED", 1, null);
        assertThat(io.riderStatus).isEqualTo("ACCEPTED");
    }

    private void act() {
        ReflectionTestUtils.invokeMethod(riders, "act", call());
    }

    private InstantDispatchRow call() {
        return calls.getLast();
    }

    private void push(String status, int seconds, Money cost) {
        Instant at = f.clock.instant().plusSeconds(seconds);
        riders.on(new ChannelInstantDeliveryEvent(
                "e" + seconds,
                "x",
                at,
                "kdniao-instant",
                "c",
                "K1",
                call().dispatchNo,
                status,
                null,
                cost,
                null,
                null,
                at,
                1L,
                "vsshop.2c"));
    }

    private void quotes(Quote... q) {
        when(couriers.quote(any(), any())).thenReturn(new Quotes(true, List.of(q), List.of()));
    }

    private void answer(Dispatched.Result r, String reason) {
        when(couriers.dispatch(any()))
                .thenReturn(new Dispatched(
                        r, "kdniao-instant", r == Dispatched.Result.ACCEPTED ? "K1" : null, reason, null));
    }

    private static InstantDeliveryApi.Delivery delivery(String status) {
        return new InstantDeliveryApi.Delivery("K1", status, null, null, null, null, null);
    }

    private static Money cny(String v) {
        return Money.of(v, CNY);
    }
}
