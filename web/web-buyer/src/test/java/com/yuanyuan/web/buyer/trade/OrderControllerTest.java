package com.yuanyuan.web.buyer.trade;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.payment.api.PaymentApi;
import com.yuanyuan.trade.api.BuyerOrderApi;
import com.yuanyuan.trade.api.BuyerOrderTab;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class OrderControllerTest {

    final BuyerOrderApi orders = mock(BuyerOrderApi.class);
    final OrderController controller = new OrderController(
            orders,
            mock(PaymentApi.class),
            new com.yuanyuan.common.i18n.ShopMessages(new org.springframework.context.support.StaticMessageSource()));

    static BuyerOrderApi.OrderCardView card(String orderNo, String parent) {
        return new BuyerOrderApi.OrderCardView(orderNo, parent, null, null, List.of(), null, List.of(), null);
    }

    static PageResult<BuyerOrderApi.OrderCardView> page(int page, List<BuyerOrderApi.OrderCardView> items) {
        return new PageResult<>(items, 200, page, OrderController.SUB_ORDER_PAGE_SIZE);
    }

    static List<BuyerOrderApi.OrderCardView> others(String prefix, int n) {
        return IntStream.range(0, n)
                .mapToObj(i -> card(prefix + i, "OTHER" + i))
                .toList();
    }

    @Test
    void subOrdersBeyondTheFirstPageAreFound() {
        // review 修复：支付结果页只看买家订单第 1 页 50 条，父单之后又下过 50 张以上子单时子单为空
        List<BuyerOrderApi.OrderCardView> second = new ArrayList<>(others("B", 48));
        second.add(card("S1", "P1"));
        second.add(card("S2", "P1"));
        when(orders.list(eq(42L), eq(BuyerOrderTab.ALL), eq(new PageQuery(1, 50))))
                .thenReturn(page(1, others("A", 50)));
        when(orders.list(eq(42L), eq(BuyerOrderTab.ALL), eq(new PageQuery(2, 50))))
                .thenReturn(page(2, second));
        when(orders.list(eq(42L), eq(BuyerOrderTab.ALL), eq(new PageQuery(3, 50))))
                .thenReturn(page(3, List.of(card("S3", "P1"), card("X", "OTHER"))));

        assertThat(controller.subOrderNos(42L, "P1")).containsExactly("S1", "S2", "S3");
    }

    @Test
    void stopsAtTheFirstOtherParentAfterAMatchAndOnAShortPage() {
        when(orders.list(eq(42L), eq(BuyerOrderTab.ALL), eq(new PageQuery(1, 50))))
                .thenReturn(page(1, List.of(card("S1", "P1"), card("X", "OTHER"))));
        assertThat(controller.subOrderNos(42L, "P1")).containsExactly("S1");
        verify(orders, times(1)).list(eq(42L), any(), any());

        when(orders.list(eq(7L), eq(BuyerOrderTab.ALL), eq(new PageQuery(1, 50))))
                .thenReturn(page(1, others("A", 3)));
        assertThat(controller.subOrderNos(7L, "P1")).isEmpty();
        verify(orders, times(1)).list(eq(7L), any(), any());
    }

    @Test
    void scanIsBounded() {
        when(orders.list(eq(42L), eq(BuyerOrderTab.ALL), any()))
                .thenAnswer(inv -> page(((PageQuery) inv.getArgument(2)).page(), others("A", 50)));
        assertThat(controller.subOrderNos(42L, "P1")).isEmpty();
        verify(orders, times(OrderController.SUB_ORDER_MAX_PAGES)).list(eq(42L), any(), any());
    }
}
