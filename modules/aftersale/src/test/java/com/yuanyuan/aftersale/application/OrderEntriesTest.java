package com.yuanyuan.aftersale.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.aftersale.application.OrderFactsService.OrderContext;
import com.yuanyuan.aftersale.domain.RefundMath.LineFacts;
import com.yuanyuan.aftersale.domain.ReturnPolicyEngine.PolicyConfig;
import com.yuanyuan.aftersale.domain.ReturnPolicyEngine.PolicySnapshot;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.pricing.core.ItemType;
import com.yuanyuan.trade.api.ActionView;
import com.yuanyuan.trade.api.OrderStatus;
import com.yuanyuan.trade.api.TradeInternalApi.ItemForAftersale;
import com.yuanyuan.trade.api.TradeInternalApi.OrderForAftersaleView;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** 订单详情的售后入口按状态给出（变更 iteration-5 #1048）。 */
class OrderEntriesTest {

    private static final Instant NOW = Instant.parse("2026-12-23T12:00:00Z");
    private static final Money ZERO = Money.usd("0.00");
    private static final PolicyConfig CFG = new PolicyConfig(
            30,
            90,
            false,
            Money.usd("10.00"),
            Money.usd("100.00"),
            Duration.ofHours(48),
            Money.usd("100.00"),
            2,
            Money.usd("7.99"));

    private record Line(long id, ItemType type, Instant shippedAt, Instant signedAt, int refunded) {}

    private static Instant ago(int days) {
        return NOW.minus(Duration.ofDays(days));
    }

    private static Line goods(long id, Instant shippedAt, Instant signedAt) {
        return new Line(id, ItemType.GOODS, shippedAt, signedAt, 0);
    }

    private static OrderContext order(OrderStatus status, FulfillmentType type, Instant promised, Line... lines) {
        Map<Long, ItemForAftersale> items = new LinkedHashMap<>();
        Map<Long, LineFacts> facts = new LinkedHashMap<>();
        Money pay = Money.usd("20.00");
        for (Line l : lines) {
            Quantity refunded = new Quantity(BigDecimal.valueOf(l.refunded()));
            items.put(
                    l.id(),
                    new ItemForAftersale(
                            l.id(),
                            l.type(),
                            null,
                            1L,
                            1L,
                            "Mug",
                            null,
                            null,
                            null,
                            Quantity.ONE,
                            refunded,
                            pay,
                            ZERO,
                            ZERO,
                            null,
                            l.shippedAt(),
                            l.signedAt(),
                            Map.of()));
            facts.put(l.id(), new LineFacts(l.id(), l.type(), null, Quantity.ONE, refunded, pay, ZERO, List.of()));
        }
        OrderForAftersaleView view = new OrderForAftersaleView(
                "S1",
                "P1",
                "PAY1",
                42L,
                1L,
                status,
                null,
                type,
                null,
                false,
                ago(20),
                null,
                null,
                status == OrderStatus.COMPLETED ? ago(1) : null,
                promised,
                ZERO,
                ZERO,
                Map.of(),
                List.copyOf(items.values()),
                null,
                null,
                false);
        return new OrderContext(view, null, items, facts, null);
    }

    private static OrderContext physical(OrderStatus status, Instant promised, Line... lines) {
        return order(status, FulfillmentType.PHYSICAL, promised, lines);
    }

    private static List<String> codes(OrderContext ctx, boolean cn, Long... locked) {
        return OrderEntries.entries(ctx, Set.of(locked), it -> PolicySnapshot.DEFAULT, CFG, NOW, cn).stream()
                .map(ActionView::code)
                .toList();
    }

    @Test
    void inTransitOnlyChinaSiteOffersReturn() {
        OrderContext ctx = physical(OrderStatus.SHIPPED, NOW.plus(Duration.ofDays(2)), goods(9, ago(1), null));
        assertThat(codes(ctx, false)).isEmpty();
        assertThat(codes(ctx, true)).containsExactly("APPLY_RETURN:9");
    }

    @Test
    void notReceivedOpensAfterPromisedDateOrFourteenDays() {
        assertThat(codes(physical(OrderStatus.SHIPPED, ago(1), goods(9, ago(5), null)), false))
                .containsExactly("REPORT_NOT_RECEIVED");
        assertThat(codes(physical(OrderStatus.SHIPPED, null, goods(9, ago(13), null)), false))
                .isEmpty();
        assertThat(codes(physical(OrderStatus.SHIPPED, null, goods(9, ago(14), null)), false))
                .containsExactly("REPORT_NOT_RECEIVED");
    }

    @Test
    void notReceivedOpensFortyEightHoursAfterDelivery() {
        assertThat(codes(physical(OrderStatus.SHIPPED, ago(3), goods(9, ago(5), ago(1))), false))
                .containsExactly("APPLY_RETURN:9");
        assertThat(codes(physical(OrderStatus.SHIPPED, ago(3), goods(9, ago(5), ago(2))), false))
                .containsExactly("APPLY_RETURN:9", "REPORT_NOT_RECEIVED");
    }

    @Test
    void openRequestShowsProgressAndHidesNotReceived() {
        OrderContext ctx = physical(OrderStatus.SHIPPED, null, goods(9, ago(5), ago(3)), goods(10, ago(5), ago(3)));
        assertThat(codes(ctx, false, 9L)).containsExactly("VIEW_RETURN:9", "APPLY_RETURN:10");
    }

    @Test
    void fullyRefundedLinesHaveNoEntry() {
        Line refunded = new Line(9, ItemType.GOODS, ago(5), ago(3), 1);
        assertThat(codes(physical(OrderStatus.COMPLETED, null, refunded), false))
                .isEmpty();
        // 另一行没退：仍可报未收到
        assertThat(codes(physical(OrderStatus.COMPLETED, null, refunded, goods(10, ago(5), ago(3))), false))
                .containsExactly("APPLY_RETURN:10", "REPORT_NOT_RECEIVED");
    }

    @Test
    void closedWindowGiftsAndUnshippedOrdersHaveNoReturn() {
        assertThat(codes(physical(OrderStatus.COMPLETED, null, goods(9, ago(130), ago(120))), false))
                .containsExactly("REPORT_NOT_RECEIVED");
        assertThat(codes(physical(OrderStatus.COMPLETED, null, new Line(9, ItemType.GIFT, ago(5), ago(3), 0)), false))
                .isEmpty();
        assertThat(codes(physical(OrderStatus.WAIT_SHIP, null, goods(9, null, null)), true))
                .isEmpty();
        assertThat(codes(physical(OrderStatus.CLOSED, null, goods(9, ago(5), null)), true))
                .isEmpty();
    }

    @Test
    void virtualGoodsOnlyOfferRefund() {
        OrderContext ctx = order(OrderStatus.SHIPPED, FulfillmentType.VOUCHER, null, goods(9, null, null));
        assertThat(codes(ctx, false)).containsExactly("APPLY_RETURN:9");
    }
}
