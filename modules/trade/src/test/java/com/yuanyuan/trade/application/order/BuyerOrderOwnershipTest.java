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
import com.yuanyuan.trade.application.checkout.CheckoutPayments;
import com.yuanyuan.trade.infrastructure.ParentOrderRow;
import com.yuanyuan.trade.infrastructure.TradeOrderMapper;
import com.yuanyuan.trade.infrastructure.TradeOrderRow;
import java.time.Clock;
import java.util.List;
import org.junit.jupiter.api.Test;

/** requireOwned、subOrderNos：本人订单通过；他人与不存在的订单 TRADE_ORDER_NOT_FOUND（与详情同一判定；staging 走查 SEC2-1）。 */
class BuyerOrderOwnershipTest {

    final OrderLines lines = mock(OrderLines.class);
    final BuyerOrderService service = new BuyerOrderService(
            mock(TradeOrderMapper.class),
            lines,
            mock(OrderViews.class),
            mock(OrderActionPolicy.class),
            mock(OrderCloseService.class),
            mock(CheckoutPayments.class),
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
    void subOrderNosOfTheBuyersOwnParentOnly() {
        // 全局 review 2026-12-13（#1001）：支付结果页按父单取子单，父单归属与 checkPayable 同一判定
        ParentOrderRow parent = new ParentOrderRow();
        parent.parentOrderNo = "P1";
        parent.userId = 42L;
        when(lines.parent("P1")).thenReturn(parent);
        when(lines.ordersOf("P1")).thenReturn(List.of(row("S2"), row("S1")));

        assertThat(service.subOrderNos(42L, "P1")).containsExactly("S1", "S2");
        assertThatThrownBy(() -> service.subOrderNos(7L, "P1"))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.code()).isEqualTo("TRADE_ORDER_NOT_FOUND"));
        assertThatThrownBy(() -> service.subOrderNos(42L, "P404"))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.code()).isEqualTo("TRADE_ORDER_NOT_FOUND"));
    }

    static TradeOrderRow row(String orderNo) {
        TradeOrderRow r = new TradeOrderRow();
        r.orderNo = orderNo;
        return r;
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
