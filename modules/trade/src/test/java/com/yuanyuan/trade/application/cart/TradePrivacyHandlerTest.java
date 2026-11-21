package com.yuanyuan.trade.application.cart;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.events.user.PrivacyRequestCreated;
import com.yuanyuan.trade.infrastructure.CartItemMapper;
import com.yuanyuan.user.api.LegalHoldApi;
import com.yuanyuan.user.api.PrivacyTaskApi;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** 删除请求清购物车（变更 iteration-5 #330）。 */
class TradePrivacyHandlerTest {

    CartItemMapper cart = mock(CartItemMapper.class);
    PrivacyTaskApi tasks = mock(PrivacyTaskApi.class);
    LegalHoldApi holds = mock(LegalHoldApi.class);
    TradePrivacyHandler handler = new TradePrivacyHandler(cart, tasks, holds);

    private static PrivacyRequestCreated event(String action, java.util.List<String> modules) {
        return new PrivacyRequestCreated(
                "e", "PR1", java.time.Instant.EPOCH, "PR1", "DELETE", action, 42L, null, null, modules, null);
    }

    private PrivacyTaskApi.PrivacyTaskReport report() {
        ArgumentCaptor<PrivacyTaskApi.PrivacyTaskReport> c =
                ArgumentCaptor.forClass(PrivacyTaskApi.PrivacyTaskReport.class);
        verify(tasks).reportTask(c.capture());
        return c.getValue();
    }

    @Test
    void deleteClearsCartAndReportsOrderRetention() {
        when(cart.delete(any())).thenReturn(3);
        handler.on(event("DELETE", java.util.List.of("trade")));
        verify(cart).deleteMeta(42L);
        PrivacyTaskApi.PrivacyTaskReport r = report();
        assertThat(r.status()).isEqualTo(PrivacyTaskApi.TaskStatus.DONE);
        assertThat(r.retainedReason()).isEqualTo(TradePrivacyHandler.RETAINED);
    }

    @Test
    void legalHoldKeepsCart() {
        when(holds.isHeld(LegalHoldApi.SCOPE_USER, "42")).thenReturn(true);
        handler.on(event("DELETE", java.util.List.of("trade")));
        verify(cart, never()).deleteMeta(42L);
        assertThat(report().status()).isEqualTo(PrivacyTaskApi.TaskStatus.DONE);
    }

    @Test
    void otherModulesAndCorrectAreIgnored() {
        handler.on(event("DELETE", java.util.List.of("payment")));
        handler.on(event("CORRECT", java.util.List.of("trade")));
        verify(tasks, never()).reportTask(any());
    }
}
