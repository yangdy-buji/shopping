package com.yuanyuan.aftersale.application;

import com.yuanyuan.aftersale.api.AftersaleAction;
import com.yuanyuan.aftersale.api.AftersaleStatus;
import com.yuanyuan.aftersale.api.SystemTrigger;
import com.yuanyuan.aftersale.application.AftersaleStore.Actor;
import com.yuanyuan.aftersale.application.AftersaleStore.Agg;
import com.yuanyuan.aftersale.application.OrderFactsService.OrderContext;
import com.yuanyuan.aftersale.domain.RefundMath;
import com.yuanyuan.aftersale.domain.RefundMath.LineFacts;
import com.yuanyuan.aftersale.infrastructure.AftersaleRows.ItemRow;
import com.yuanyuan.aftersale.infrastructure.AftersaleRows.OrderRow;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.cs.api.Priority;
import com.yuanyuan.fulfillment.api.FulfillmentApi;
import com.yuanyuan.fulfillment.api.FulfillmentApi.InterceptCommand;
import com.yuanyuan.fulfillment.api.FulfillmentApi.InterceptLine;
import com.yuanyuan.fulfillment.api.FulfillmentApi.InterceptResultView;
import com.yuanyuan.pricing.core.ItemType;
import com.yuanyuan.trade.api.TradeInternalApi.ItemForAftersale;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/**
 * 拦截（未发货仅退款，设计“系统发起的售后”、专题“交易状态机与钱货一致性”§2 先锁货再退钱）：先暂停自动打单并按行拦截，
 * 只对拦截成功的件数进入退款；拦截失败的行移出售后单，全部失败则关闭并（系统发起时）转客服。从 AftersaleFlow 拆出。
 */
@Component
class InterceptFlow {

    private final AftersaleSupport s;
    private final AftersaleStore store;
    private final OrderFactsService facts;
    private final RefundFlow refund;
    private final FulfillmentApi fulfillment;
    private final AftersaleCloser closer;
    private final ServiceWorkOrders services;

    InterceptFlow(
            AftersaleSupport s,
            AftersaleStore store,
            OrderFactsService facts,
            RefundFlow refund,
            FulfillmentApi fulfillment,
            AftersaleCloser closer,
            ServiceWorkOrders services) {
        this.services = services;
        this.s = s;
        this.store = store;
        this.facts = facts;
        this.refund = refund;
        this.fulfillment = fulfillment;
        this.closer = closer;
    }

    // ================================================================ 拦截（未发货仅退款）

    /** 一行拦截结果（同步返回与 InterceptResult 事件共用）。 */
    record InterceptOutcome(long itemId, Quantity intercepted, boolean success, String reason) {}

    /** 暂停自动打单并按行拦截；自营仓同步出结果，3PL 等 InterceptResult 事件。 */
    void intercept(Agg a) {
        OrderRow o = a.o;
        if (ServiceWorkOrders.allService(a)) {
            // 服务行的“拦截”即取消工单（售后“增值服务”）：已开工取消失败，售后关闭并提示
            OrderContext ctx = facts.load(o.orderNo, o.aftersaleNo, false);
            applyIntercept(a, services.cancelAll(a, id -> ctx.line(id).remainingQty()));
            return;
        }
        fulfillment.holdDelivery(o.aftersaleNo, o.orderNo, a.itemIds());
        List<InterceptLine> lines = a.items.stream()
                .map(i -> new InterceptLine(i.itemId, new Quantity(i.quantity)))
                .toList();
        InterceptResultView r = fulfillment.interceptDelivery(new InterceptCommand(o.aftersaleNo, o.orderNo, lines));
        if (r != null && !r.pending()) {
            applyIntercept(
                    a,
                    r.lines().stream()
                            .map(l -> new InterceptOutcome(l.itemId(), l.intercepted(), l.success(), l.reason()))
                            .toList());
        }
    }

    /**
     * 拦截结果：成功的行进入退款（只退成功的件数），失败的行移出售后单并释放行锁；全部失败则关闭（系统发起的转客服待办）。
     * 子单全部商品在未发货时退款，运费全退。重复结果（已不在拦截中）忽略。
     */
    void applyIntercept(Agg a, List<InterceptOutcome> outcomes) {
        if (a.status() != AftersaleStatus.INTERCEPTING) {
            return;
        }
        OrderRow o = a.o;
        Map<Long, InterceptOutcome> byItem = new HashMap<>();
        for (InterceptOutcome x : outcomes) {
            byItem.put(x.itemId(), x);
        }
        OrderContext ctx = facts.load(o.orderNo, o.aftersaleNo, false);
        List<Long> failed = new ArrayList<>();
        for (ItemRow it : a.items) {
            InterceptOutcome x = byItem.get(it.itemId);
            boolean ok = x != null
                    && x.success()
                    && x.intercepted() != null
                    && x.intercepted().isPositive();
            if (!ok) {
                failed.add(it.itemId);
                store.lines.deleteItem(o.aftersaleNo, it.itemId);
                store.lines.unlockItem(it.itemId, o.aftersaleNo);
                continue;
            }
            if (x.intercepted().compareTo(new Quantity(it.quantity)) < 0) {
                it.quantity = x.intercepted().value();
                LineFacts lf = ctx.line(it.itemId);
                Money cap = ItemType.GIFT.name().equals(it.itemType)
                        ? Money.zero(SiteContext.currency())
                        : RefundMath.quantityCap(lf, x.intercepted());
                it.maxRefundable = cap.amount();
                it.applyAmount = cap.amount();
            }
            it.approvedAmount = it.applyAmount;
            it.updatedAt = s.nowUtc();
            store.lines.updateItem(it);
        }
        a.items = store.lines.items(o.aftersaleNo);
        // 移除的行随之后的状态事件带给交易，恢复行的售后汇总（否则一直“售后中”，挡住签收后的退货与再次取消，cn-#69）
        a.released = List.copyOf(failed);
        boolean systemCase = o.systemTrigger != null
                && !SystemTrigger.BUYER_CANCEL_IN_COOLING.name().equals(o.systemTrigger)
                && !SystemTrigger.BUYER_CANCEL_REQUEST.name().equals(o.systemTrigger);
        if (a.items.isEmpty()) {
            closer.close(
                    a,
                    "INTERCEPT_FAILED",
                    Actor.SYSTEM,
                    AftersaleAction.INTERCEPT_FAILED,
                    "Items not intercepted: " + failed);
            if (systemCase || "SELLER".equals(o.initiator)) {
                closer.openCase(a, "INTERCEPT_FAILED", "Intercept failed, items already shipped", Priority.P2);
            }
            return;
        }
        if (!failed.isEmpty()) {
            store.log(
                    o.aftersaleNo,
                    Actor.SYSTEM,
                    AftersaleAction.INTERCEPT_FAILED,
                    null,
                    null,
                    "Removed shipped items " + failed,
                    null,
                    true);
            if (systemCase) {
                closer.openCase(
                        a, "INTERCEPT_FAILED", "Partially intercepted, some items already shipped", Priority.P2);
            }
        }
        BigDecimal sum = BigDecimal.ZERO;
        for (ItemRow it : a.items) {
            sum = sum.add(it.applyAmount);
        }
        o.applyAmount = sum;
        if (!ServiceWorkOrders.allService(a) && coversWholeOrder(ctx, a.items)) {
            o.refundFreightAmount = ctx.facts().freightBalance().amount();
        }
        refund.start(a, Actor.SYSTEM, AftersaleAction.INTERCEPT_OK, null);
    }

    /** 本单是否退完子单全部剩余商品（且都未发出）：此时运费全退。 */
    static boolean coversWholeOrder(OrderContext ctx, List<ItemRow> items) {
        Map<Long, BigDecimal> q = new HashMap<>();
        for (ItemRow it : items) {
            q.put(it.itemId, it.quantity);
        }
        for (LineFacts l : ctx.lines().values()) {
            ItemForAftersale it = ctx.items().get(l.itemId());
            // 服务行不影响运费：主商品全部未发货退款时运费全退，服务费由联动售后单另退
            if (it != null && it.itemType() == ItemType.SERVICE) {
                continue;
            }
            if (it != null && it.shippedAt() != null) {
                return false;
            }
            BigDecimal mine = q.getOrDefault(l.itemId(), BigDecimal.ZERO);
            if (l.remainingQty().value().compareTo(mine) > 0) {
                return false;
            }
        }
        return true;
    }
}
