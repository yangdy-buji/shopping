package com.yuanyuan.trade.application.order;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.trade.infrastructure.ParentOrderRow;
import com.yuanyuan.trade.infrastructure.TradeOrderRow;
import java.math.BigDecimal;
import java.time.LocalDate;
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

    @Test
    void chinaSiteSubtitlesAreChinese() {
        assertThat(OrderViews.subText(closed("FULL"), parent("64.95"), true)).isEqualTo("已退款");
        assertThat(OrderViews.subText(closed("PARTIAL"), parent("64.95"), true)).isEqualTo("部分退款");
        assertThat(OrderViews.subText(closed("FULL"), parent("0.00"), true)).isNull();
        TradeOrderRow cancelling = new TradeOrderRow();
        cancelling.status = "WAIT_SHIP";
        cancelling.cancelRequestNo = "CR1";
        assertThat(OrderViews.subText(cancelling, parent("64.95"), true)).isEqualTo("取消处理中");
        assertThat(OrderViews.subText(cancelling, parent("64.95"), false)).isEqualTo("Cancellation requested");
        TradeOrderRow unpaid = new TradeOrderRow();
        unpaid.status = "WAIT_PAY";
        assertThat(OrderViews.subText(unpaid, null, true)).contains("付款期限");
    }

    @Test
    void promisedDateReadsLikeTheEmails() {
        TradeOrderRow o = new TradeOrderRow();
        o.status = "WAIT_SHIP";
        o.promisedDeliveryTo = LocalDate.of(2026, 12, 30);
        assertThat(OrderViews.subText(o, parent("25.30"), false)).isEqualTo("Arrives by Dec 30, 2026");
        assertThat(OrderViews.subText(o, parent("25.30"), true)).isEqualTo("预计 2026-12-30 前送达");
        // 有区间时与结算页一致给区间
        o.promisedDeliveryFrom = LocalDate.of(2026, 12, 24);
        assertThat(OrderViews.subText(o, parent("25.30"), false)).isEqualTo("Arrives Dec 24 – Dec 30, 2026");
        assertThat(OrderViews.subText(o, parent("25.30"), true)).isEqualTo("预计 2026-12-24 至 2026-12-30 送达");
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
