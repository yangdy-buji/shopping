package com.yuanyuan.trade.application.order;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.trade.infrastructure.ParentOrderRow;
import com.yuanyuan.trade.infrastructure.TradeOrderRow;
import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

/** 零元单取消 / 退货后的副标题（变更 iteration-5 #783）：没有退回的钱，不显示 “Refunded”；付了钱的订单照旧。 */
class ZeroPayOrderTextTest {

    @Test
    void zeroPayOrderShowsNoRefundSubtitle() {
        assertThat(OrderViews.subText(closed("FULL"), parent("0.00"))).isNull();
        assertThat(OrderViews.subText(closed("PARTIAL"), parent("0.00"))).isNull();
        assertThat(OrderViews.zeroPay(parent("0.00"))).isTrue();
    }

    @Test
    void paidOrderKeepsRefundSubtitle() {
        assertThat(OrderViews.subText(closed("FULL"), parent("25.30"))).isEqualTo("Refunded");
        assertThat(OrderViews.subText(closed("PARTIAL"), parent("25.30"))).isEqualTo("Partially refunded");
        assertThat(OrderViews.zeroPay(parent("25.30"))).isFalse();
        assertThat(OrderViews.zeroPay(null)).isFalse();
    }

    private static TradeOrderRow closed(String refundStatus) {
        TradeOrderRow o = new TradeOrderRow();
        o.status = "CLOSED";
        o.refundStatus = refundStatus;
        return o;
    }

    private static ParentOrderRow parent(String pay) {
        ParentOrderRow p = new ParentOrderRow();
        p.totalPayAmount = new BigDecimal(pay);
        return p;
    }
}
