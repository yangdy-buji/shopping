package com.yuanyuan.trade.application.order;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.BizException;
import com.yuanyuan.trade.api.BuyerOrderApi;
import com.yuanyuan.trade.api.OrderActionPolicy;
import com.yuanyuan.trade.api.TradeError;
import com.yuanyuan.trade.application.address.AddressChangeService;
import com.yuanyuan.trade.application.checkout.CheckoutApplicationService;
import com.yuanyuan.trade.infrastructure.TradeOrderMapper;
import com.yuanyuan.trade.infrastructure.TradeOrderRow;
import java.time.Clock;
import org.junit.jupiter.api.Test;

/** requireOwned：本人订单通过；他人与不存在的订单 TRADE_ORDER_NOT_FOUND（与详情同一判定；staging 走查 SEC2-1）。 */
class BuyerOrderOwnershipTest {

    final OrderLines lines = mock(OrderLines.class);
    final BuyerOrderService service = new BuyerOrderService(
            mock(TradeOrderMapper.class),
            lines,
            mock(OrderViews.class),
            mock(OrderActionPolicy.class),
            mock(OrderCloseService.class),
            mock(CheckoutApplicationService.class),
            mock(OrderCancelService.class),
            mock(AddressChangeService.class),
            mock(RebuyReceiptService.class),
            mock(OrderCompletionService.class),
            Clock.systemUTC());

    @Test
    void onlyTheBuyersOwnOrderPasses() {
        TradeOrderRow row = new TradeOrderRow();
        row.orderNo = "S1";
        row.userId = 42L;
        when(lines.order("S1")).thenReturn(row);

        assertThatCode(() -> service.requireOwned(42L, "S1")).doesNotThrowAnyException();
        assertThatThrownBy(() -> service.requireOwned(7L, "S1"))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.code()).isEqualTo("TRADE_ORDER_NOT_FOUND"));
        assertThatThrownBy(() -> service.requireOwned(42L, "S404"))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.code()).isEqualTo("TRADE_ORDER_NOT_FOUND"));
    }

    @Test
    void defaultImplementationDelegatesToDetail() {
        BuyerOrderApi api = mock(BuyerOrderApi.class, CALLS_REAL_METHODS);
        doThrow(new BizException(TradeError.TRADE_ORDER_NOT_FOUND)).when(api).detail(7L, "S1");
        assertThatThrownBy(() -> api.requireOwned(7L, "S1"))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.code()).isEqualTo("TRADE_ORDER_NOT_FOUND"));
        verify(api).detail(7L, "S1");
    }
}
