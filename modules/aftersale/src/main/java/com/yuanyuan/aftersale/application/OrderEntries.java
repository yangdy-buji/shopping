package com.yuanyuan.aftersale.application;

import com.yuanyuan.aftersale.application.OrderFactsService.OrderContext;
import com.yuanyuan.aftersale.domain.ReturnPolicyEngine;
import com.yuanyuan.aftersale.domain.ReturnPolicyEngine.PolicyConfig;
import com.yuanyuan.aftersale.domain.ReturnPolicyEngine.PolicySnapshot;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.pricing.core.ItemType;
import com.yuanyuan.trade.api.ActionView;
import com.yuanyuan.trade.api.OrderActionCodes;
import com.yuanyuan.trade.api.OrderStatus;
import com.yuanyuan.trade.api.TradeInternalApi.ItemForAftersale;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/** 买家订单详情上的售后入口（变更 iteration-5 #1048）：展示与 {@link AftersaleEligibility}、{@link NotReceivedClaims} 的受理条件一致。 */
@Component
class OrderEntries {

    private final AftersaleSupport s;
    private final AftersaleStore store;
    private final OrderFactsService facts;
    private final PickupLimits pickupLimits;

    OrderEntries(AftersaleSupport s, AftersaleStore store, OrderFactsService facts, PickupLimits pickupLimits) {
        this.pickupLimits = pickupLimits;
        this.s = s;
        this.store = store;
        this.facts = facts;
    }

    List<ActionView> of(String orderNo) {
        OrderContext ctx = facts.load(orderNo, "", false);
        Set<Long> locked = ctx.items().keySet().stream()
                .filter(id -> store.lines.itemLockOwner(id) != null)
                .collect(Collectors.toSet());
        if (pickupLimits.block(ctx, false) != null) {
            // 逾期未取已结案：只留进行中售后的查看入口（客服发起的退款），不能新申请
            return locked.stream()
                    .sorted()
                    .map(id -> enabled(OrderActionCodes.VIEW_RETURN + ":" + id))
                    .toList();
        }
        return entries(ctx, locked, it -> facts.policyOf(ctx, it), s.policy(), s.now(), SiteContext.chinaSite());
    }

    /** @param locked 有进行中售后的行 */
    static List<ActionView> entries(
            OrderContext ctx,
            Set<Long> locked,
            Function<ItemForAftersale, PolicySnapshot> policies,
            PolicyConfig cfg,
            Instant now,
            boolean chinaSite) {
        OrderStatus status = ctx.order().status();
        if (status != OrderStatus.SHIPPED && status != OrderStatus.COMPLETED) {
            return List.of();
        }
        List<ActionView> out = new ArrayList<>();
        for (ItemForAftersale it : ctx.items().values()) {
            if (it.itemType() != ItemType.GOODS) {
                continue;
            }
            if (locked.contains(it.itemId())) {
                out.add(enabled(OrderActionCodes.VIEW_RETURN + ":" + it.itemId()));
            } else if (canApply(ctx, it, policies.apply(it), cfg, now, chinaSite)) {
                out.add(enabled(OrderActionCodes.APPLY_RETURN + ":" + it.itemId()));
            }
        }
        if (canReportNotReceived(ctx, locked, cfg, now)) {
            out.add(enabled(OrderActionCodes.REPORT_NOT_RECEIVED));
        }
        return out;
    }

    /**
     * 该行还有可退件数且在可申请期内。实物另看到货：美国站该行签收后（或订单已完成）才给，运输途中走“没收到包裹”；
     * 中国站买家在途就可以申请退款，发货后即给。
     */
    private static boolean canApply(
            OrderContext ctx,
            ItemForAftersale it,
            PolicySnapshot policy,
            PolicyConfig cfg,
            Instant now,
            boolean chinaSite) {
        if (!ctx.line(it.itemId()).remainingQty().isPositive()) {
            return false;
        }
        if (VirtualAftersale.isVirtual(ctx)) {
            return true;
        }
        boolean arrived = it.signedAt() != null || ctx.order().status() == OrderStatus.COMPLETED;
        return it.shippedAt() != null
                && (chinaSite || arrived)
                && !ReturnPolicyEngine.allowedTypes(policy, ctx.timing(it.itemId()), cfg, now)
                        .isEmpty();
    }

    /** 不指定行提交时会被受理：有未退完的已发货商品行，都没有进行中的售后，且都已到可报未收到的时间。 */
    private static boolean canReportNotReceived(OrderContext ctx, Set<Long> locked, PolicyConfig cfg, Instant now) {
        if (VirtualAftersale.isVirtual(ctx)) {
            return false;
        }
        List<Long> ids = NotReceivedClaims.claimableItems(ctx);
        return !ids.isEmpty()
                && ids.stream().noneMatch(locked::contains)
                && ids.stream().allMatch(id -> NotReceivedClaims.open(ctx, id, cfg, now));
    }

    private static ActionView enabled(String code) {
        return new ActionView(code, true, null, null);
    }
}
