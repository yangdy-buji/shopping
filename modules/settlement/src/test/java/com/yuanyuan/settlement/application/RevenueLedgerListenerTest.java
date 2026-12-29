package com.yuanyuan.settlement.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.event.ConsumedEventGuard;
import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.events.fulfillment.OrderDelivered;
import com.yuanyuan.events.fulfillment.OrderShipped;
import com.yuanyuan.settlement.infrastructure.RecognitionMapper;
import com.yuanyuan.settlement.infrastructure.RecognitionMapper.RecognitionRow;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.Test;

/** 收入确认时点锁定（变更 iteration-3 #102）：首个发货 / 签收事件到达时按开关锁定，之后切换开关不影响已锁定的子单。 */
class RevenueLedgerListenerTest {

    final Map<String, String> config = new ConcurrentHashMap<>();
    final SysConfig sys = key -> Optional.ofNullable(config.get(key));
    final RecognitionMapper mapper = mock(RecognitionMapper.class);
    final LedgerService ledger = mock(LedgerService.class);
    final ConsumedEventGuard guard = mock(ConsumedEventGuard.class);
    final RevenueLedgerListener listener = new RevenueLedgerListener(
            ledger,
            mapper,
            guard,
            sys,
            Clock.fixed(Instant.parse("2026-12-01T00:00:00Z"), ZoneOffset.UTC),
            mock(ClearingService.class));

    RecognitionRow row() {
        RecognitionRow r = new RecognitionRow();
        r.orderNo = "S1";
        r.sellerId = 1L;
        r.currency = "USD";
        r.deferredBooked = new BigDecimal("100.00");
        r.refundedBefore = new BigDecimal("10.00");
        r.refundedAfter = BigDecimal.ZERO;
        r.recognized = BigDecimal.ZERO;
        r.version = 0;
        return r;
    }

    OrderShipped shipped() {
        return new OrderShipped(
                "e1",
                "S1",
                Instant.EPOCH,
                "S1",
                "P1",
                42L,
                1L,
                List.of("D1"),
                Instant.EPOCH,
                true,
                DeliveryBy.PLATFORM,
                "self.vsmall.2c");
    }

    OrderDelivered delivered() {
        return new OrderDelivered(
                "e2",
                "S1",
                Instant.EPOCH,
                "S1",
                "P1",
                42L,
                1L,
                Instant.EPOCH.plusSeconds(86400),
                "self.vsmall.2c",
                null);
    }

    @Test
    void deliveredPointLockedAtShipStaysLockedAfterSwitch() {
        RecognitionRow r = row();
        when(guard.firstTime(anyString(), anyString())).thenReturn(true);
        when(mapper.lock("S1")).thenReturn(r);
        when(mapper.update(any(), any())).thenReturn(1);
        when(ledger.postNo(any())).thenReturn("JN1");
        config.put(RevenueLedgerListener.POINT_KEY, "delivered");
        listener.on(shipped());
        assertThat(r.point).isEqualTo("DELIVERED");
        assertThat(r.recognizedAt).isNull();
        verify(ledger, never()).postNo(any());
        // 签收前开关切回 SHIPPED：该子单已锁定为签收口径，签收时确认（不会两头都跳过）
        config.put(RevenueLedgerListener.POINT_KEY, "SHIPPED");
        listener.on(delivered());
        assertThat(r.recognizedAt).isNotNull();
        assertThat(r.recognized).isEqualByComparingTo("90.00");
        assertThat(r.recognitionJournalNo).isEqualTo("JN1");
    }

    @Test
    void shippedPointRecognizesOnLateDeliveryAndInvalidConfigFallsBack() {
        RecognitionRow r = row();
        r.point = "SHIPPED";
        when(guard.firstTime(anyString(), anyString())).thenReturn(true);
        when(mapper.lock("S1")).thenReturn(r);
        when(mapper.update(any(), any())).thenReturn(1);
        listener.on(delivered());
        assertThat(r.recognizedAt).isNotNull();
        config.put(RevenueLedgerListener.POINT_KEY, "bogus");
        assertThat(listener.configuredPoint().name()).isEqualTo("SHIPPED");
    }

    @Test
    void outOfOrderAndRefundCaps() {
        when(guard.firstTime(anyString(), anyString())).thenReturn(true);
        when(mapper.lock("S1")).thenReturn(null);
        assertThatThrownBy(() -> listener.on(shipped()))
                .isInstanceOf(BizException.class)
                .hasFieldOrPropertyWithValue("code", "SETTLE_EVENT_OUT_OF_ORDER");
        RecognitionRow r = row();
        assertThat(RevenueLedgerListener.applyRefund(r, new BigDecimal("90.00")))
                .isFalse();
        assertThat(r.refundedBefore).isEqualByComparingTo("100.00");
        assertThatThrownBy(() -> RevenueLedgerListener.applyRefund(r, new BigDecimal("0.01")))
                .hasFieldOrPropertyWithValue("code", "SETTLE_REFUND_EXCEEDS_BOOKED");
        RecognitionRow after = row();
        after.recognizedAt = java.time.LocalDateTime.now();
        after.recognized = new BigDecimal("90.00");
        assertThat(RevenueLedgerListener.applyRefund(after, new BigDecimal("40.00")))
                .isTrue();
        assertThatThrownBy(() -> RevenueLedgerListener.applyRefund(after, new BigDecimal("50.01")))
                .hasFieldOrPropertyWithValue("code", "SETTLE_REFUND_EXCEEDS_BOOKED");
    }

    @Test
    void notAllShippedOrDuplicateIsIgnored() {
        listener.on(new OrderShipped(
                "e3",
                "S1",
                Instant.EPOCH,
                "S1",
                "P1",
                42L,
                1L,
                List.of(),
                Instant.EPOCH,
                false,
                DeliveryBy.PLATFORM,
                "self.vsmall.2c"));
        when(guard.firstTime(anyString(), anyString())).thenReturn(false);
        listener.on(shipped());
        verify(mapper, never()).lock(any());
    }
}
