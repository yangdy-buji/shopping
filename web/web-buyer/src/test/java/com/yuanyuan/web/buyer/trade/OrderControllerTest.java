package com.yuanyuan.web.buyer.trade;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.aftersale.api.AftersaleQueryApi;
import com.yuanyuan.aftersale.api.OrderAftersaleProgress;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.payment.api.PaymentApi;
import com.yuanyuan.trade.api.BuyerOrderApi;
import com.yuanyuan.trade.api.BuyerOrderTab;
import com.yuanyuan.trade.api.OrderDetailView;
import com.yuanyuan.trade.api.OrderStatus;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class OrderControllerTest {

    final BuyerOrderApi orders = mock(BuyerOrderApi.class);
    final AftersaleQueryApi aftersales = mock(AftersaleQueryApi.class);
    final OrderController controller = new OrderController(
            orders,
            mock(PaymentApi.class),
            new com.yuanyuan.common.i18n.ShopMessages(new org.springframework.context.support.StaticMessageSource()),
            aftersales,
            mock(com.yuanyuan.web.buyer.auth.WechatPayer.class),
            new org.springframework.beans.factory.support.StaticListableBeanFactory()
                    .getBeanProvider(com.yuanyuan.product.api.CustomerReviewApi.class),
            new org.springframework.beans.factory.support.StaticListableBeanFactory()
                    .getBeanProvider(com.yuanyuan.fulfillment.api.BuyerFulfillmentApi.class));

    static BuyerOrderApi.OrderCardView card(String orderNo, String parent) {
        return new BuyerOrderApi.OrderCardView(
                orderNo, parent, null, null, List.of(), null, List.of(), null, "self.vsmall.2c");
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

    static OrderDetailView detail(String no, boolean cancelRequested, boolean returning) {
        return new OrderDetailView(
                no,
                "P" + no,
                1L,
                OrderStatus.WAIT_SHIP,
                "Ordered",
                null,
                List.of(),
                null,
                List.of(),
                null,
                List.of(),
                null,
                null,
                null,
                null,
                null,
                List.of(),
                Map.of(),
                Money.usd(new BigDecimal("12.50")),
                cancelRequested,
                returning,
                "self.vsmall.2c");
    }

    /** 订单详情（变更 iteration-5 #742 #743 #746）：已退金额、退回途中来自交易，退款中 / 取消处理中由售后判定，web 层只转述。 */
    @Test
    void detailCarriesRefundedAmountAndProgress() {
        when(orders.detail(42L, "S1")).thenReturn(detail("S1", true, false));
        when(aftersales.orderProgress("S1")).thenReturn(Optional.of(OrderAftersaleProgress.REFUND_IN_PROGRESS));
        OrderResponses.OrderDetailResponse r = controller.detailOf(42L, "S1");
        assertThat(r.refundedAmount().amount()).isEqualTo("12.50");
        assertThat(r.progress()).isEqualTo("REFUND_IN_PROGRESS");
        assertThat(r.returningToSender()).isFalse();

        when(orders.detail(42L, "S2")).thenReturn(detail("S2", false, true));
        when(aftersales.orderProgress("S2")).thenReturn(Optional.empty());
        OrderResponses.OrderDetailResponse r2 = controller.detailOf(42L, "S2");
        assertThat(r2.progress()).isNull();
        assertThat(r2.returningToSender()).isTrue();
    }

    @Test
    void progressRules() {
        assertThat(OrderResponses.buyerProgress(detail("A", false, false), Optional.empty()))
                .isNull();
        // 交易已记取消请求（售后尚未建单或已拦截完）→ 取消处理中
        assertThat(OrderResponses.buyerProgress(detail("A", true, false), Optional.empty()))
                .isEqualTo("CANCELLATION_IN_PROGRESS");
        assertThat(OrderResponses.buyerProgress(
                        detail("A", false, false), Optional.of(OrderAftersaleProgress.CANCELING)))
                .isEqualTo("CANCELLATION_IN_PROGRESS");
        // 退款失败待重试：取消请求仍在，退款中优先
        assertThat(OrderResponses.buyerProgress(
                        detail("A", true, false), Optional.of(OrderAftersaleProgress.REFUND_IN_PROGRESS)))
                .isEqualTo("REFUND_IN_PROGRESS");
    }

    @Test
    void countsDefaultToZeroWhenTheTradeModuleGivesNone() {
        // 模块接口的缺省实现（测试装配、旧实现）给全 0，不是 null
        assertThat(mock(BuyerOrderApi.class, org.mockito.Mockito.CALLS_REAL_METHODS)
                        .counts(42L))
                .isEqualTo(new BuyerOrderApi.OrderCounts(0, 0, 0, 0, 0));
    }
}
