package com.yuanyuan.events.trade;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import java.time.Instant;
import java.util.List;

/**
 * 已付款的子单事后被运营标为测试单（变更 iteration-5 #1056）：付款时已计入的看板、销量、归因要冲回。每个子单一条，同一子单只发一次
 * （付款后测试标不能撤销）。付款前就带标的订单不发本事件，由 OrderPaid.testOrder 直接排除。bizNo = orderNo。
 *
 * <p>带上冲回需要的全部数据，消费方不反查交易模块：付款时的行与金额同 OrderPaid，退款为标记前已到账的售后退款。
 *
 * @param soleOrderOfDay 该买家付款当天在同一商家、同一业务身份下没有其他非测试的已付子单：看板的当日买家数要减掉
 */
public record OrderMarkedTest(
        String eventId,
        String bizNo,
        Instant occurredAt,
        String parentOrderNo,
        long userId,
        long sellerId,
        Instant paidAt,
        List<OrderLineBrief> lines,
        Money payAmount,
        Money taxAmount,
        Money regulatoryFeeAmount,
        List<Refund> refunds,
        boolean soleOrderOfDay,
        String bizCode)
        implements DomainEvent, BizCoded {

    public OrderMarkedTest {
        bizCode = bizCode == null ? "" : bizCode;
        lines = lines == null ? List.of() : List.copyOf(lines);
        refunds = refunds == null ? List.of() : List.copyOf(refunds);
    }

    /** 一笔已到账的售后退款；total 含运费，items 只有商品行。 */
    public record Refund(Instant refundedAt, Money total, List<RefundedLine> items) {}

    public record RefundedLine(long offerId, long productId, String itemType, Quantity quantity, Money amount) {}
}
