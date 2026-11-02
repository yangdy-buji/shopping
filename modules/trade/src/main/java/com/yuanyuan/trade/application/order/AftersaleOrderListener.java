package com.yuanyuan.trade.application.order;

import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.event.ConsumedEventGuard;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.events.aftersale.AftersaleRefunded;
import com.yuanyuan.events.aftersale.AftersaleStatusChanged;
import com.yuanyuan.events.aftersale.RefundSplitBrief;
import com.yuanyuan.events.aftersale.RefundedItem;
import com.yuanyuan.events.trade.OrderClosed;
import com.yuanyuan.trade.api.CloseReason;
import com.yuanyuan.trade.infrastructure.AftersaleLedgerMapper;
import com.yuanyuan.trade.infrastructure.RefundDetailMapper;
import com.yuanyuan.trade.infrastructure.RefundDetailRow;
import com.yuanyuan.trade.infrastructure.TradeOrderRow;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;

/**
 * 交易订阅售后事件（交易“对订单的影响”、专题 10 §3；迭代 3 切片 3）：
 *
 * <ul>
 *   <li>AftersaleStatusChanged：子单 aftersale_status（进行中 IN_PROGRESS / 终态 NONE），付款后取消按钮据此置灰
 *   <li>AftersaleRefunded：按行拆分与退运费拆分写退款账本 order_refund_detail（与 order_amount_detail 同号），累加行已退金额与件数、
 *       子单已退并重算 refund_status；交付前全部退完的待发货子单转已关闭（ALL_REFUNDED，发 OrderClosed，wasPaid = true）
 * </ul>
 */
@Component
class AftersaleOrderListener {

    private static final Set<String> FINAL = Set.of("REFUNDED", "RESHIPPED", "CLOSED");

    private final ConsumedEventGuard guard;
    private final AftersaleLedgerMapper ledger;
    private final RefundDetailMapper refunds;
    private final OrderLines orders;
    private final IdGenerator ids;
    private final ApplicationEventPublisher publisher;
    private final Clock clock;

    AftersaleOrderListener(
            ConsumedEventGuard guard,
            AftersaleLedgerMapper ledger,
            RefundDetailMapper refunds,
            OrderLines orders,
            IdGenerator ids,
            ApplicationEventPublisher publisher,
            Clock clock) {
        this.guard = guard;
        this.ledger = ledger;
        this.refunds = refunds;
        this.orders = orders;
        this.ids = ids;
        this.publisher = publisher;
        this.clock = clock;
    }

    @ApplicationModuleListener
    void on(AftersaleStatusChanged e) {
        if (orders.order(e.orderNo()) == null || !guard.firstTime(e.eventId(), "trade.aftersaleStatus")) {
            return;
        }
        ledger.setAftersaleStatus(e.orderNo(), FINAL.contains(e.to()) ? "NONE" : "IN_PROGRESS", now());
    }

    @ApplicationModuleListener
    void on(AftersaleRefunded e) {
        TradeOrderRow o = orders.order(e.orderNo());
        if (o == null || !guard.firstTime(e.eventId(), "trade.aftersaleRefunded")) {
            return;
        }
        LocalDateTime now = now();
        Map<String, RefundDetailRow> rows = new LinkedHashMap<>();
        BigDecimal total = BigDecimal.ZERO;
        for (RefundedItem it : e.items()) {
            boolean quantityPut = false;
            for (RefundSplitBrief s : it.splits()) {
                RefundDetailRow r = row(e, it.itemId(), s, now);
                if (!quantityPut && "ITEM_PRICE".equals(s.component())) {
                    r.quantity = it.quantity().value();
                    quantityPut = true;
                }
                merge(rows, r);
            }
            ledger.addItemRefunded(
                    it.itemId(), it.amount().amount(), it.quantity().value(), now);
            total = total.add(it.amount().amount());
        }
        for (RefundSplitBrief s : e.freightSplits()) {
            merge(rows, row(e, 0L, s, now));
            total = total.add(s.amount().amount());
        }
        rows.values().forEach(refunds::insert);
        ledger.addOrderRefunded(e.orderNo(), total, now);
        if (ledger.closeRefunded(e.orderNo(), now) == 1) {
            orders.log(e.orderNo(), "WAIT_SHIP", "CLOSED", "ALL_REFUNDED", "SYSTEM", null, e.aftersaleNo(), now);
            publisher.publishEvent(new OrderClosed(
                    DomainEvent.newEventId(),
                    e.orderNo(),
                    clock.instant(),
                    o.parentOrderNo,
                    o.userId,
                    o.sellerId,
                    CloseReason.ALL_REFUNDED.name(),
                    true,
                    OrderEvents.lines(orders.itemsOf(e.orderNo()))));
        }
    }

    private RefundDetailRow row(AftersaleRefunded e, long itemId, RefundSplitBrief s, LocalDateTime now) {
        RefundDetailRow r = new RefundDetailRow();
        r.id = ids.nextId();
        r.orderNo = e.orderNo();
        r.itemId = itemId;
        r.bizType = "AFTERSALE";
        r.bizNo = e.aftersaleNo();
        r.refundNo = e.refundNo() == null ? e.aftersaleNo() : e.refundNo();
        r.component = s.component();
        r.sourceId = s.sourceId() == null ? "" : s.sourceId();
        r.bearer = s.bearer();
        r.amount = s.amount().amount();
        r.quantity = BigDecimal.ZERO;
        r.currency = s.amount().currency().getCurrencyCode();
        r.createdAt = now;
        return r;
    }

    private static void merge(Map<String, RefundDetailRow> rows, RefundDetailRow r) {
        rows.merge(r.itemId + "|" + r.component + "|" + r.sourceId, r, (a, b) -> {
            a.amount = a.amount.add(b.amount);
            a.quantity = a.quantity.add(b.quantity);
            return a;
        });
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }
}
