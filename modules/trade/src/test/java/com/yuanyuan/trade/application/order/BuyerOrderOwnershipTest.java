package com.yuanyuan.trade.application.order;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.BizException;
import com.yuanyuan.trade.api.BuyerOrderApi;
import com.yuanyuan.trade.api.OrderActionPolicy;
import com.yuanyuan.trade.api.TradeError;
import com.yuanyuan.trade.application.address.AddressChangeService;
import com.yuanyuan.trade.application.checkout.CheckoutPayments;
import com.yuanyuan.trade.infrastructure.OrderProgressMapper;
import com.yuanyuan.trade.infrastructure.ParentOrderRow;
import com.yuanyuan.trade.infrastructure.TradeOrderMapper;
import com.yuanyuan.trade.infrastructure.TradeOrderRow;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;

/** requireOwned、subOrderNos：本人订单通过；他人与不存在的订单 TRADE_ORDER_NOT_FOUND（与详情同一判定；staging 走查 SEC2-1）。 */
class BuyerOrderOwnershipTest {

    final OrderLines lines = mock(OrderLines.class);
    final OrderProgressMapper progress = mock(OrderProgressMapper.class);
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
            progress,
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

    /** 买家删除后（iteration-5 #1057）：买家侧与不存在同样处理，客服口径仍可查；重复删除返回首次时间。 */
    @Test
    void deletedOrderIsGoneForTheBuyerAndDeletingAgainIsIdempotent() {
        TradeOrderRow deleted = row("S1");
        deleted.userId = 42L;
        deleted.parentOrderNo = "P1";
        deleted.buyerDeletedAt = LocalDateTime.of(2026, 12, 26, 1, 0);
        when(lines.order("S1")).thenReturn(deleted);
        ParentOrderRow parent = new ParentOrderRow();
        parent.parentOrderNo = "P1";
        parent.userId = 42L;
        when(lines.parent("P1")).thenReturn(parent);
        when(lines.ordersOf("P1")).thenReturn(List.of(deleted, row("S2")));

        assertNotFound(() -> service.requireOwned(42L, "S1"));
        assertNotFound(() -> service.detail(42L, "S1"));
        assertNotFound(() -> service.delete(7L, "S1"));
        assertThat(service.subOrderNos(42L, "P1")).containsExactly("S2");
        assertThatCode(() -> service.detailIncludingDeleted(42L, "S1")).doesNotThrowAnyException();
        assertThat(service.delete(42L, "S1").deletedAt()).isEqualTo(Instant.parse("2026-12-26T01:00:00Z"));
        verifyNoInteractions(progress);
    }

    @Test
    void deleteLosingARaceReturnsTheOtherResultOrRejects() {
        TradeOrderRow open = row("S1");
        open.userId = 42L;
        open.status = "COMPLETED";
        TradeOrderRow deleted = row("S1");
        deleted.userId = 42L;
        deleted.buyerDeletedAt = LocalDateTime.of(2026, 12, 26, 1, 0);

        // 并发重复点击：另一请求先删除
        when(lines.order("S1")).thenReturn(open, deleted);
        assertThat(service.delete(42L, "S1").deletedAt()).isEqualTo(Instant.parse("2026-12-26T01:00:00Z"));

        // 判定之后刚开了售后：条件更新影响 0 行，拒绝
        when(lines.order("S1")).thenReturn(open);
        assertThatThrownBy(() -> service.delete(42L, "S1"))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.code()).isEqualTo("TRADE_ACTION_NOT_ALLOWED"));
    }

    /** 按父单删除：能删的删掉，还不能删的保留并返回；一个都不能删时拒绝，已全部删除时按幂等返回。 */
    @Test
    void deleteByParentDeletesWhatItCanAndReportsTheRest() {
        ParentOrderRow parent = new ParentOrderRow();
        parent.parentOrderNo = "P1";
        parent.userId = 42L;
        TradeOrderRow done = row("S1");
        TradeOrderRow blocked = row("S2");
        TradeOrderRow deleted = row("S3");
        for (TradeOrderRow r : List.of(done, blocked, deleted)) {
            r.userId = 42L;
            r.status = "COMPLETED";
            when(lines.order(r.orderNo)).thenReturn(r);
        }
        deleted.buyerDeletedAt = LocalDateTime.of(2026, 12, 26, 1, 0);
        when(lines.parent("P1")).thenReturn(parent);
        when(progress.markBuyerDeleted(eq("S1"), eq(42L), any())).thenReturn(1);

        when(lines.ordersOf("P1")).thenReturn(List.of(done, blocked, deleted));
        BuyerOrderApi.DeletedParentOrderView v = service.deleteByParent(42L, "P1");
        assertThat(v.deletedOrderNos()).containsExactly("S1", "S3");
        assertThat(v.remainingOrderNos()).containsExactly("S2");

        when(lines.ordersOf("P1")).thenReturn(List.of(deleted));
        assertThat(service.deleteByParent(42L, "P1").remainingOrderNos()).isEmpty();

        when(lines.ordersOf("P1")).thenReturn(List.of(blocked));
        assertThatThrownBy(() -> service.deleteByParent(42L, "P1"))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.code()).isEqualTo("TRADE_ACTION_NOT_ALLOWED"));

        assertNotFound(() -> service.deleteByParent(7L, "P1"));
        assertNotFound(() -> service.deleteByParent(42L, "P404"));
    }

    static void assertNotFound(org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        assertThatThrownBy(call)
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
