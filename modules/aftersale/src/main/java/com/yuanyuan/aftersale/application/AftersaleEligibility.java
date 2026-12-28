package com.yuanyuan.aftersale.application;

import com.yuanyuan.aftersale.api.AftersaleBuyerApi.EligibilityQuery;
import com.yuanyuan.aftersale.api.AftersaleBuyerApi.EligibilityView;
import com.yuanyuan.aftersale.api.AftersaleBuyerApi.GiftToReturnView;
import com.yuanyuan.aftersale.api.AftersaleBuyerApi.ReasonOption;
import com.yuanyuan.aftersale.api.AftersaleBuyerApi.VirtualRefundView;
import com.yuanyuan.aftersale.api.AftersaleError;
import com.yuanyuan.aftersale.api.AftersaleType;
import com.yuanyuan.aftersale.api.ReturnMethod;
import com.yuanyuan.aftersale.application.OrderFactsService.OrderContext;
import com.yuanyuan.aftersale.domain.RefundMath;
import com.yuanyuan.aftersale.domain.RefundMath.LineFacts;
import com.yuanyuan.aftersale.domain.ReturnPolicyEngine;
import com.yuanyuan.aftersale.domain.ReturnPolicyEngine.BuyerRisk;
import com.yuanyuan.aftersale.domain.ReturnPolicyEngine.LineTiming;
import com.yuanyuan.aftersale.domain.ReturnPolicyEngine.PolicyConfig;
import com.yuanyuan.aftersale.domain.ReturnPolicyEngine.PolicySnapshot;
import com.yuanyuan.aftersale.infrastructure.AftersaleRows.ItemRow;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.fulfillment.api.FulfillmentApi;
import com.yuanyuan.pricing.core.ItemType;
import com.yuanyuan.promotion.api.PromotionCalcApi.GiftReturnItem;
import com.yuanyuan.trade.api.TradeInternalApi.ItemForAftersale;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** 买家售后资格判定：可申请类型、原因、退货方式、应退赠品与按件预估可退（从 {@link BuyerAftersaleService} 拆出，iteration-5 #893）。 */
@Component
class AftersaleEligibility {

    private static final Logger log = LoggerFactory.getLogger(AftersaleEligibility.class);

    private final AftersaleSupport s;
    private final AftersaleStore store;
    private final AftersaleFlow flow;
    private final AftersaleApplications apps;
    private final OrderFactsService facts;
    private final ReasonCatalog reasons;
    private final VirtualAftersale virtual;
    private final PickupLimits pickupLimits;

    AftersaleEligibility(
            AftersaleSupport s,
            AftersaleStore store,
            AftersaleFlow flow,
            AftersaleApplications apps,
            OrderFactsService facts,
            ReasonCatalog reasons,
            VirtualAftersale virtual,
            PickupLimits pickupLimits) {
        this.pickupLimits = pickupLimits;
        this.s = s;
        this.store = store;
        this.flow = flow;
        this.apps = apps;
        this.facts = facts;
        this.reasons = reasons;
        this.virtual = virtual;
    }

    /** 售后资格判定（实物、服务、虚拟商品三类）。 */
    EligibilityView check(EligibilityQuery q) {
        OrderContext ctx = facts.load(q.orderNo(), "", false);
        if (ctx.order().userId() != q.buyerId()) {
            throw new BizException(AftersaleError.AFTERSALE_ORDER_NOT_FOUND);
        }
        ItemForAftersale it = ctx.item(q.itemId());
        LineFacts line = ctx.line(q.itemId());
        if (VirtualAftersale.isVirtual(ctx)) {
            return virtualEligibility(ctx, it);
        }
        if (it.itemType() == ItemType.SERVICE) {
            return serviceEligibility(ctx, it, line);
        }
        PolicyConfig cfg = s.policy();
        PolicySnapshot policy = facts.policyOf(ctx, it);
        LineTiming timing = ctx.timing(q.itemId());
        Instant now = s.now();
        BuyerRisk risk = apps.risk(ctx.order().userId());
        List<AftersaleType> types = new ArrayList<>(ReturnPolicyEngine.allowedTypes(policy, timing, cfg, now));
        if (ctx.order().pickup()) {
            types.remove(AftersaleType.RESHIP); // 自提单不提供补发（cn-#144）
        }
        String notAllowed = notAllowedReason(q, it, line, types);
        NotAllowed pickup = pickupLimits.block(ctx, !timing.shipped());
        if (notAllowed == null && pickup != null) {
            notAllowed = pickup.text(SiteContext.chinaSite());
        }
        Instant returnDeadline = ReturnPolicyEngine.returnDeadline(policy, timing, cfg);
        if (types.contains(AftersaleType.RETURN_REFUND)
                && (policy.nonReturnable() || (returnDeadline != null && now.isAfter(returnDeadline)))) {
            // 无理由退货已过期或不可退：仍可按质量问题申请（卖家责任原因）
            log.debug("item {} past no-reason window", q.itemId());
        }
        if (notAllowed != null) {
            types = List.of();
        }
        EnumSet<AftersaleType> set = types.isEmpty() ? EnumSet.noneOf(AftersaleType.class) : EnumSet.copyOf(types);
        List<ReasonOption> options = reasonOptions(set, it, timing, policy, returnDeadline, now);
        Money balance = line.balance();
        List<ReturnMethod> methods = returnMethods(set, risk, balance, cfg, SiteContext.chinaSite());
        List<GiftToReturnView> gifts = new ArrayList<>();
        if (notAllowed == null && timing.shipped()) {
            collectGifts(ctx, it, line, gifts);
        }
        Instant deadline = deadline(timing, policy, returnDeadline, cfg, now);
        boolean noReasonOpen = returnDeadline != null && !policy.nonReturnable() && !now.isAfter(returnDeadline);
        String deadlineKind = deadline == null
                ? null
                : noReasonOpen ? EligibilityView.DEADLINE_RETURN : EligibilityView.DEADLINE_QUALITY;
        return new EligibilityView(
                types,
                options,
                line.remainingQty(),
                balance,
                deadline,
                notAllowed,
                methods,
                policy.freeReturn() ? Money.zero(SiteContext.currency()) : cfg.labelFeeEstimate(),
                // 不可无理由退货的商品（plat.final_sale 等）质量问题退货转人工，不算政策内（变更 iteration-5 #413）
                // 生鲜只有仅退款，金额不超过免退货阈值才自动通过，与 evaluate 同口径（cn-#145）
                notAllowed == null
                        && !risk.abuseListed()
                        && (policy.fresh() ? !balance.greaterThan(cfg.returnlessThreshold()) : !policy.nonReturnable()),
                gifts,
                List.of(),
                null,
                notAllowed == null ? refundByQuantity(line) : List.of(),
                deadlineKind,
                ctx.order().pickup(),
                policy.qualityHours());
    }

    /** 实物行不可申请的原因（附带行、已退完、已有进行中的申请、窗口已过）；可申请时为 null。 */
    private String notAllowedReason(
            EligibilityQuery q, ItemForAftersale it, LineFacts line, List<AftersaleType> types) {
        String notAllowed = null;
        if (it.itemType() != ItemType.GOODS) {
            notAllowed = NotAllowed.WITH_MAIN_ITEM.text(SiteContext.chinaSite());
        } else if (!line.remainingQty().isPositive()) {
            notAllowed = NotAllowed.ALREADY_REFUNDED.text(SiteContext.chinaSite());
        } else if (store.lines.itemLockOwner(q.itemId()) != null) {
            notAllowed = NotAllowed.OPEN_REQUEST.text(SiteContext.chinaSite());
        } else if (types.isEmpty()) {
            notAllowed = NotAllowed.WINDOW_CLOSED.text(SiteContext.chinaSite());
        }
        return notAllowed;
    }

    /** 可选原因：已发货且无理由退货已过期或不可退时去掉买家责任原因。 */
    private List<ReasonOption> reasonOptions(
            EnumSet<AftersaleType> set,
            ItemForAftersale it,
            LineTiming timing,
            PolicySnapshot policy,
            Instant returnDeadline,
            Instant now) {
        return reasons.selectable(set, it.itemType().name()).stream()
                .filter(d -> !(d.responsibility() == com.yuanyuan.aftersale.api.Responsibility.BUYER
                        && timing.shipped()
                        && (policy.nonReturnable() || (returnDeadline != null && now.isAfter(returnDeadline)))))
                .map(d -> new ReasonOption(d.code(), d.name(), d.responsibility(), d.requireEvidence()))
                .toList();
    }

    /** 退货方式：可退货退款时，非滥用名单且金额不超过免退货阈值（或面单费高于余额）只给免退货，否则给寄回方式（中国站没有二维码）。 */
    static List<ReturnMethod> returnMethods(
            EnumSet<AftersaleType> set, BuyerRisk risk, Money balance, PolicyConfig cfg, boolean chinaSite) {
        List<ReturnMethod> methods = new ArrayList<>();
        if (set.contains(AftersaleType.RETURN_REFUND)) {
            boolean returnless = !risk.abuseListed()
                    && (!balance.greaterThan(cfg.returnlessThreshold())
                            || cfg.labelFeeEstimate().greaterThan(balance));
            if (returnless) {
                methods.add(ReturnMethod.RETURNLESS);
            } else {
                methods.add(ReturnMethod.PREPAID_LABEL);
                // 中国站预付退货是快递上门取件（快递鸟），没有免打印二维码（cn-#70）
                if (!chinaSite) {
                    methods.add(ReturnMethod.QR_CODE);
                }
                methods.add(ReturnMethod.BUYER_SELF);
            }
        }
        return methods;
    }

    /** 退完本行剩余件数时须一并退回的赠品（按营销结果换回订单赠品行），追加到 gifts。 */
    private void collectGifts(OrderContext ctx, ItemForAftersale it, LineFacts line, List<GiftToReturnView> gifts) {
        ItemRow probe = new ItemRow();
        probe.itemId = it.itemId();
        probe.itemType = ItemType.GOODS.name();
        probe.quantity = line.remainingQty().value();
        for (GiftReturnItem g : flow.giftsToReturn(ctx, List.of(probe))) {
            for (ItemForAftersale gi : ctx.items().values()) {
                if (gi.itemType() == ItemType.GIFT
                        && (g.giftLineKey().equals(gi.giftLineKey())
                                || g.giftLineKey().equals(String.valueOf(gi.itemId())))) {
                    gifts.add(new GiftToReturnView(
                            gi.itemId(),
                            gi.offerId(),
                            gi.title(),
                            g.qtyToReturn() == null ? gi.quantity() : g.qtyToReturn(),
                            g.deductIfNotReturned() == null
                                    ? Money.zero(SiteContext.currency())
                                    : g.deductIfNotReturned()));
                }
            }
        }
    }

    /** 展示的申请截止：已发货时无理由退货期内取退货截止，否则取质量问题截止；未发货为 null。 */
    private static Instant deadline(
            LineTiming timing, PolicySnapshot policy, Instant returnDeadline, PolicyConfig cfg, Instant now) {
        return timing.shipped()
                ? (returnDeadline != null && !policy.nonReturnable() && !now.isAfter(returnDeadline)
                        ? returnDeadline
                        : ReturnPolicyEngine.qualityDeadline(policy, timing, cfg))
                : null;
    }

    /** 申请上限：按件预估最多列出的件数（下拉框同此上限）。 */
    static final int MAX_ESTIMATED_QUANTITY = 99;

    /**
     * 按件预估可退（变更 iteration-5 #744）：第 i 项为申请 i + 1 件时的上限，与 apply 同一算法（{@link RefundMath#quantityCap}），
     * 剩余全部件数时取行可退余额。只列整件，最多 {@link #MAX_ESTIMATED_QUANTITY} 件。
     */
    static List<Money> refundByQuantity(LineFacts line) {
        int max = Math.min(
                line.remainingQty()
                        .value()
                        .setScale(0, java.math.RoundingMode.DOWN)
                        .intValue(),
                MAX_ESTIMATED_QUANTITY);
        List<Money> out = new ArrayList<>(Math.max(max, 0));
        for (int q = 1; q <= max; q++) {
            out.add(RefundMath.quantityCap(line, new Quantity(java.math.BigDecimal.valueOf(q))));
        }
        return out;
    }

    /**
     * 服务行（迭代 6 切片 6A）：未开工可取消（仅退款（未发货），SERVICE_NOT_NEEDED）；已完工只能报质量问题（仅退款（已发货），INSTALL_QUALITY）；
     * 开工中、已失败、已取消不可申请（失败与取消由系统退）。判定只看工单状态，与 ServiceAftersale.apply 一致。
     */
    private EligibilityView serviceEligibility(OrderContext ctx, ItemForAftersale it, LineFacts line) {
        var w = flow.services.latest(ctx.order().orderNo(), it.itemId());
        com.yuanyuan.fulfillment.api.WorkOrderStatus st =
                w == null ? null : com.yuanyuan.fulfillment.api.WorkOrderStatus.valueOf(w.status());
        List<AftersaleType> types = new ArrayList<>();
        String notAllowed = null;
        if (!line.remainingQty().isPositive()) {
            notAllowed = NotAllowed.ALREADY_REFUNDED.text(SiteContext.chinaSite());
        } else if (store.lines.itemLockOwner(it.itemId()) != null) {
            notAllowed = NotAllowed.OPEN_REQUEST.text(SiteContext.chinaSite());
        } else if (st != null && st.cancellable()) {
            types.add(AftersaleType.REFUND_ONLY_UNSHIPPED);
        } else if (st == com.yuanyuan.fulfillment.api.WorkOrderStatus.COMPLETED) {
            types.add(AftersaleType.REFUND_ONLY_SHIPPED);
        } else {
            notAllowed = NotAllowed.SERVICE_LOCKED.text(SiteContext.chinaSite());
        }
        EnumSet<AftersaleType> set = types.isEmpty() ? EnumSet.noneOf(AftersaleType.class) : EnumSet.copyOf(types);
        List<ReasonOption> options = reasons.selectable(set, ItemType.SERVICE.name()).stream()
                .map(d -> new ReasonOption(d.code(), d.name(), d.responsibility(), d.requireEvidence()))
                .toList();
        return new EligibilityView(
                types,
                options,
                line.remainingQty(),
                line.balance(),
                null,
                notAllowed,
                List.of(),
                Money.zero(SiteContext.currency()),
                types.contains(AftersaleType.REFUND_ONLY_UNSHIPPED),
                List.of(),
                List.of(),
                null,
                notAllowed == null ? refundByQuantity(line) : List.of());
    }

    /** 虚拟商品（迭代 5 切片 5A）：只有仅退款，金额与可退次数 / 份数来自履约报价，原因只给虚拟商品原因。 */
    private EligibilityView virtualEligibility(OrderContext ctx, ItemForAftersale it) {
        var order = ctx.order();
        FulfillmentApi.RefundQuoteView quote =
                virtual.quote(order.orderNo(), it.itemId(), FulfillmentApi.RefundAsk.allRemaining());
        String notAllowed = null;
        if (it.itemType() != ItemType.GOODS) {
            notAllowed = NotAllowed.REFUND_WITH_MAIN_ITEM.text(SiteContext.chinaSite());
        } else if (store.lines.itemLockOwner(it.itemId()) != null) {
            notAllowed = NotAllowed.OPEN_REQUEST.text(SiteContext.chinaSite());
        } else if (quote.block() == FulfillmentApi.RefundBlock.NOT_ISSUED) {
            notAllowed = NotAllowed.NOT_ISSUED.text(SiteContext.chinaSite());
        } else if (quote.amount() == null || !quote.amount().isPositive()) {
            notAllowed = NotAllowed.NOTHING_LEFT.text(SiteContext.chinaSite());
        }
        boolean viewedOrNonRefundable = quote.block() == FulfillmentApi.RefundBlock.CREDENTIAL_VIEWED
                || quote.block() == FulfillmentApi.RefundBlock.NON_REFUNDABLE;
        List<AftersaleType> types = notAllowed == null ? List.of(AftersaleType.REFUND_ONLY_SHIPPED) : List.of();
        List<ReasonOption> options = notAllowed != null
                ? List.of()
                : reasons.selectableVirtual(order.fulfillmentType()).stream()
                        // 已查看的凭证只能以“凭证无效”申请（客服核实）
                        .filter(d -> quote.block() != FulfillmentApi.RefundBlock.CREDENTIAL_VIEWED
                                || VirtualAftersale.CODE_INVALID.equals(d.code()))
                        .map(d -> new ReasonOption(d.code(), d.name(), d.responsibility(), d.requireEvidence()))
                        .toList();
        Money amount = quote.amount() == null ? Money.zero(SiteContext.currency()) : quote.amount();
        return new EligibilityView(
                types,
                options,
                quote.quantity() == null ? Quantity.ZERO : quote.quantity(),
                amount,
                null,
                notAllowed,
                List.of(),
                Money.zero(SiteContext.currency()),
                notAllowed == null && quote.refundable(),
                List.of(),
                List.of(),
                new VirtualRefundView(
                        order.fulfillmentType().name(),
                        quote.refundable(),
                        quote.uses(),
                        quote.quantity() == null ? Quantity.ZERO : quote.quantity(),
                        amount,
                        quote.block() == null ? null : quote.block().name()));
    }
}
