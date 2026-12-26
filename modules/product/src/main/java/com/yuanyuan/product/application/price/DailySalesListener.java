package com.yuanyuan.product.application.price;

import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.event.ConsumedEventGuard;
import com.yuanyuan.events.aftersale.AftersaleRefunded;
import com.yuanyuan.events.aftersale.RefundedItem;
import com.yuanyuan.events.trade.OrderLineBrief;
import com.yuanyuan.events.trade.OrderMarkedTest;
import com.yuanyuan.events.trade.OrderPaid;
import com.yuanyuan.product.application.ProductSupport;
import com.yuanyuan.product.infrastructure.price.OfferDailySalesMapper;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

/**
 * 每日净销量（phase1-closeout A16，iteration-4 #338）：price_daily.units_sold 的来源。
 * OrderPaid 的商品行（GOODS）按付款所在的站点业务日加数量；AftersaleRefunded 的商品行按退款所在的站点业务日减数量（不低于 0）。
 * 赠品与服务行不计，测试单不计（付款后才标的由 OrderMarkedTest 冲回，变更 iteration-5 #1056）。按 eventId 幂等（ConsumedEventGuard），同一事务写 offer_daily_sales 并回写当天已生成的 price_daily。
 *
 * <p>口径：退款冲减记在退款当天而不是原付款日（事件不带原付款时间；划线价证据看 90 天窗口，跨日偏差可接受）。
 */
@Component
class DailySalesListener {

    static final String GOODS = "GOODS";

    private final OfferDailySalesMapper sales;
    private final ConsumedEventGuard guard;
    private final Clock clock;

    DailySalesListener(OfferDailySalesMapper sales, ConsumedEventGuard guard, Clock clock) {
        this.sales = sales;
        this.guard = guard;
        this.clock = clock;
    }

    @ApplicationModuleListener
    void on(OrderPaid e) {
        if (e.testOrder() || !guard.firstTime(e.eventId(), "product.dailySales.paid")) {
            return;
        }
        apply(goods(e.lines()), e.paidAt() == null ? e.occurredAt() : e.paidAt(), false);
    }

    @ApplicationModuleListener
    void on(AftersaleRefunded e) {
        if (e.testOrder() || !guard.firstTime(e.eventId(), "product.dailySales.refunded")) {
            return;
        }
        Map<Long, BigDecimal> byOffer = new LinkedHashMap<>();
        if (e.items() != null) {
            for (RefundedItem i : e.items()) {
                Quantity q = i.quantity();
                if (GOODS.equals(i.itemType()) && q != null && q.isPositive()) {
                    byOffer.merge(i.offerId(), q.value(), BigDecimal::add);
                }
            }
        }
        apply(byOffer, e.occurredAt(), true);
    }

    @ApplicationModuleListener
    void on(OrderMarkedTest e) {
        if (!guard.firstTime(e.eventId(), "product.dailySales.markedTest")) {
            return;
        }
        // 先补回退款冲减、再扣掉付款累加：累加结果不低于 0，顺序反了同一天的净值会被截断
        for (OrderMarkedTest.Refund r : e.refunds()) {
            Map<Long, BigDecimal> byOffer = new LinkedHashMap<>();
            for (OrderMarkedTest.RefundedLine l : r.items()) {
                if (GOODS.equals(l.itemType())) {
                    byOffer.merge(l.offerId(), l.quantity().value(), BigDecimal::add);
                }
            }
            apply(byOffer, r.refundedAt(), false);
        }
        apply(goods(e.lines()), e.paidAt(), true);
    }

    private static Map<Long, BigDecimal> goods(List<OrderLineBrief> lines) {
        Map<Long, BigDecimal> byOffer = new LinkedHashMap<>();
        if (lines != null) {
            for (OrderLineBrief l : lines) {
                if (GOODS.equals(l.itemType()) && l.quantity() != null) {
                    byOffer.merge(l.offerId(), l.quantity().value(), BigDecimal::add);
                }
            }
        }
        return byOffer;
    }

    private void apply(Map<Long, BigDecimal> byOffer, Instant at, boolean negate) {
        if (byOffer.isEmpty()) {
            return;
        }
        LocalDate day = bizDate(at == null ? clock.instant() : at);
        LocalDateTime now = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        byOffer.forEach((offerId, qty) -> {
            sales.add(offerId, day, negate ? qty.negate() : qty, now);
            sales.syncPriceDaily(offerId, day);
        });
    }

    static LocalDate bizDate(Instant at) {
        return at.atZone(ProductSupport.BUSINESS_ZONE).toLocalDate();
    }
}
