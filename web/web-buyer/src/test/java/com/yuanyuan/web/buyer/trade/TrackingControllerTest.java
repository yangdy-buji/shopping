package com.yuanyuan.web.buyer.trade;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.fulfillment.api.BuyerFulfillmentApi;
import com.yuanyuan.trade.api.BuyerOrderApi;
import com.yuanyuan.trade.api.TradeError;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

/** 物流轨迹与延迟通知：他人或不存在的订单与订单详情一样 404 TRADE_ORDER_NOT_FOUND，不再返回 200 []（staging 走查 SEC2-1）。 */
class TrackingControllerTest {

    static final Instant NOW = Instant.parse("2026-11-27T00:00:00Z");
    final BuyerFulfillmentApi fulfillment = mock(BuyerFulfillmentApi.class);
    final BuyerOrderApi orders = mock(BuyerOrderApi.class);
    final TrackingController controller = new TrackingController(fulfillment, orders);

    static MockHttpServletRequest buyer() {
        MockHttpServletRequest http = new MockHttpServletRequest();
        http.getSession(true)
                .setAttribute(
                        Auth.PRINCIPAL_ATTR,
                        new SessionPrincipal(SessionPrincipal.BUYER, 42L, null, "b", Set.of(), NOW, NOW, 1L));
        return http;
    }

    @Test
    void otherBuyersOrderIsNotFoundAndFulfillmentIsNotQueried() {
        doThrow(new BizException(TradeError.TRADE_ORDER_NOT_FOUND)).when(orders).requireOwned(42L, "S9");
        assertThatThrownBy(() -> controller.tracking("S9", buyer()))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.code()).isEqualTo("TRADE_ORDER_NOT_FOUND"));
        assertThatThrownBy(() -> controller.delayNotices("S9", buyer()))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.code()).isEqualTo("TRADE_ORDER_NOT_FOUND"));
        assertThat(new BizException(TradeError.TRADE_ORDER_NOT_FOUND).category().httpStatus())
                .isEqualTo(404);
        verifyNoInteractions(fulfillment);
    }

    @Test
    void ownOrderWithoutPackagesStillReturnsEmptyList() {
        when(fulfillment.getTracking(anyLong(), anyString())).thenReturn(List.of());
        when(fulfillment.listDelayNotices(anyLong(), anyString())).thenReturn(List.of());
        assertThat(controller.tracking("S1", buyer())).isEmpty();
        assertThat(controller.delayNotices("S1", buyer())).isEmpty();
        verify(orders, org.mockito.Mockito.times(2)).requireOwned(42L, "S1");
        verify(fulfillment).getTracking(42L, "S1");
        verify(fulfillment).listDelayNotices(42L, "S1");
    }
}
