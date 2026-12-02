package com.yuanyuan.aftersale.application;

import com.yuanyuan.aftersale.api.AftersaleAction;
import com.yuanyuan.aftersale.api.AftersaleStatus;
import com.yuanyuan.aftersale.application.AftersaleStore.Actor;
import com.yuanyuan.aftersale.application.AftersaleStore.Agg;
import com.yuanyuan.aftersale.application.OrderFactsService.OrderContext;
import com.yuanyuan.aftersale.domain.RefundMath;
import com.yuanyuan.aftersale.infrastructure.AftersaleRows.ItemRow;
import com.yuanyuan.aftersale.infrastructure.AftersaleRows.OrderRow;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.events.aftersale.AftersaleReshipped;
import com.yuanyuan.events.aftersale.ReshipLineBrief;
import com.yuanyuan.fulfillment.api.FulfillmentApi;
import com.yuanyuan.fulfillment.api.FulfillmentApi.ReshipAllocation;
import com.yuanyuan.fulfillment.api.FulfillmentApi.ReshipCommand;
import com.yuanyuan.fulfillment.api.FulfillmentApi.ReshipView;
import com.yuanyuan.inventory.api.StockApi;
import com.yuanyuan.inventory.api.StockApi.AllocationView;
import com.yuanyuan.inventory.api.StockShortageException;
import com.yuanyuan.pricing.core.ItemType;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * 补发（设计“补发”）：库存按售后单号扣减（独立事务，缺货不污染外层事务）→ 履约建补发发货单 → 出库后已补发；
 * 无货可补时转按件退款。由提交后回调与补偿任务驱动（幂等：已有补发发货单即跳过）。从 AftersaleFlow 拆出。
 */
@Component
class ReshipFlow {

    private final AftersaleSupport s;
    private final AftersaleStore store;
    private final OrderFactsService facts;
    private final RefundFlow refund;
    private final StockApi stock;
    private final FulfillmentApi fulfillment;
    private final RedeliveryAddresses redelivery;
    private final NotReceivedFreight notReceivedFreight;

    ReshipFlow(
            AftersaleSupport s,
            AftersaleStore store,
            OrderFactsService facts,
            RefundFlow refund,
            StockApi stock,
            FulfillmentApi fulfillment,
            RedeliveryAddresses redelivery,
            NotReceivedFreight notReceivedFreight) {
        this.notReceivedFreight = notReceivedFreight;
        this.s = s;
        this.store = store;
        this.facts = facts;
        this.refund = refund;
        this.stock = stock;
        this.fulfillment = fulfillment;
        this.redelivery = redelivery;
    }

    // ================================================================ 补发

    void scheduleReship(String no) {
        s.afterCommit("reship " + no, () -> reship(no));
    }

    /** 补发中：库存按售后单号扣减（独立事务，缺货不污染本事务）→ 履约建补发发货单；无货可补转按件退款。 */
    void reship(String no) {
        s.txNew(st -> {
            Agg a = store.lock(no);
            if (a.status() != AftersaleStatus.RESHIPPING || a.o.reshipDeliveryNo != null) {
                return null;
            }
            List<StockApi.ReshipLine> lines = a.items.stream()
                    .filter(i -> ItemType.GOODS.name().equals(i.itemType) && i.quantity.signum() > 0)
                    .map(i -> new StockApi.ReshipLine(
                            i.itemId, i.offerId, i.productId == null ? 0L : i.productId, new Quantity(i.quantity)))
                    .toList();
            List<AllocationView> allocations;
            try {
                allocations = s.txNew(x -> stock.deductForReship(
                        new StockApi.ReshipDeductCommand(no, a.o.orderNo, a.o.sellerId, lines, null)));
            } catch (StockShortageException e) {
                reshipToRefund(a);
                return null;
            }
            ReshipView v = fulfillment.createReshipDelivery(new ReshipCommand(
                    no,
                    a.o.orderNo,
                    allocations.stream()
                            .map(x -> new ReshipAllocation(
                                    x.itemId(), x.warehouse().id(), x.quantity()))
                            .toList(),
                    // 退回发件人改地址重发（#382）：新地址；其余沿用原收货地址
                    redelivery.load(no)));
            a.o.reshipDeliveryNo = v.deliveryNos() == null || v.deliveryNos().isEmpty()
                    ? null
                    : v.deliveryNos().getFirst();
            store.save(a.o);
            store.log(
                    no,
                    Actor.SYSTEM,
                    AftersaleAction.RESHIP_APPROVED,
                    null,
                    null,
                    "Reship delivery " + a.o.reshipDeliveryNo,
                    null,
                    true);
            return null;
        });
    }

    /** 无货可补：转为按件退款（按件上限）。 */
    void reshipToRefund(Agg a) {
        OrderContext ctx = facts.load(a.o.orderNo, a.no(), false);
        for (ItemRow it : a.items) {
            Money cap = ItemType.GOODS.name().equals(it.itemType)
                    ? RefundMath.quantityCap(ctx.line(it.itemId), new Quantity(it.quantity))
                    : Money.zero(SiteContext.currency());
            it.applyAmount = cap.amount();
            it.approvedAmount = cap.amount();
            it.maxRefundable = cap.amount();
            it.updatedAt = s.nowUtc();
            store.lines.updateItem(it);
        }
        store.keepAllGifts(a);
        // 丢件 / 未收到货选了补发、无货转退款：与直接选退款同一口径退运费（E27，#710）
        notReceivedFreight.apply(a, ctx);
        refund.start(a, Actor.SYSTEM, AftersaleAction.RESHIP_APPROVED, "Out of stock, refunding instead");
    }

    /** 补发包裹出库（ReshipDeliveryShipped）：补发中 → 已补发。 */
    void onReshipShipped(Agg a, String deliveryNo) {
        if (a.status() == AftersaleStatus.RESHIPPED) {
            return;
        }
        if (a.status() != AftersaleStatus.RESHIPPING) {
            store.warnIllegal("ReshipDeliveryShipped", a);
            return;
        }
        a.o.reshipDeliveryNo = deliveryNo;
        store.move(a, AftersaleStatus.RESHIPPED, null, null, Actor.SYSTEM, AftersaleAction.RESHIP_SHIPPED, deliveryNo);
        refund.releaseAll(a);
        OrderRow o = a.o;
        s.publisher.publishEvent(new AftersaleReshipped(
                DomainEvent.newEventId(),
                o.aftersaleNo,
                s.now(),
                o.aftersaleNo,
                o.orderNo,
                o.userId,
                o.sellerId,
                deliveryNo,
                a.items.stream()
                        .filter(i -> ItemType.GOODS.name().equals(i.itemType))
                        .map(i -> new ReshipLineBrief(
                                i.itemId, i.offerId, i.productId == null ? 0L : i.productId, new Quantity(i.quantity)))
                        .toList(),
                o.responsibility,
                o.reasonCode,
                o.bizCode));
    }
}
