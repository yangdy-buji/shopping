package com.yuanyuan.trade.application.order;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.common.Quantity;
import com.yuanyuan.events.trade.OrderMarkedTest;
import com.yuanyuan.trade.infrastructure.OrderItemRow;
import com.yuanyuan.trade.infrastructure.RefundDetailRow;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** 付款后补测试标时带出的退款：按售后单合并，同一行的多个金额组件只计一次件数。 */
class TestOrderMarksTest {

    static RefundDetailRow row(String biz, long item, String amount, String qty) {
        RefundDetailRow r = new RefundDetailRow();
        r.bizNo = biz;
        r.itemId = item;
        r.amount = new BigDecimal(amount);
        r.quantity = new BigDecimal(qty);
        r.currency = "USD";
        r.createdAt = LocalDateTime.of(2026, 12, 20, 10, 0);
        return r;
    }

    @Test
    void componentsOfOneLineAreSummedAndQuantityIsCountedOnce() {
        OrderItemRow item = new OrderItemRow();
        item.itemId = 5L;
        item.offerId = 7L;
        item.productId = 9L;
        item.itemType = "GOODS";
        List<OrderMarkedTest.Refund> out = TestOrderMarks.refundsOf(
                List.of(
                        row("A1", 5, "10.00", "2"),
                        row("A1", 5, "0.80", "2"),
                        row("A1", 0, "3.00", "0"),
                        row("A2", 5, "5.00", "1")),
                Map.of(5L, item));
        assertThat(out).hasSize(2);
        assertThat(out.getFirst().total().amount()).isEqualByComparingTo("13.80");
        assertThat(out.getFirst().items()).singleElement().satisfies(l -> {
            assertThat(l.offerId()).isEqualTo(7);
            assertThat(l.quantity()).isEqualTo(Quantity.of(2));
            assertThat(l.amount().amount()).isEqualByComparingTo("10.80");
        });
        assertThat(out.get(1).total().amount()).isEqualByComparingTo("5.00");
    }
}
