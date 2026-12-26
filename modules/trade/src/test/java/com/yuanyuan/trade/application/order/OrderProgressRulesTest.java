package com.yuanyuan.trade.application.order;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.events.aftersale.AftersaleRefunded;
import com.yuanyuan.events.aftersale.RefundSplitBrief;
import com.yuanyuan.events.aftersale.RefundedItem;
import com.yuanyuan.trade.api.AftersaleSummary;
import com.yuanyuan.trade.api.CancelRequestReason;
import com.yuanyuan.trade.infrastructure.OrderItemRow;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 迭代 3 切片 4 订单推进的规则：完成截止时间、取消原因、售后汇总、退款账本组件校验、税务冲回行。 */
class OrderProgressRulesTest {

    static final Duration T1 = Duration.ofDays(7);
    static final Duration NO_PROMISE = Duration.ofDays(10);

    @Test
    void shippedDeadlineUsesPromiseOrShipTime() {
        Instant shipped = Instant.parse("2026-12-01T18:00:00Z");
        // 12-05 洛杉矶日末 = 12-06T07:59:59.999Z，+7 天
        assertThat(OrderCompletionService.shippedDeadline(LocalDate.of(2026, 12, 5), shipped, T1, NO_PROMISE))
                .isEqualTo(Instant.parse("2026-12-13T07:59:59.999Z"));
        assertThat(OrderCompletionService.shippedDeadline(null, shipped, T1, NO_PROMISE))
                .isEqualTo(shipped.plus(NO_PROMISE));
    }

    @Test
    void pickedUpDeadlineShiftsByDelay() {
        Instant shipBy = Instant.parse("2026-12-02T07:59:59.999Z");
        Instant onTime = Instant.parse("2026-12-01T20:00:00Z");
        Instant late = shipBy.plus(Duration.ofDays(2));
        LocalDate promised = LocalDate.of(2026, 12, 5);
        assertThat(OrderCompletionService.pickedUpDeadline(promised, shipBy, onTime, T1, NO_PROMISE))
                .isEqualTo(Instant.parse("2026-12-13T07:59:59.999Z"));
        assertThat(OrderCompletionService.pickedUpDeadline(promised, shipBy, late, T1, NO_PROMISE))
                .isEqualTo(Instant.parse("2026-12-15T07:59:59.999Z"));
        assertThat(OrderCompletionService.pickedUpDeadline(null, shipBy, late, T1, NO_PROMISE))
                .isEqualTo(late.plus(NO_PROMISE));
    }

    @Test
    void cancelReasonByCoolingPeriod() {
        Instant paid = Instant.parse("2026-12-01T00:00:00Z");
        Duration cooling = Duration.ofMinutes(30);
        assertThat(OrderCancelService.reasonFor(paid, paid.plusSeconds(60), cooling))
                .isEqualTo(CancelRequestReason.BUYER_CANCEL_IN_COOLING);
        assertThat(OrderCancelService.reasonFor(paid, paid.plus(cooling), cooling))
                .isEqualTo(CancelRequestReason.BUYER_CANCEL_REQUEST);
        assertThat(OrderCancelService.reasonFor(null, paid, cooling))
                .isEqualTo(CancelRequestReason.BUYER_CANCEL_REQUEST);
        assertThat(OrderCancelService.truncate("x".repeat(300))).hasSize(200);
    }

    static OrderItemRow item(String type, String status) {
        OrderItemRow i = new OrderItemRow();
        i.itemType = type;
        i.aftersaleStatus = status;
        return i;
    }

    @Test
    void aftersaleSummaries() {
        assertThat(OrderAftersaleListener.summary(BigDecimal.ZERO, BigDecimal.TEN, BigDecimal.ZERO, BigDecimal.ONE))
                .isEqualTo(AftersaleSummary.NONE);
        assertThat(OrderAftersaleListener.summary(new BigDecimal("3"), BigDecimal.TEN, BigDecimal.ZERO, BigDecimal.ONE))
                .isEqualTo(AftersaleSummary.PARTIAL_REFUNDED);
        assertThat(OrderAftersaleListener.summary(BigDecimal.TEN, BigDecimal.TEN, BigDecimal.ONE, BigDecimal.ONE))
                .isEqualTo(AftersaleSummary.ALL_REFUNDED);
        assertThat(OrderAftersaleListener.summary(BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ONE, BigDecimal.ONE))
                .isEqualTo(AftersaleSummary.ALL_REFUNDED);
        assertThat(OrderAftersaleListener.orderSummary(List.of(item("GOODS", "IN_PROGRESS"), item("GOODS", "NONE"))))
                .isEqualTo(AftersaleSummary.IN_PROGRESS);
        assertThat(OrderAftersaleListener.orderSummary(List.of(item("GOODS", "ALL_REFUNDED"), item("GIFT", "NONE"))))
                .isEqualTo(AftersaleSummary.ALL_REFUNDED);
        assertThat(OrderAftersaleListener.orderSummary(List.of(item("GOODS", "ALL_REFUNDED"), item("GOODS", "NONE"))))
                .isEqualTo(AftersaleSummary.PARTIAL_REFUNDED);
        assertThat(OrderAftersaleListener.orderSummary(List.of(item("GOODS", "NONE"))))
                .isEqualTo(AftersaleSummary.NONE);
    }

    @Test
    void refundLedgerComponentCheck() {
        assertThat(RefundLedger.exceeds(new BigDecimal("15.00"), new BigDecimal("15.00")))
                .isFalse();
        assertThat(RefundLedger.exceeds(new BigDecimal("15.00"), new BigDecimal("15.01")))
                .isTrue();
        assertThat(RefundLedger.exceeds(new BigDecimal("-2.72"), new BigDecimal("-1.36")))
                .isFalse();
        assertThat(RefundLedger.exceeds(new BigDecimal("-2.72"), new BigDecimal("-2.73")))
                .isTrue();
        assertThat(RefundLedger.exceeds(new BigDecimal("-2.72"), new BigDecimal("1.00")))
                .isTrue();
        assertThat(RefundLedger.exceeds(BigDecimal.ZERO, new BigDecimal("0.01")))
                .isTrue();
        assertThat(RefundLedger.exceeds(BigDecimal.ZERO, BigDecimal.ZERO)).isFalse();
    }

    static RefundSplitBrief s(long item, String component, String amount) {
        return new RefundSplitBrief(item, component, "", null, Money.usd(amount));
    }

    static AftersaleRefunded refunded(List<RefundedItem> items, List<RefundSplitBrief> freight) {
        return new AftersaleRefunded(
                "e1",
                "AS1",
                Instant.EPOCH,
                "AS1",
                "PO1-1",
                "PO1",
                42L,
                1L,
                "RF1",
                Money.usd("1"),
                Money.zero(),
                Money.zero(),
                freight,
                Money.zero(),
                Money.zero(),
                Money.zero(),
                "BUYER",
                false,
                items,
                List.of(),
                null,
                null,
                false,
                null,
                false,
                "self.vsmall.2c");
    }

    @Test
    void taxReverseLines() {
        OrderItemRow row = new OrderItemRow();
        row.itemId = 11L;
        row.lineKey = "L1";
        RefundedItem item = new RefundedItem(
                11L,
                1L,
                1L,
                "GOODS",
                new Quantity(BigDecimal.ONE),
                Money.usd("13.99"),
                true,
                List.of(
                        s(11, "ITEM_PRICE", "15.00"),
                        s(11, "ORDER_PROMO", "-1.36"),
                        s(11, "COUPON", "-0.68"),
                        s(11, "TAX", "1.03")));
        var lines = OrderTaxReverseListener.lines(
                refunded(List.of(item), List.of(s(0, "FREIGHT", "6.99"), s(0, "TAX", "0.56"))), List.of(row));
        assertThat(lines).hasSize(2);
        assertThat(lines.get(0).lineRef()).isEqualTo("L1");
        assertThat(lines.get(0).taxableAmount()).isEqualTo(Money.usd("12.96"));
        assertThat(lines.get(0).taxAmount()).isEqualTo(Money.usd("1.03"));
        assertThat(lines.get(1).lineRef()).isEqualTo("SHIPPING:PO1-1");
        // 没有税的退款不调渠道
        RefundedItem noTax = new RefundedItem(
                11L,
                1L,
                1L,
                "GOODS",
                new Quantity(BigDecimal.ONE),
                Money.usd("5"),
                true,
                List.of(s(11, "ITEM_PRICE", "5.00")));
        assertThat(OrderTaxReverseListener.lines(refunded(List.of(noTax), null), List.of(row)))
                .isEmpty();
    }
}
