package com.yuanyuan.web.buyer.trade;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.aftersale.api.AftersaleQueryApi;
import com.yuanyuan.aftersale.api.OrderAftersaleProgress;
import com.yuanyuan.common.Money;
import com.yuanyuan.payment.api.PaymentApi;
import com.yuanyuan.product.api.CustomerReviewApi;
import com.yuanyuan.trade.api.ActionView;
import com.yuanyuan.trade.api.BuyerOrderApi;
import com.yuanyuan.trade.api.OrderDetailView;
import com.yuanyuan.trade.api.OrderStatus;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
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

    @Test
    void subOrdersComeFromTradeByParentWithoutScanningTheOrderList() {
        // 全局 review 2026-12-13（#1001）：不再翻买家订单列表，按父单直接取（归属由交易判定）
        when(orders.subOrderNos(42L, "P1")).thenReturn(List.of("S1", "S2", "S3"));

        assertThat(controller.subOrderNos(42L, "P1")).containsExactly("S1", "S2", "S3");
        verify(orders, never()).list(anyLong(), any(), any());
    }

    /** 待评价角标不数买家已删除的订单（iteration-5 #1057）。 */
    @Test
    void toReviewSkipsDeletedOrders() {
        CustomerReviewApi reviews = mock(CustomerReviewApi.class);
        org.springframework.beans.factory.support.StaticListableBeanFactory beans =
                new org.springframework.beans.factory.support.StaticListableBeanFactory();
        beans.addBean("reviews", reviews);
        OrderController c = new OrderController(
                orders,
                mock(PaymentApi.class),
                new com.yuanyuan.common.i18n.ShopMessages(
                        new org.springframework.context.support.StaticMessageSource()),
                aftersales,
                mock(com.yuanyuan.web.buyer.auth.WechatPayer.class),
                beans.getBeanProvider(CustomerReviewApi.class),
                beans.getBeanProvider(com.yuanyuan.fulfillment.api.BuyerFulfillmentApi.class));
        when(reviews.pendingToReview(42L)).thenReturn(List.of(pending(1, "S1"), pending(2, "S2")));
        when(orders.deletedOrderNos(42L, List.of("S1", "S2"))).thenReturn(Set.of("S1"));

        assertThat(c.toReview(42L)).isEqualTo(1);
    }

    static CustomerReviewApi.EligibleItemView pending(long itemId, String orderNo) {
        return new CustomerReviewApi.EligibleItemView(itemId, orderNo, 1, 1, "t", null, null, null, null, false);
    }

    static OrderDetailView detail(String no, boolean cancelRequested, boolean returning) {
        return detail(no, OrderStatus.WAIT_SHIP, cancelRequested, returning);
    }

    static OrderDetailView detail(String no, OrderStatus status, boolean cancelRequested, boolean returning) {
        return new OrderDetailView(
                no,
                "P" + no,
                1L,
                status,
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

    /** 售后入口（变更 iteration-5 #1048）：售后判定、并入 actions；退回途中只留查看进度；未发货不问售后。 */
    @Test
    void aftersaleEntriesAreMergedIntoActions() {
        List<ActionView> entries = List.of(
                new ActionView("APPLY_RETURN:9", true, null, null),
                new ActionView("VIEW_RETURN:10", true, null, null),
                new ActionView("REPORT_NOT_RECEIVED", true, null, null));
        when(aftersales.orderEntries(any())).thenReturn(entries);
        when(orders.detail(42L, "S1")).thenReturn(detail("S1", OrderStatus.SHIPPED, false, false));
        when(orders.detail(42L, "S2")).thenReturn(detail("S2", OrderStatus.SHIPPED, false, true));
        when(orders.detail(42L, "S3")).thenReturn(detail("S3", false, false));

        assertThat(controller.detailOf(42L, "S1").actions())
                .extracting(OrderResponses.ActionResponse::code)
                .containsExactly("APPLY_RETURN:9", "VIEW_RETURN:10", "REPORT_NOT_RECEIVED");
        assertThat(controller.detailOf(42L, "S2").actions())
                .extracting(OrderResponses.ActionResponse::code)
                .containsExactly("VIEW_RETURN:10");
        assertThat(controller.detailOf(42L, "S3").actions()).isEmpty();
        verify(aftersales, never()).orderEntries("S3");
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
