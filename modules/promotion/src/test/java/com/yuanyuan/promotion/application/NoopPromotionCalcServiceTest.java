package com.yuanyuan.promotion.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.event.ConsumedEventGuard;
import com.yuanyuan.events.trade.OrderClosed;
import com.yuanyuan.events.trade.OrderPaid;
import com.yuanyuan.promotion.api.PromotionCalcApi.LockCommand;
import com.yuanyuan.promotion.api.PromotionCalcApi.QuoteRequest;
import com.yuanyuan.promotion.api.PromotionCalcApi.QuoteResult;
import com.yuanyuan.promotion.api.PromotionError;
import com.yuanyuan.promotion.api.QuoteMode;
import com.yuanyuan.promotion.infrastructure.PromotionOrderLockMapper;
import com.yuanyuan.promotion.infrastructure.PromotionOrderLockRow;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class NoopPromotionCalcServiceTest {

    static final Instant NOW = Instant.parse("2026-11-20T18:00:00Z");
    static final LocalDateTime NOW_LDT = LocalDateTime.ofInstant(NOW, ZoneOffset.UTC);

    final PromotionOrderLockMapper locks = mock(PromotionOrderLockMapper.class);
    final NoopPromotionCalcService service =
            new NoopPromotionCalcService(locks, new UnsupportedPromoCodeValidator(), Clock.fixed(NOW, ZoneOffset.UTC));

    static QuoteRequest request(String promoCode, String currency) {
        return new QuoteRequest(
                QuoteMode.CONFIRM, 42L, currency, NOW, List.of(), List.of(), null, promoCode, null, null, Set.of());
    }

    static PromotionOrderLockRow row(String status, LocalDateTime tombstoneUntil) {
        PromotionOrderLockRow r = new PromotionOrderLockRow();
        r.parentOrderNo = "P1";
        r.status = status;
        r.tombstoneUntil = tombstoneUntil;
        r.version = 3;
        return r;
    }

    @Test
    void quoteHasNoDiscountAndPromoCodeStubIsInvalid() {
        QuoteResult q = service.quote(request(null, "USD"));
        assertThat(q.totalDiscount()).isEqualTo(Money.zero());
        assertThat(q.lineAllocations()).isEmpty();
        assertThat(q.couponOptions()).isEmpty();
        assertThat(q.promoCode()).isNull();
        assertThat(q.promotionVersionDigest()).isEqualTo(NoopPromotionCalcService.DIGEST);

        QuoteResult withCode = service.quote(request("  WELCOME10 ", null));
        assertThat(withCode.promoCode().code()).isEqualTo("WELCOME10");
        assertThat(withCode.promoCode().valid()).isFalse();
        assertThat(withCode.promoCode().message()).isEqualTo(PromotionError.PROMO_CODE_INVALID.defaultMessage());
        assertThat(service.quote(request(" ", "USD")).promoCode()).isNull();
    }

    @Test
    void lockRegistersIdempotentlyAndRejectsAfterRelease() {
        when(locks.find("P1")).thenReturn(row("LOCKED", null));
        assertThat(service.lock(new LockCommand("P1", request(null, "USD"), Money.zero()))
                        .totalDiscount())
                .isEqualTo(Money.zero());
        verify(locks).insertLocked(eq("P1"), eq(42L), any(), eq("USD"), eq(NOW_LDT));

        when(locks.find("P1")).thenReturn(row("RELEASED", NOW_LDT.plusDays(1)));
        assertThatThrownBy(() -> service.lock(new LockCommand("P1", request(null, "USD"), null)))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.code()).isEqualTo(PromotionError.PROMO_ORDER_ABORTED.code()));

        // 墓碑过期：重新锁定；并发下条件更新失败仍按已释放处理
        when(locks.find("P1")).thenReturn(row("RELEASED", NOW_LDT.minusDays(1)));
        when(locks.relock(eq("P1"), eq(3), any(), any(), any())).thenReturn(1, 0);
        service.lock(new LockCommand("P1", request(null, "USD"), Money.zero()));
        assertThatThrownBy(() -> service.lock(new LockCommand("P1", request(null, "USD"), Money.zero())))
                .isInstanceOf(BizException.class);
        when(locks.find("P1")).thenReturn(row("RELEASED", null));
        when(locks.relock(eq("P1"), anyInt(), any(), any(), any())).thenReturn(1);
        service.lock(new LockCommand("P1", request(null, "USD"), Money.zero()));
    }

    @Test
    void lockRejectsChangedDiscount() {
        assertThatThrownBy(() -> service.lock(new LockCommand("P1", request(null, "USD"), Money.usd("5.00"))))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.code()).isEqualTo(PromotionError.PROMO_QUOTE_CHANGED.code()));
        verify(locks, never()).insertLocked(any(), any(), any(), any(), any());
    }

    @Test
    void usageMarkUsedReleaseAndNoops() {
        when(locks.find("P0")).thenReturn(null);
        assertThat(service.getUsage("P0").status()).isEqualTo("NONE");
        when(locks.find("P1")).thenReturn(row("RELEASED", NOW_LDT.plusDays(7)));
        assertThat(service.getUsage("P1").aborted()).isTrue();
        when(locks.find("P2")).thenReturn(row("USED", null));
        assertThat(service.getUsage("P2").aborted()).isFalse();

        service.markUsed("P1");
        verify(locks).markUsed("P1", NOW_LDT);
        service.release("P1");
        verify(locks).release("P1", NOW_LDT.plusDays(7), NOW_LDT);
        service.dropGift("P1", "gift:1:2");
        assertThat(service.checkIdentityOnPay("P1", "hash").allowed()).isTrue();
    }

    @Test
    void listenerMarksUsedOnPaidAndReleasesOnUnpaidClose() {
        var api = mock(com.yuanyuan.promotion.api.PromotionCalcApi.class);
        ConsumedEventGuard guard = mock(ConsumedEventGuard.class);
        when(guard.firstTime(any(), any())).thenReturn(true, false, true, true);
        PromotionOrderListener listener = new PromotionOrderListener(api, guard);
        OrderPaid paid = mock(OrderPaid.class);
        when(paid.eventId()).thenReturn("e1");
        when(paid.parentOrderNo()).thenReturn("P1");
        listener.on(paid);
        listener.on(paid);
        verify(api, org.mockito.Mockito.times(1)).markUsed("P1");

        OrderClosed unpaid = new OrderClosed("e2", "S1", NOW, "P1", 42L, 1L, "PAY_TIMEOUT", false, List.of());
        OrderClosed paidClosed = new OrderClosed("e3", "S1", NOW, "P1", 42L, 1L, "OPS_CLOSE", true, List.of());
        listener.on(unpaid);
        listener.on(paidClosed);
        verify(api, org.mockito.Mockito.times(1)).release("P1");
    }
}
