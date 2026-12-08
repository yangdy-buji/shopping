package com.yuanyuan.trade.application.order;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.trade.infrastructure.OrderItemRow;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 实付 0 的子单退款后是否关单按件判断（变更 iteration-5 #845）。 */
class ZeroPayRefundCloseTest {

    static OrderItemRow row(String type, int qty, int refunded) {
        OrderItemRow r = new OrderItemRow();
        r.itemType = type;
        r.quantity = BigDecimal.valueOf(qty);
        r.refundedQuantity = BigDecimal.valueOf(refunded);
        return r;
    }

    @Test
    void paidSubOrderIsLeftToTheAmountRule() {
        assertThat(OrderAftersaleListener.zeroPayStillOpen(new BigDecimal("10.00"), List.of(row("GOODS", 2, 0))))
                .isFalse();
    }

    @Test
    void zeroPaySubOrderStaysOpenWhileAnyLineIsNotFullyRefunded() {
        List<OrderItemRow> rows = List.of(row("GOODS", 1, 1), row("GOODS", 2, 1));
        assertThat(OrderAftersaleListener.zeroPayStillOpen(BigDecimal.ZERO, rows))
                .isTrue();
        assertThat(OrderAftersaleListener.zeroPayStillOpen(null, rows)).isTrue();
    }

    @Test
    void zeroPaySubOrderClosesWhenEveryNonGiftLineIsRefundedEvenIfGiftsAreKept() {
        List<OrderItemRow> rows = List.of(row("GOODS", 1, 1), row("SERVICE", 1, 1), row("GIFT", 1, 0));
        assertThat(OrderAftersaleListener.zeroPayStillOpen(BigDecimal.ZERO, rows))
                .isFalse();
    }

    @Test
    void giftOnlySubOrderLooksAtTheGiftLines() {
        assertThat(OrderAftersaleListener.zeroPayStillOpen(BigDecimal.ZERO, List.of(row("GIFT", 2, 1))))
                .isTrue();
        assertThat(OrderAftersaleListener.zeroPayStillOpen(BigDecimal.ZERO, List.of(row("GIFT", 2, 2))))
                .isFalse();
    }
}
