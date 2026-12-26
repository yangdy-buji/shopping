package com.yuanyuan.trade.application.order;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.events.trade.OrderMarkedTest;
import com.yuanyuan.trade.infrastructure.OrderItemRow;
import com.yuanyuan.trade.infrastructure.ParentOrderRow;
import com.yuanyuan.trade.infrastructure.RefundDetailMapper;
import com.yuanyuan.trade.infrastructure.RefundDetailRow;
import com.yuanyuan.trade.infrastructure.TradeOrderMapper;
import com.yuanyuan.trade.infrastructure.TradeOrderRow;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Currency;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

/** 付款后补打测试标：按子单发 {@link OrderMarkedTest}，带上付款与已到账售后退款的数据，供统计冲回（变更 iteration-5 #1056）。 */
@Component
class TestOrderMarks {

    private final OrderLines lines;
    private final TradeOrderMapper orders;
    private final RefundDetailMapper refunds;
    private final ApplicationEventPublisher events;
    private final Clock clock;

    TestOrderMarks(
            OrderLines lines,
            TradeOrderMapper orders,
            RefundDetailMapper refunds,
            ApplicationEventPublisher events,
            Clock clock) {
        this.lines = lines;
        this.orders = orders;
        this.refunds = refunds;
        this.events = events;
        this.clock = clock;
    }

    void publishMarked(ParentOrderRow p, List<TradeOrderRow> subs) {
        for (TradeOrderRow o : subs) {
            if (o.paidAt == null) {
                continue;
            }
            List<OrderItemRow> items = lines.itemsOf(o.orderNo);
            events.publishEvent(new OrderMarkedTest(
                    DomainEvent.newEventId(),
                    o.orderNo,
                    clock.instant(),
                    p.parentOrderNo,
                    o.userId,
                    o.sellerId,
                    o.paidAt.toInstant(ZoneOffset.UTC),
                    OrderEvents.lines(items),
                    Money.of(o.payAmount, SiteContext.currency()),
                    Money.of(o.taxAmount, SiteContext.currency()),
                    Money.of(o.regulatoryFeeAmount, SiteContext.currency()),
                    refunds(o.orderNo, items),
                    soleOrderOfDay(o),
                    o.bizCode));
        }
    }

    /** 只取售后退款：看板与销量只按 AftersaleRefunded 冲减，改地址退差价等从未计入。 */
    private List<OrderMarkedTest.Refund> refunds(String orderNo, List<OrderItemRow> items) {
        Map<Long, OrderItemRow> byId = items.stream().collect(Collectors.toMap(i -> i.itemId, Function.identity()));
        return refundsOf(
                refunds.selectList(new QueryWrapper<RefundDetailRow>()
                        .eq("order_no", orderNo)
                        .eq("biz_type", "AFTERSALE")
                        .orderByAsc("id")),
                byId);
    }

    static List<OrderMarkedTest.Refund> refundsOf(List<RefundDetailRow> rows, Map<Long, OrderItemRow> items) {
        Map<String, List<RefundDetailRow>> byBiz =
                rows.stream().collect(Collectors.groupingBy(r -> r.bizNo, LinkedHashMap::new, Collectors.toList()));
        List<OrderMarkedTest.Refund> out = new ArrayList<>();
        for (List<RefundDetailRow> group : byBiz.values()) {
            Map<Long, BigDecimal> amounts = new LinkedHashMap<>();
            Map<Long, BigDecimal> quantities = new LinkedHashMap<>();
            BigDecimal total = BigDecimal.ZERO;
            for (RefundDetailRow r : group) {
                total = total.add(r.amount);
                amounts.merge(r.itemId, r.amount, BigDecimal::add);
                // 件数在同一行的每个组件上重复记，取最大值
                quantities.merge(r.itemId, r.quantity == null ? BigDecimal.ZERO : r.quantity, BigDecimal::max);
            }
            Currency currency = Currency.getInstance(group.getFirst().currency);
            List<OrderMarkedTest.RefundedLine> refunded = new ArrayList<>();
            amounts.forEach((itemId, amount) -> {
                OrderItemRow i = items.get(itemId);
                if (i != null) {
                    refunded.add(new OrderMarkedTest.RefundedLine(
                            i.offerId,
                            i.productId,
                            i.itemType,
                            new Quantity(quantities.get(itemId)),
                            Money.of(amount, currency)));
                }
            });
            out.add(new OrderMarkedTest.Refund(
                    group.getFirst().createdAt.toInstant(ZoneOffset.UTC), Money.of(total, currency), refunded));
        }
        return out;
    }

    private boolean soleOrderOfDay(TradeOrderRow o) {
        Instant paid = o.paidAt.toInstant(ZoneOffset.UTC);
        LocalDate day = paid.atZone(FulfillCommands.BUSINESS_ZONE).toLocalDate();
        LocalDateTime from = utc(day);
        LocalDateTime to = utc(day.plusDays(1));
        return orders.selectCount(new QueryWrapper<TradeOrderRow>()
                        .eq("user_id", o.userId)
                        .eq("seller_id", o.sellerId)
                        .eq("biz_code", o.bizCode)
                        .ne("parent_order_no", o.parentOrderNo)
                        .ge("paid_at", from)
                        .lt("paid_at", to)
                        .apply(OrderSql.NOT_TEST))
                == 0;
    }

    private static LocalDateTime utc(LocalDate day) {
        return LocalDateTime.ofInstant(
                day.atStartOfDay(FulfillCommands.BUSINESS_ZONE).toInstant(), ZoneOffset.UTC);
    }
}
