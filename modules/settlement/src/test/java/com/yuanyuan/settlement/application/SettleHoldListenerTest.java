package com.yuanyuan.settlement.application;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.common.model.CooperationMode;
import com.yuanyuan.events.aftersale.AftersaleClosed;
import com.yuanyuan.events.aftersale.AftersaleCreated;
import com.yuanyuan.events.aftersale.AftersaleRefunded;
import com.yuanyuan.events.aftersale.AftersaleReshipped;
import com.yuanyuan.events.payment.DisputeClosed;
import com.yuanyuan.events.payment.DisputeOpened;
import com.yuanyuan.events.trade.OrderClosed;
import com.yuanyuan.events.trade.OrderCompleted;
import com.yuanyuan.settlement.infrastructure.RecognitionMapper;
import com.yuanyuan.settlement.infrastructure.RecognitionMapper.RecognitionRow;
import com.yuanyuan.settlement.infrastructure.SellerBillMapper;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 暂停放款（iteration-5 #1064）：售后与拒付只影响第三方商家的订单；处理完自动解除，拒付败诉不自动解除。 */
class SettleHoldListenerTest {

    static final Instant NOW = Instant.parse("2026-12-10T00:00:00Z");
    static final LocalDateTime LOCAL = LocalDateTime.ofInstant(NOW, ZoneOffset.UTC);
    static final long SELF = 1;
    static final long THIRD = 9;

    final SellerBillMapper bills = mock(SellerBillMapper.class);
    final RecognitionMapper recognitions = mock(RecognitionMapper.class);
    final ClearingService clearing = mock(ClearingService.class);
    final SettleHoldListener listener = new SettleHoldListener(
            bills, recognitions, clearing, mock(IdGenerator.class), Clock.fixed(NOW, ZoneOffset.UTC));

    @BeforeEach
    void orders() {
        RecognitionRow third = row(CooperationMode.CONSIGNMENT);
        RecognitionRow self = row(CooperationMode.SELF);
        when(recognitions.find("S-third")).thenReturn(third);
        when(recognitions.lock("S-third")).thenReturn(third);
        when(recognitions.find("S-self")).thenReturn(self);
        when(recognitions.listByParent("P-mixed")).thenReturn(List.of(self, third));
        when(recognitions.listByParent("P-self")).thenReturn(List.of(self));
    }

    @Test
    void aftersaleHoldsUntilRefundedOrReshipped() {
        listener.on(created(THIRD));
        verify(bills).openHold(anyLong(), eq("AFTERSALE"), eq("AS1"), eq("S-third"), eq(""), eq(LOCAL));
        listener.on(refunded(THIRD));
        verifyReleased("AFTERSALE", "AS1", "S-third", "", "REFUNDED");
        listener.on(reshipped(THIRD));
        verifyReleased("AFTERSALE", "AS1", "S-third", "", "RESHIPPED");
    }

    @Test
    void selfOperatedAftersalesAreIgnored() {
        listener.on(created(SELF));
        listener.on(refunded(SELF));
        listener.on(reshipped(SELF));
        verifyNoInteractions(bills);
    }

    @Test
    void closedAftersaleReleasesTheHoldOrRecordsItForALateCreation() {
        when(bills.releaseHoldByRef(eq("AFTERSALE"), eq("AS1"), eq("CLOSED"), isNull(), any()))
                .thenReturn(1, 0, 0);
        listener.on(closedAftersale("S-third"));
        verify(bills, never()).releaseHold(anyLong(), any(), any(), any(), any(), any(), any());
        listener.on(closedAftersale("S-self"));
        verify(bills, never()).releaseHold(anyLong(), any(), any(), any(), any(), any(), any());
        listener.on(closedAftersale("S-third"));
        verifyReleased("AFTERSALE", "AS1", "S-third", "", "CLOSED");
    }

    @Test
    void disputeHoldsMixedOrdersAndOnlyAWinReleasesThem() {
        listener.on(disputeOpened("P-self"));
        listener.on(disputeOpened(null));
        verify(bills, never()).openHold(anyLong(), any(), any(), any(), any(), any());
        listener.on(disputeOpened("P-mixed"));
        verify(bills).openHold(anyLong(), eq("DISPUTE"), eq("D1"), eq(""), eq("P-mixed"), eq(LOCAL));

        listener.on(disputeClosed("LOST"));
        verify(bills, never()).releaseHold(anyLong(), any(), any(), any(), any(), any(), any());
        listener.on(disputeClosed("WON"));
        verifyReleased("DISPUTE", "D1", "", "P-mixed", "WON");
    }

    @Test
    void ordersWithoutDeliveryAreScheduledWhenTheyEnd() {
        Instant done = NOW.minusSeconds(3600);
        listener.on(completed("S-third", THIRD, done));
        verify(clearing).schedule("S-third", LocalDateTime.ofInstant(done, ZoneOffset.UTC));
        listener.on(closedOrder(true));
        verify(clearing).schedule("S-third", LOCAL);
    }

    @Test
    void unpaidAndSelfOperatedOrdersAreNotScheduled() {
        listener.on(closedOrder(false));
        listener.on(completed("S-self", SELF, null));
        verify(clearing, never()).schedule(anyString(), any());
    }

    private void verifyReleased(String type, String ref, String orderNo, String parent, String reason) {
        verify(bills).releaseHold(anyLong(), eq(type), eq(ref), eq(orderNo), eq(parent), eq(reason), eq(LOCAL));
    }

    private static RecognitionRow row(CooperationMode mode) {
        RecognitionRow r = new RecognitionRow();
        r.cooperationMode = mode;
        return r;
    }

    private static AftersaleCreated created(long seller) {
        return new AftersaleCreated(
                "e",
                "AS1",
                NOW,
                "AS1",
                "S-third",
                "P",
                1,
                seller,
                "REFUND",
                "BUYER",
                null,
                null,
                null,
                List.of(),
                null,
                "us.retail");
    }

    private static AftersaleRefunded refunded(long seller) {
        return new AftersaleRefunded(
                "e",
                "AS1",
                NOW,
                "AS1",
                "S-third",
                "P",
                1,
                seller,
                "R1",
                Money.usd("1"),
                null,
                null,
                List.of(),
                null,
                null,
                null,
                null,
                false,
                List.of(),
                List.of(),
                "REFUND",
                null,
                false,
                null,
                null,
                "us.retail");
    }

    private static AftersaleReshipped reshipped(long seller) {
        return new AftersaleReshipped(
                "e", "AS1", NOW, "AS1", "S-third", 1, seller, "DL1", List.of(), null, null, "us.retail");
    }

    private static AftersaleClosed closedAftersale(String orderNo) {
        return new AftersaleClosed("e", "AS1", NOW, "AS1", orderNo, 1, "BUYER_CANCEL", "us.retail");
    }

    private static DisputeOpened disputeOpened(String parent) {
        return new DisputeOpened(
                "e", "D1", NOW, "D1", "PAY1", parent, "T1", Money.usd("1"), "fraud", null, 1L, "us.retail");
    }

    private static DisputeClosed disputeClosed(String outcome) {
        return new DisputeClosed("e", "D1", NOW, "D1", "PAY1", "P-mixed", "T1", outcome, Money.usd("1"), "us.retail");
    }

    private static OrderCompleted completed(String orderNo, long seller, Instant at) {
        return new OrderCompleted("e", orderNo, NOW, "P", 1, seller, "AUTO", at, null, null, List.of(), "us.retail");
    }

    private static OrderClosed closedOrder(boolean paid) {
        return new OrderClosed("e", "S-third", NOW, "P", 1, THIRD, "CANCEL", paid, List.of(), "us.retail");
    }
}
