package com.yuanyuan.aftersale.application;

import com.yuanyuan.aftersale.api.AftersaleAction;
import com.yuanyuan.aftersale.api.AftersaleBuyerApi;
import com.yuanyuan.aftersale.api.AftersaleBuyerApi.VirtualRefundView;
import com.yuanyuan.aftersale.api.AftersaleDetailView;
import com.yuanyuan.aftersale.api.AftersaleError;
import com.yuanyuan.aftersale.api.AftersaleListQuery;
import com.yuanyuan.aftersale.api.AftersaleStatus;
import com.yuanyuan.aftersale.api.AftersaleSummaryView;
import com.yuanyuan.aftersale.api.AftersaleType;
import com.yuanyuan.aftersale.api.AftersaleView;
import com.yuanyuan.aftersale.api.Initiator;
import com.yuanyuan.aftersale.api.ItemApply;
import com.yuanyuan.aftersale.api.ReturnLabelView;
import com.yuanyuan.aftersale.api.ReturnMethod;
import com.yuanyuan.aftersale.api.ReturnShipmentView;
import com.yuanyuan.aftersale.application.AftersaleApplications.ApplyInput;
import com.yuanyuan.aftersale.application.AftersaleApplications.Plan;
import com.yuanyuan.aftersale.application.AftersaleFlow.CreateSpec;
import com.yuanyuan.aftersale.application.AftersaleFlow.LineSpec;
import com.yuanyuan.aftersale.application.AftersaleStore.Actor;
import com.yuanyuan.aftersale.application.AftersaleStore.Agg;
import com.yuanyuan.aftersale.application.OrderFactsService.OrderContext;
import com.yuanyuan.aftersale.domain.AftersaleActionPolicy;
import com.yuanyuan.aftersale.domain.RefundMath;
import com.yuanyuan.aftersale.domain.RefundMath.LineFacts;
import com.yuanyuan.aftersale.domain.ReturnPolicyEngine;
import com.yuanyuan.aftersale.domain.ReturnPolicyEngine.BuyerRisk;
import com.yuanyuan.aftersale.domain.ReturnPolicyEngine.InrOutcome;
import com.yuanyuan.aftersale.domain.ReturnPolicyEngine.LineTiming;
import com.yuanyuan.aftersale.domain.ReturnPolicyEngine.PolicyConfig;
import com.yuanyuan.aftersale.domain.ReturnPolicyEngine.PolicySnapshot;
import com.yuanyuan.aftersale.domain.ReturnPolicyEngine.ReasonDef;
import com.yuanyuan.aftersale.infrastructure.AftersaleRows.ItemRow;
import com.yuanyuan.aftersale.infrastructure.AftersaleRows.OrderRow;
import com.yuanyuan.aftersale.infrastructure.AftersaleRows.ReturnShipmentRow;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.cs.api.Priority;
import com.yuanyuan.fulfillment.api.Direction;
import com.yuanyuan.fulfillment.api.FulfillmentApi;
import com.yuanyuan.fulfillment.api.FulfillmentApi.PackageView;
import com.yuanyuan.pricing.core.ItemType;
import com.yuanyuan.promotion.api.PromotionCalcApi.GiftReturnItem;
import com.yuanyuan.trade.api.TradeInternalApi.ItemForAftersale;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 买家端售后（AftersaleBuyerApi）。 */
@Service
class BuyerAftersaleService implements AftersaleBuyerApi {

    private static final Logger log = LoggerFactory.getLogger(BuyerAftersaleService.class);

    private final AftersaleSupport s;
    private final AftersaleStore store;
    private final AftersaleFlow flow;
    private final AftersaleApplications apps;
    private final OrderFactsService facts;
    private final ReasonCatalog reasons;
    private final AftersaleViews views;
    private final FulfillmentApi fulfillment;
    private final RedeliveryAddresses redelivery;
    private final VirtualAftersale virtual;

    BuyerAftersaleService(
            AftersaleSupport s,
            AftersaleStore store,
            AftersaleFlow flow,
            AftersaleApplications apps,
            OrderFactsService facts,
            ReasonCatalog reasons,
            AftersaleViews views,
            FulfillmentApi fulfillment,
            RedeliveryAddresses redelivery,
            VirtualAftersale virtual) {
        this.virtual = virtual;
        this.s = s;
        this.store = store;
        this.flow = flow;
        this.apps = apps;
        this.facts = facts;
        this.reasons = reasons;
        this.views = views;
        this.fulfillment = fulfillment;
        this.redelivery = redelivery;
    }

    @Override
    @Transactional(readOnly = true)
    public EligibilityView checkEligibility(EligibilityQuery q) {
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
        String notAllowed = null;
        if (it.itemType() != ItemType.GOODS) {
            notAllowed = "This item is returned together with the item it came with.";
        } else if (!line.remainingQty().isPositive()) {
            notAllowed = "This item has already been refunded.";
        } else if (store.lines.itemLockOwner(q.itemId()) != null) {
            notAllowed = "There is already an open request for this item.";
        } else if (types.isEmpty()) {
            notAllowed = "The return window for this item has closed.";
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
        List<ReasonOption> options = reasons.selectable(set, it.itemType().name()).stream()
                .filter(d -> !(d.responsibility() == com.yuanyuan.aftersale.api.Responsibility.BUYER
                        && timing.shipped()
                        && (policy.nonReturnable() || (returnDeadline != null && now.isAfter(returnDeadline)))))
                .map(d -> new ReasonOption(d.code(), d.name(), d.responsibility(), d.requireEvidence()))
                .toList();
        Money balance = line.balance();
        List<ReturnMethod> methods = new ArrayList<>();
        if (set.contains(AftersaleType.RETURN_REFUND)) {
            boolean returnless = !risk.abuseListed()
                    && (!balance.greaterThan(cfg.returnlessThreshold())
                            || cfg.labelFeeEstimate().greaterThan(balance));
            if (returnless) {
                methods.add(ReturnMethod.RETURNLESS);
            } else {
                methods.add(ReturnMethod.PREPAID_LABEL);
                methods.add(ReturnMethod.QR_CODE);
                methods.add(ReturnMethod.BUYER_SELF);
            }
        }
        List<GiftToReturnView> gifts = new ArrayList<>();
        if (notAllowed == null && timing.shipped()) {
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
        Instant deadline = timing.shipped()
                ? (returnDeadline != null && !policy.nonReturnable() && !now.isAfter(returnDeadline)
                        ? returnDeadline
                        : ReturnPolicyEngine.qualityDeadline(timing, cfg))
                : null;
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
                notAllowed == null && !risk.abuseListed() && !policy.nonReturnable(),
                gifts,
                List.of(),
                null,
                notAllowed == null ? refundByQuantity(line) : List.of());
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
            notAllowed = "This item has already been refunded.";
        } else if (store.lines.itemLockOwner(it.itemId()) != null) {
            notAllowed = "There is already an open request for this item.";
        } else if (st != null && st.cancellable()) {
            types.add(AftersaleType.REFUND_ONLY_UNSHIPPED);
        } else if (st == com.yuanyuan.fulfillment.api.WorkOrderStatus.COMPLETED) {
            types.add(AftersaleType.REFUND_ONLY_SHIPPED);
        } else {
            notAllowed = "This service can't be changed right now.";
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
            notAllowed = "This item is refunded together with the item it came with.";
        } else if (store.lines.itemLockOwner(it.itemId()) != null) {
            notAllowed = "There is already an open request for this item.";
        } else if (quote.block() == FulfillmentApi.RefundBlock.NOT_ISSUED) {
            notAllowed = "This item hasn't been delivered yet. Cancel the order instead.";
        } else if (quote.amount() == null || !quote.amount().isPositive()) {
            notAllowed = "There is nothing left to refund on this item.";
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

    @Override
    @Transactional
    public AftersaleView apply(ApplyAftersaleCommand cmd) {
        String no = apps.idempotent(
                key("APPLY", cmd.buyerId(), cmd.requestId()),
                () -> apps.apply(new ApplyInput(
                                cmd.buyerId(),
                                cmd.orderNo(),
                                cmd.type(),
                                cmd.items(),
                                cmd.giftChoices(),
                                cmd.reasonCode(),
                                cmd.description(),
                                cmd.evidenceFileKeys(),
                                cmd.returnMethod(),
                                Initiator.BUYER,
                                Actor.buyer(cmd.buyerId()),
                                false,
                                null))
                        .no());
        return views.buyerView(store.get(no));
    }

    @Override
    @Transactional
    public AftersaleView reportNotReceived(ReportNotReceivedCommand cmd) {
        String no = apps.idempotent(key("INR", cmd.buyerId(), cmd.requestId()), () -> notReceived(cmd));
        return views.buyerView(store.get(no));
    }

    private String notReceived(ReportNotReceivedCommand cmd) {
        OrderContext ctx = facts.load(cmd.orderNo(), "", false);
        if (ctx.order().userId() != cmd.buyerId()) {
            throw new BizException(AftersaleError.AFTERSALE_ORDER_NOT_FOUND);
        }
        List<ItemApply> items = cmd.items();
        if (items == null || items.isEmpty()) {
            items = new ArrayList<>();
            for (ItemForAftersale it : ctx.items().values()) {
                if (it.itemType() == ItemType.GOODS && it.shippedAt() != null) {
                    items.add(new ItemApply(it.itemId(), null, null));
                }
            }
        }
        // 丢件系统单在等买家选择：按选择处理
        for (ItemApply i : items) {
            String owner = store.lines.itemLockOwner(i.itemId());
            if (owner != null) {
                Agg lost = store.lock(owner);
                if (lost.o.userId == cmd.buyerId()
                        && lost.status() == AftersaleStatus.WAIT_SELLER_AUDIT
                        && "LOST_CHOICE".equals(lost.o.subNode)) {
                    resolveLost(lost, cmd.preferReship(), Actor.buyer(cmd.buyerId()));
                    return lost.no();
                }
                throw new BizException(AftersaleError.AFTERSALE_ITEM_LOCKED);
            }
        }
        List<LineSpec> lines = apps.lines(ctx, items, true);
        PolicyConfig cfg = s.policy();
        Instant now = s.now();
        Money amount = Money.zero(SiteContext.currency());
        for (LineSpec l : lines) {
            ItemForAftersale it = ctx.item(l.itemId());
            if (it.shippedAt() == null) {
                throw new BizException(
                        AftersaleError.AFTERSALE_NOT_ELIGIBLE,
                        MessageText.variant(AftersaleError.AFTERSALE_NOT_ELIGIBLE, "notShipped"));
            }
            Instant opens = ReturnPolicyEngine.inrOpensAt(
                    ctx.timing(l.itemId()), ctx.order().promisedDeliveryLatest(), cfg);
            if (opens != null && now.isBefore(opens)) {
                throw new BizException(AftersaleError.AFTERSALE_NOT_RECEIVED_TOO_EARLY);
            }
            amount = amount.plus(RefundMath.quantityCap(ctx.line(l.itemId()), l.quantity()));
        }
        BuyerRisk risk = apps.risk(ctx.order().userId());
        boolean proof = deliveryProof(cmd.orderNo(), lines, ctx.order().shipToZip3());
        InrOutcome outcome = ReturnPolicyEngine.judgeInr(proof, risk, amount, cfg);
        ReasonDef reason = reasons.require("NOT_RECEIVED");
        AftersaleType type = cmd.preferReship() ? AftersaleType.RESHIP : AftersaleType.REFUND_ONLY_SHIPPED;
        if (type == AftersaleType.RESHIP) {
            List<LineSpec> zero = new ArrayList<>();
            for (LineSpec l : lines) {
                zero.add(new LineSpec(l.itemId(), l.quantity(), Money.zero(SiteContext.currency())));
            }
            lines = zero;
        }
        boolean auto = outcome == InrOutcome.AUTO;
        Agg a = flow.create(new CreateSpec(
                ctx,
                type,
                Initiator.BUYER,
                null,
                reason,
                cmd.description(),
                cmd.evidenceFileKeys(),
                lines,
                List.of(),
                false,
                auto,
                Actor.buyer(cmd.buyerId()),
                null,
                null));
        if (auto) {
            flow.approve(
                    a,
                    null,
                    null, // 退运费按未收到货规则（E27）
                    null,
                    null,
                    false,
                    false,
                    Actor.SYSTEM,
                    "Not received: no delivery proof, low risk");
        } else {
            Instant d = flow.timeouts.deadline(a.o.type, AftersaleStatus.WAIT_SELLER_AUDIT.name(), "INR_REVIEW", now);
            store.touchNode(a, "INR_REVIEW", d);
            flow.closer.openCase(a, "NOT_RECEIVED_REVIEW", "Package not received, needs review", Priority.P2);
        }
        return a.no();
    }

    @Override
    @Transactional
    public AftersaleView resolveReturnToSender(ResolveReturnToSenderCommand cmd) {
        Agg a = owned(cmd.buyerId(), cmd.aftersaleNo(), true);
        String key = key("RTS_CHOICE", cmd.buyerId(), cmd.requestId());
        if (key != null && store.misc.registerRequest(AftersaleStore.truncate(key, 128), a.no(), s.nowUtc()) == 0) {
            return views.buyerView(a);
        }
        AftersaleActionPolicy.require(AftersaleViews.buyerActions(a), AftersaleActionPolicy.CHOOSE_REDELIVERY);
        Actor actor = Actor.buyer(cmd.buyerId());
        if (cmd.reship()) {
            RedeliveryAddress to = cmd.shipTo();
            if (to == null
                    || blank(to.name())
                    || blank(to.street1())
                    || blank(to.city())
                    || blank(to.state())
                    || blank(to.zip())) {
                throw new BizException(
                        CommonError.COMMON_INVALID_ARGUMENT,
                        MessageText.variant(
                                CommonError.COMMON_INVALID_ARGUMENT, "aftersale.redeliveryAddressRequired"));
            }
            // 退回的货已实物到仓：先按到仓回补，补发再按售后单号扣减（否则库存少一份）
            flow.refund.restock(a);
            redelivery.save(a.no(), to);
            resolveLost(a, true, actor);
        } else {
            resolveLost(a, false, actor);
        }
        return views.buyerView(store.get(a.no()));
    }

    private static boolean blank(String v) {
        return v == null || v.isBlank();
    }

    /** 丢件后买家选择：补发（RESHIP，金额 0）或退款。 */
    void resolveLost(Agg a, boolean reship, Actor actor) {
        if (reship) {
            a.o.type = AftersaleType.RESHIP.name();
            Map<Long, Money> zero = new HashMap<>();
            for (ItemRow it : a.items) {
                zero.put(it.itemId, Money.zero(SiteContext.currency()));
                it.applyAmount = BigDecimal.ZERO;
                store.lines.updateItem(it);
            }
            a.o.applyAmount = BigDecimal.ZERO;
            flow.approve(
                    a,
                    zero,
                    Money.zero(SiteContext.currency()),
                    null,
                    null,
                    false,
                    false,
                    actor,
                    "Customer chose a replacement");
        } else {
            // 退运费按未收到货 / 丢件规则（E27）；退回发件人原因不适用
            flow.approve(a, null, null, null, null, false, false, actor, "Customer chose a refund");
        }
    }

    /**
     * 签收证明：已签收包裹有签名或承运商投递照片；履约查询不可用时按“有证明”处理（转客服核实）。
     * 签收邮编与收货邮编比对（iteration-3 #94 推后项，iteration-4 #339）：两者前 3 位都有且不一致的包裹视为投递到别处，
     * 其签收证明不算数（承运商误投不由买家承担，主流平台做法）。
     */
    private boolean deliveryProof(String orderNo, List<LineSpec> lines, String shipToZip3) {
        try {
            List<PackageView> packages = fulfillment.listPackages(orderNo);
            for (PackageView p : packages) {
                if (p.direction() != Direction.OUTBOUND || p.deliveredAt() == null) {
                    continue;
                }
                boolean covers = p.items() == null
                        || p.items().isEmpty()
                        || p.items().stream().anyMatch(i -> lines.stream().anyMatch(l -> l.itemId() == i.itemId()));
                if (covers
                        && (p.signatureObtained() || p.deliveryPhotoAvailable())
                        && !zipMismatch(p.deliveredZip(), shipToZip3)) {
                    return true;
                }
            }
            return false;
        } catch (RuntimeException e) {
            log.warn("delivery proof unavailable for {}: {}", orderNo, e.toString());
            return true;
        }
    }

    /** 签收邮编与收货邮编前 3 位都有值且不同；任一缺失按一致处理（不因数据缺失否定证明）。 */
    static boolean zipMismatch(String deliveredZip, String shipToZip3) {
        if (deliveredZip == null || shipToZip3 == null) {
            return false;
        }
        String d = deliveredZip.trim();
        if (d.length() < 3 || shipToZip3.length() < 3) {
            return false;
        }
        return !d.substring(0, 3).equals(shipToZip3.substring(0, 3));
    }

    @Override
    @Transactional
    public AftersaleView cancel(CancelAftersaleCommand cmd) {
        Agg a = owned(cmd.buyerId(), cmd.aftersaleNo(), true);
        if (a.status() == AftersaleStatus.CLOSED && "CANCELLED".equals(a.o.closeReason)) {
            return views.buyerView(a);
        }
        AftersaleActionPolicy.require(AftersaleViews.buyerActions(a), AftersaleActionPolicy.CANCEL);
        flow.closer.close(a, "CANCELLED", Actor.buyer(cmd.buyerId()), AftersaleAction.CANCEL, null);
        return views.buyerView(a);
    }

    @Override
    @Transactional
    public AftersaleView modify(ModifyAftersaleCommand cmd) {
        Agg a = owned(cmd.buyerId(), cmd.aftersaleNo(), true);
        String key = key("MODIFY", cmd.buyerId(), cmd.requestId());
        if (key != null && store.misc.registerRequest(AftersaleStore.truncate(key, 128), a.no(), s.nowUtc()) == 0) {
            return views.buyerView(a);
        }
        AftersaleActionPolicy.require(AftersaleViews.buyerActions(a), AftersaleActionPolicy.MODIFY);
        OrderContext ctx = facts.load(a.o.orderNo, a.no(), false);
        AftersaleType type = AftersaleType.valueOf(a.o.type);
        ReasonDef reason = reasons.require(cmd.reasonCode() == null ? a.o.reasonCode : cmd.reasonCode());
        List<ItemApply> items = cmd.items() == null || cmd.items().isEmpty()
                ? a.items.stream()
                        .filter(i -> ItemType.GOODS.name().equals(i.itemType))
                        .map(i -> new ItemApply(i.itemId, new Quantity(i.quantity), null))
                        .toList()
                : cmd.items();
        // 释放本单旧行锁后再判定（本单自身的锁不算“进行中”）
        List<LineSpec> lines = apps.lines(ctx, items, true);
        Plan plan = apps.plan(
                ctx,
                type,
                reason,
                lines,
                cmd.evidenceFileKeys(),
                apps.risk(a.o.userId),
                true,
                a.o.returnMethod == null ? null : ReturnMethod.valueOf(a.o.returnMethod));
        CreateSpec spec = new CreateSpec(
                ctx,
                type,
                Initiator.valueOf(a.o.initiator),
                null,
                reason,
                cmd.description() == null ? a.o.description : cmd.description(),
                cmd.evidenceFileKeys(),
                lines,
                cmd.giftChoices(),
                true,
                plan.decision().policyIn(),
                Actor.buyer(cmd.buyerId()),
                null,
                null);
        flow.replaceItems(a, spec);
        Actor buyer = Actor.buyer(cmd.buyerId());
        Instant d =
                flow.timeouts.deadline(a.o.type, AftersaleStatus.WAIT_SELLER_AUDIT.name(), "POLICY_REVIEW", s.now());
        if (a.status() == AftersaleStatus.REJECTED) {
            a.o.resubmitCount = a.o.resubmitCount + 1;
            store.move(a, AftersaleStatus.WAIT_SELLER_AUDIT, "POLICY_REVIEW", d, buyer, AftersaleAction.MODIFY, null);
        } else {
            a.o.subNode = "POLICY_REVIEW";
            a.o.nodeDeadlineAt = AftersaleSupport.utc(d);
            store.save(a.o);
        }
        if (plan.decision().policyIn()) {
            apps.route(a, plan.decision(), true, buyer);
        }
        return views.buyerView(a);
    }

    @Override
    @Transactional
    public AftersaleView submitReturnShipment(SubmitReturnShipmentCommand cmd) {
        Agg a = owned(cmd.buyerId(), cmd.aftersaleNo(), true);
        if (a.status() == AftersaleStatus.WAIT_SELLER_RECEIVE
                && a.shipment != null
                && cmd.trackingNo() != null
                && cmd.trackingNo().trim().equals(a.shipment.trackingNo)) {
            return views.buyerView(a); // 幂等：aftersaleNo + trackingNo
        }
        AftersaleActionPolicy.require(AftersaleViews.buyerActions(a), AftersaleActionPolicy.SUBMIT_RETURN);
        flow.returns.submitReturn(a, cmd.carrierCode(), cmd.trackingNo(), Actor.buyer(cmd.buyerId()));
        return views.buyerView(a);
    }

    @Override
    public ReturnLabelView getReturnLabel(long buyerId, String aftersaleNo) {
        Agg a = owned(buyerId, aftersaleNo, false);
        if (a.shipment == null) {
            return null;
        }
        if (a.shipment.labelUrl == null && a.status() == AftersaleStatus.WAIT_BUYER_RETURN) {
            // 面单失败（变更 iteration-5 #711）：已转客服的不再重买，提示可改自寄；暂时失败提示稍后自动重试
            if (ReturnShipmentView.LABEL_FAILED.equals(AftersaleViews.labelIssue(a.shipment))) {
                throw new BizException(AftersaleError.AFTERSALE_RETURN_LABEL_FAILED);
            }
            try {
                return AftersaleViews.label(flow.returns.ensureLabel(aftersaleNo));
            } catch (RuntimeException e) {
                ReturnShipmentRow now = store.misc.shipment(aftersaleNo);
                if (now != null && now.labelFailedAt != null) {
                    throw new BizException(AftersaleError.AFTERSALE_RETURN_LABEL_FAILED);
                }
                throw new BizException(
                        AftersaleError.AFTERSALE_RETURN_LABEL_FAILED,
                        MessageText.variant(AftersaleError.AFTERSALE_RETURN_LABEL_FAILED, "retrying"),
                        e);
            }
        }
        return AftersaleViews.label(a.shipment);
    }

    @Override
    @Transactional
    public String escalate(EscalateCommand cmd) {
        Agg a = owned(cmd.buyerId(), cmd.aftersaleNo(), true);
        if (a.o.caseNo != null) {
            return a.o.caseNo;
        }
        AftersaleActionPolicy.require(AftersaleViews.buyerActions(a), AftersaleActionPolicy.ESCALATE);
        store.log(
                a.no(),
                Actor.buyer(cmd.buyerId()),
                AftersaleAction.TRANSFERRED_TO_CS,
                null,
                null,
                cmd.reason(),
                null,
                true);
        return flow.closer.openCase(
                a, "AFTERSALE_ESCALATION", cmd.reason() == null ? "Customer escalation" : cmd.reason(), Priority.P3);
    }

    @Override
    @Transactional(readOnly = true)
    public PageResult<AftersaleSummaryView> list(long buyerId, AftersaleListQuery q) {
        return AftersaleQueries.search(store, views, buyerId, null, q, false);
    }

    @Override
    @Transactional(readOnly = true)
    public AftersaleDetailView detail(long buyerId, String aftersaleNo) {
        return views.detail(owned(buyerId, aftersaleNo, false), false);
    }

    private Agg owned(long buyerId, String no, boolean lock) {
        Agg a = lock ? lockOrNull(no) : store.find(no);
        if (a == null || a.o.userId != buyerId) {
            throw new BizException(AftersaleError.AFTERSALE_NOT_FOUND);
        }
        return a;
    }

    private Agg lockOrNull(String no) {
        OrderRow o = store.orders.find(no);
        return o == null ? null : store.lock(no);
    }

    static String key(String op, long actorId, String requestId) {
        return requestId == null || requestId.isBlank() ? null : op + ":" + actorId + ":" + requestId;
    }

    static PageQuery page(AftersaleListQuery q) {
        return q == null || q.page() == null ? new PageQuery(1, 20) : q.page();
    }
}
