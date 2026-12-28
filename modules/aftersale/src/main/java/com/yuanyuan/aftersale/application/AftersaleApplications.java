package com.yuanyuan.aftersale.application;

import com.yuanyuan.aftersale.api.ActorType;
import com.yuanyuan.aftersale.api.AftersaleAction;
import com.yuanyuan.aftersale.api.AftersaleBuyerApi;
import com.yuanyuan.aftersale.api.AftersaleError;
import com.yuanyuan.aftersale.api.AftersaleStatus;
import com.yuanyuan.aftersale.api.AftersaleType;
import com.yuanyuan.aftersale.api.GiftChoice;
import com.yuanyuan.aftersale.api.Initiator;
import com.yuanyuan.aftersale.api.ItemApply;
import com.yuanyuan.aftersale.api.Responsibility;
import com.yuanyuan.aftersale.api.ReturnMethod;
import com.yuanyuan.aftersale.api.SystemTrigger;
import com.yuanyuan.aftersale.application.AftersaleFlow.CreateSpec;
import com.yuanyuan.aftersale.application.AftersaleFlow.LineSpec;
import com.yuanyuan.aftersale.application.AftersaleStore.Actor;
import com.yuanyuan.aftersale.application.AftersaleStore.Agg;
import com.yuanyuan.aftersale.application.OrderFactsService.OrderContext;
import com.yuanyuan.aftersale.domain.RefundMath;
import com.yuanyuan.aftersale.domain.RestockCondition;
import com.yuanyuan.aftersale.domain.ReturnPolicyEngine;
import com.yuanyuan.aftersale.domain.ReturnPolicyEngine.BuyerRisk;
import com.yuanyuan.aftersale.domain.ReturnPolicyEngine.Decision;
import com.yuanyuan.aftersale.domain.ReturnPolicyEngine.ReasonDef;
import com.yuanyuan.aftersale.domain.ReturnPolicyEngine.Request;
import com.yuanyuan.aftersale.domain.ServiceRefundRules;
import com.yuanyuan.aftersale.infrastructure.AftersaleRows.ItemRow;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.pricing.core.ItemType;
import com.yuanyuan.user.api.RiskApi;
import com.yuanyuan.user.api.RiskApi.RefundRiskView;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 申请的公共流程（买家 apply / modify、客服代客 createOnBehalf、卖家主动退款、系统建单共用）：
 * 幂等登记 → 订单事实 → 政策判定（ReturnPolicyEngine）→ 建单 → 路由（拦截 / 自动同意 / 待审核）。须在事务内调用。
 */
@Component
class AftersaleApplications {

    private static final Logger log = LoggerFactory.getLogger(AftersaleApplications.class);

    private final AftersaleSupport s;
    private final AftersaleStore store;
    private final AftersaleFlow flow;
    private final OrderFactsService facts;
    private final ReasonCatalog reasons;
    private final RiskApi risk;
    private final VirtualAftersale virtual;
    private final ServiceAftersale services;
    private final RedeliveryAddresses addresses;
    private final PickupLimits pickupLimits;

    AftersaleApplications(
            AftersaleSupport s,
            AftersaleStore store,
            AftersaleFlow flow,
            OrderFactsService facts,
            ReasonCatalog reasons,
            RiskApi risk,
            VirtualAftersale virtual,
            ServiceAftersale services,
            RedeliveryAddresses addresses,
            PickupLimits pickupLimits) {
        this.pickupLimits = pickupLimits;
        this.addresses = addresses;
        this.services = services;
        this.virtual = virtual;
        this.s = s;
        this.store = store;
        this.flow = flow;
        this.facts = facts;
        this.reasons = reasons;
        this.risk = risk;
    }

    /**
     * 幂等执行：首次登记 requestKey 后执行 action 并绑定售后单号；重复请求返回第一次的售后单号。
     *
     * @return 售后单号
     */
    String idempotent(String requestKey, Supplier<String> action) {
        if (requestKey == null) {
            return action.get();
        }
        String key = AftersaleStore.truncate(requestKey, 128);
        if (store.misc.registerRequest(key, null, s.nowUtc()) == 0) {
            String owner = store.misc.requestOwner(key);
            if (owner == null) {
                throw new BizException(
                        AftersaleError.AFTERSALE_STATE_INVALID,
                        MessageText.variant(AftersaleError.AFTERSALE_STATE_INVALID, "requestInProgress"));
            }
            return owner;
        }
        String no = action.get();
        store.misc.bindRequest(key, no);
        return no;
    }

    BuyerRisk risk(long userId) {
        RefundRiskView v = risk.refundRisk(userId);
        return v == null ? BuyerRisk.LOW : new BuyerRisk(v.level(), v.abuseListed(), v.inrCount90d());
    }

    /** 申请输入。 */
    record ApplyInput(
            Long buyerId,
            String orderNo,
            AftersaleType type,
            List<ItemApply> items,
            List<GiftChoice> giftChoices,
            String reasonCode,
            String description,
            List<String> evidenceKeys,
            ReturnMethod returnMethod,
            Initiator initiator,
            Actor actor,
            boolean force,
            String caseNo,
            AftersaleBuyerApi.RedeliveryAddress pickupFrom) {

        ApplyInput(
                Long buyerId,
                String orderNo,
                AftersaleType type,
                List<ItemApply> items,
                List<GiftChoice> giftChoices,
                String reasonCode,
                String description,
                List<String> evidenceKeys,
                ReturnMethod returnMethod,
                Initiator initiator,
                Actor actor,
                boolean force,
                String caseNo) {
            this(
                    buyerId,
                    orderNo,
                    type,
                    items,
                    giftChoices,
                    reasonCode,
                    description,
                    evidenceKeys,
                    returnMethod,
                    initiator,
                    actor,
                    force,
                    caseNo,
                    null);
        }
    }

    /** 申请建单与路由。 */
    Agg apply(ApplyInput in) {
        if (in.type() == null) {
            throw new BizException(
                    AftersaleError.AFTERSALE_NOT_ELIGIBLE,
                    MessageText.variant(AftersaleError.AFTERSALE_NOT_ELIGIBLE, "typeRequired"));
        }
        OrderContext ctx = facts.load(in.orderNo(), "", false);
        if (in.buyerId() != null && ctx.order().userId() != in.buyerId()) {
            throw new BizException(AftersaleError.AFTERSALE_ORDER_NOT_FOUND);
        }
        boolean byBuyer = in.initiator() == Initiator.BUYER;
        ReasonDef reason = reasons.require(in.reasonCode());
        if (ServiceAftersale.isService(ctx, in.items())) {
            Agg sa = services.apply(
                    ctx,
                    in.type(),
                    reason,
                    in.items(),
                    in.description(),
                    in.evidenceKeys(),
                    in.initiator(),
                    in.actor(),
                    in.caseNo());
            route(sa, null, in.type() == AftersaleType.REFUND_ONLY_UNSHIPPED || in.force(), in.actor());
            return sa;
        }
        if (VirtualAftersale.isVirtual(ctx) && in.type() != AftersaleType.REFUND_ONLY_UNSHIPPED) {
            return applyVirtual(ctx, in, reason, null);
        }
        if (ctx.order().pickup() && in.type() == AftersaleType.RESHIP) {
            throw new BizException(
                    AftersaleError.AFTERSALE_NOT_ELIGIBLE,
                    MessageText.variant(AftersaleError.AFTERSALE_NOT_ELIGIBLE, "pickupNoReship"));
        }
        if (byBuyer) {
            pickupLimits.require(ctx, in.type() == AftersaleType.REFUND_ONLY_UNSHIPPED);
        }
        List<LineSpec> lines = lines(ctx, in.items(), byBuyer);
        BuyerRisk r = risk(ctx.order().userId());
        Plan plan = plan(ctx, in.type(), reason, lines, in.evidenceKeys(), r, byBuyer, in.returnMethod());
        boolean needsAddress = ctx.order().pickup() && plan.decision().returnMethod() == ReturnMethod.PREPAID_LABEL;
        if (needsAddress && byBuyer && in.pickupFrom() == null) {
            // 收货地址是门店，不能让快递员去门店取退货
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "aftersale.returnPickupAddressRequired"));
        }
        boolean policyIn = plan.decision().policyIn() || in.force();
        if (in.type() == AftersaleType.REFUND_ONLY_SHIPPED
                && byBuyer
                && store.misc.activeFastTracks(in.orderNo()).contains("SUSPECTED_FAKE")) {
            policyIn = true; // 疑似虚假发货：买家仅退款免审
        }
        Agg a = flow.create(new CreateSpec(
                ctx,
                in.type(),
                in.initiator(),
                null,
                reason,
                in.description(),
                in.evidenceKeys(),
                lines,
                in.giftChoices(),
                byBuyer,
                policyIn,
                in.actor(),
                in.caseNo(),
                null));
        if (needsAddress && in.pickupFrom() != null) {
            addresses.save(a.no(), in.pickupFrom());
        }
        route(a, plan.decision(), policyIn, in.actor());
        return a;
    }

    /**
     * 虚拟商品仅退款（迭代 5 切片 5A）：金额与政策来自履约报价；政策内先冻结权益再自动同意（进入退款中），政策外待客服审核，
     * 客服同意时再冻结（override）。
     */
    private Agg applyVirtual(OrderContext ctx, ApplyInput in, ReasonDef reason, SystemTrigger trigger) {
        if (VirtualAftersale.VOUCHER_EXPIRED.equals(reason.code()) && in.initiator() == Initiator.BUYER) {
            throw new BizException(AftersaleError.AFTERSALE_REASON_INVALID);
        }
        VirtualAftersale.Plan plan = virtual.plan(ctx, in.type(), reason, in.items(), in.force());
        Agg a = flow.create(new CreateSpec(
                ctx,
                in.type(),
                in.initiator(),
                trigger,
                reason,
                in.description(),
                in.evidenceKeys(),
                plan.lines(),
                List.of(),
                false,
                plan.policyIn(),
                in.actor(),
                in.caseNo(),
                null));
        if (plan.policyIn()) {
            virtual.freeze(a, in.force());
        }
        route(a, null, plan.policyIn(), in.actor());
        return a;
    }

    /** 服务券过期自动退款（VoucherExpired autoRefund，系统建单、政策内）：退该行全部剩余次数。 */
    String systemVoucherExpired(String orderNo, long itemId) {
        OrderContext ctx = facts.load(orderNo, "", false);
        if (store.lines.itemLockOwner(itemId) != null) {
            log.info("order {} item {} already in aftersale, expiry refund skipped", orderNo, itemId);
            return null;
        }
        Agg a = applyVirtual(
                ctx,
                new ApplyInput(
                        null,
                        orderNo,
                        AftersaleType.REFUND_ONLY_SHIPPED,
                        List.of(new ItemApply(itemId, null, null, null)),
                        List.of(),
                        VirtualAftersale.VOUCHER_EXPIRED,
                        null,
                        List.of(),
                        null,
                        Initiator.SYSTEM,
                        Actor.SYSTEM,
                        false,
                        null),
                reasons.require(VirtualAftersale.VOUCHER_EXPIRED),
                SystemTrigger.VOUCHER_EXPIRED);
        return a.no();
    }

    /**
     * 服务行系统单（工单 FAILED、60 天未预约、合并上门被取消）：退该行全部剩余。已被其他售后单占用或没有可退余额的跳过；
     * 单价 0（INCLUDED）没有钱可退，不建单（工单已终结）。
     *
     * @return 售后单号；未建为空
     */
    String systemService(String orderNo, long itemId, SystemTrigger trigger) {
        OrderContext ctx = facts.load(orderNo, "", false);
        if (store.lines.itemLockOwner(itemId) != null) {
            log.info("order {} item {} already in aftersale, service refund skipped", orderNo, itemId);
            return null;
        }
        var line = ctx.line(itemId);
        if (!line.remainingQty().isPositive()
                || !RefundMath.quantityCap(line, line.remainingQty()).isPositive()) {
            return null;
        }
        Agg a = services.system(
                ctx, itemId, line.remainingQty(), false, trigger, reasons.require(ServiceAftersale.UNFULFILLED), null);
        route(a, null, true, Actor.SYSTEM);
        return a.no();
    }

    /**
     * 主商品退款成功后的服务子行联动（售后“增值服务”第 2 条）：未开工取消工单并按退货件数退服务费；已完工按 completedServiceRefund；
     * 已开工不动（师傅在现场，转人工）。单价 0 的直接取消工单。
     */
    void linkedAfterMainRefund(String mainNo, String orderNo, java.util.Map<Long, Quantity> refundedGoods) {
        Agg main = store.lock(mainNo);
        OrderContext ctx = facts.load(orderNo, "", false);
        Responsibility resp = main.o.responsibility == null ? null : Responsibility.valueOf(main.o.responsibility);
        for (var w : flow.services.ofOrder(orderNo)) {
            Quantity q = refundedGoods.get(w.parentItemId());
            if (q == null || w.redoOf() != null) {
                continue;
            }
            var item = ctx.item(w.itemId());
            ServiceRefundRules.Linked action = ServiceRefundRules.linked(
                    com.yuanyuan.fulfillment.api.WorkOrderStatus.valueOf(w.status()),
                    ServiceAftersale.completedRule(item.afterSalePolicyJson()),
                    resp);
            if (action == ServiceRefundRules.Linked.NONE || store.lines.itemLockOwner(w.itemId()) != null) {
                continue;
            }
            var line = ctx.line(w.itemId());
            Quantity qty = new Quantity(ServiceRefundRules.linkedQuantity(
                    q.value(), line.remainingQty().value()));
            if (!qty.isPositive()) {
                if (action == ServiceRefundRules.Linked.CANCEL_AND_REFUND) {
                    flow.services.cancelDirect(mainNo, w, "MAIN_ITEM_REFUNDED");
                }
                continue;
            }
            if (!RefundMath.quantityCap(line, qty).isPositive()) {
                if (action == ServiceRefundRules.Linked.CANCEL_AND_REFUND && qty.compareTo(line.remainingQty()) >= 0) {
                    flow.services.cancelDirect(mainNo, w, "MAIN_ITEM_REFUNDED");
                }
                continue;
            }
            Agg a = services.system(
                    ctx,
                    w.itemId(),
                    qty,
                    action == ServiceRefundRules.Linked.REFUND_COMPLETED,
                    SystemTrigger.LINKED_SERVICE,
                    reasons.require(ServiceAftersale.UNFULFILLED),
                    mainNo);
            route(a, null, true, Actor.SYSTEM);
        }
    }

    /** 路由：未发货仅退款先拦截；政策内自动同意；政策外待审核（一期客服）。 */
    void route(Agg a, Decision d, boolean policyIn, Actor actor) {
        if (a.status() == AftersaleStatus.INTERCEPTING) {
            flow.intercepts.intercept(a);
            return;
        }
        String hits = d == null ? "" : String.join(",", d.ruleHits());
        if (policyIn) {
            Actor approver = actor.type() == ActorType.PLATFORM ? actor : Actor.SYSTEM;
            flow.approve(
                    a,
                    null,
                    Money.zero(SiteContext.currency()),
                    d == null ? null : d.returnMethod(),
                    null,
                    d != null && d.reshipWithReturn(),
                    d != null && d.chargeLabel(),
                    approver,
                    "Approved under return policy " + hits);
        } else {
            store.log(a.no(), Actor.SYSTEM, AftersaleAction.APPLY, null, null, "Needs review: " + hits, null, false);
        }
    }

    /** 判定结果与合计。 */
    record Plan(Decision decision, Money amount) {}

    /** 逐行判定后合并：全部政策内才算政策内；全部免退货才免退货；任一行面单费由买家承担即扣面单费。 */
    Plan plan(
            OrderContext ctx,
            AftersaleType type,
            ReasonDef reason,
            List<LineSpec> lines,
            List<String> evidence,
            BuyerRisk r,
            boolean byBuyer,
            ReturnMethod requested) {
        int evidenceCount = evidence == null
                ? 0
                : (int) evidence.stream().filter(e -> e != null && !e.isBlank()).count();
        boolean in = true;
        boolean allReturnless = true;
        boolean charge = false;
        boolean reshipWithReturn = false;
        java.time.Instant deadline = null;
        Set<String> hits = new LinkedHashSet<>();
        Money total = Money.zero(SiteContext.currency());
        ReturnPolicyEngine.PolicyConfig cfg = s.policy();
        for (LineSpec l : lines) {
            var it = ctx.item(l.itemId());
            Money amount = l.amount() != null
                    ? l.amount()
                    : RefundMath.quantityCap(ctx.line(l.itemId()), l.quantity() == null ? Quantity.ZERO : l.quantity());
            total = total.plus(amount);
            Decision d = ReturnPolicyEngine.evaluate(
                    new Request(
                            type,
                            reason,
                            evidenceCount,
                            facts.policyOf(ctx, it),
                            ctx.timing(l.itemId()),
                            r,
                            amount,
                            l.quantity() == null ? ctx.line(l.itemId()).remainingQty() : l.quantity(),
                            byBuyer,
                            requested,
                            s.now()),
                    cfg);
            in &= d.policyIn();
            allReturnless &= d.returnMethod() == ReturnMethod.RETURNLESS;
            charge |= d.chargeLabel();
            reshipWithReturn |= d.reshipWithReturn();
            hits.addAll(d.ruleHits());
            if (d.deadline() != null && (deadline == null || d.deadline().isBefore(deadline))) {
                deadline = d.deadline();
            }
        }
        ReturnMethod method = null;
        if (type == AftersaleType.RETURN_REFUND) {
            method = allReturnless
                    ? ReturnMethod.RETURNLESS
                    : requested == null || requested == ReturnMethod.RETURNLESS
                            ? ReturnMethod.PREPAID_LABEL
                            : requested;
            charge = ReturnPolicyEngine.chargeLabel(reason.responsibility(), policyOfFirst(ctx, lines), method);
        } else if (reshipWithReturn) {
            method = ReturnMethod.PREPAID_LABEL;
            charge = false;
        }
        if (in) {
            hits.remove("POLICY_OUT");
        } else {
            hits.remove("POLICY_IN");
        }
        return new Plan(new Decision(in, List.copyOf(hits), method, charge, reshipWithReturn, deadline), total);
    }

    private ReturnPolicyEngine.PolicySnapshot policyOfFirst(OrderContext ctx, List<LineSpec> lines) {
        return facts.policyOf(ctx, ctx.item(lines.getFirst().itemId()));
    }

    /**
     * 申请金额估算（强制退款复核阈值用，迭代 4 #123）：逐行取指定金额，未指定按件上限（与 plan 的合计同口径），不采信调用方的总额。
     * 订单或行不存在照常抛错。
     */
    Money requestedAmount(String orderNo, List<ItemApply> items) {
        OrderContext ctx = facts.load(orderNo, "", false);
        Money total = Money.zero(SiteContext.currency());
        for (LineSpec l : lines(ctx, items, false)) {
            total = total.plus(
                    l.amount() != null ? l.amount() : RefundMath.quantityCap(ctx.line(l.itemId()), l.quantity()));
        }
        return total;
    }

    /** 申请行：买家只能按 GOODS 行申请（赠品随主商品带入）；数量为空取剩余全部。 */
    List<LineSpec> lines(OrderContext ctx, List<ItemApply> items, boolean byBuyer) {
        if (items == null || items.isEmpty()) {
            throw new BizException(
                    AftersaleError.AFTERSALE_QUANTITY_EXCEEDED,
                    MessageText.variant(AftersaleError.AFTERSALE_QUANTITY_EXCEEDED, "noItems"));
        }
        List<LineSpec> out = new ArrayList<>();
        for (ItemApply i : items) {
            var it = ctx.item(i.itemId());
            if (byBuyer && it.itemType() != ItemType.GOODS) {
                throw new BizException(
                        AftersaleError.AFTERSALE_NOT_ELIGIBLE,
                        MessageText.variant(AftersaleError.AFTERSALE_NOT_ELIGIBLE, "item", i.itemId()));
            }
            Quantity q = i.quantity() == null ? ctx.line(i.itemId()).remainingQty() : i.quantity();
            out.add(new LineSpec(i.itemId(), q, i.amount()));
        }
        return out;
    }

    /**
     * 系统建“仅退款（未发货）”并走拦截（冷静期取消、申请取消、欺诈预警、客服代取消、FTC 超期、商品召回）。
     * itemIds 为空表示子单全部未发出的行；已被其他进行中售后单锁定的行跳过（不重复退款）。
     *
     * @return 售后单号；没有可退的行时为空
     */
    String systemUnshipped(
            String orderNo,
            List<Long> itemIds,
            SystemTrigger trigger,
            String reasonCode,
            Initiator initiator,
            Actor actor) {
        java.util.Map<Long, Quantity> whole = new java.util.LinkedHashMap<>();
        if (itemIds != null) {
            itemIds.forEach(id -> whole.put(id, null));
        }
        return systemUnshipped(orderNo, whole, trigger, reasonCode, initiator, actor, java.util.Set.of());
    }

    /** 自提单整单退款（变更 cn-#144）：unsellable 的行退款但不回可售库存。 */
    String systemPickup(String orderNo, SystemTrigger trigger, java.util.Set<Long> unsellable) {
        return systemUnshipped(
                orderNo, java.util.Map.of(), trigger, trigger.name(), Initiator.SYSTEM, Actor.SYSTEM, unsellable);
    }

    /**
     * 同上，可按行指定件数（卖家缺货退款，2026-11-28 staging 走查 FC-1：曾丢掉件数按整行退）。件数为 null 表示该行剩余全部；
     * 超过剩余件数或不是正数时 {@link AftersaleError#AFTERSALE_QUANTITY_EXCEEDED}。Map 为空表示子单全部未发出的行。
     */
    String systemUnshipped(
            String orderNo,
            java.util.Map<Long, Quantity> requested,
            SystemTrigger trigger,
            String reasonCode,
            Initiator initiator,
            Actor actor) {
        return systemUnshipped(orderNo, requested, trigger, reasonCode, initiator, actor, java.util.Set.of());
    }

    private String systemUnshipped(
            String orderNo,
            java.util.Map<Long, Quantity> requested,
            SystemTrigger trigger,
            String reasonCode,
            Initiator initiator,
            Actor actor,
            java.util.Set<Long> unsellable) {
        OrderContext ctx = facts.load(orderNo, "", false);
        ReasonDef reason = reasons.require(reasonCode);
        List<LineSpec> lines = new ArrayList<>();
        for (var l : ctx.lines().values()) {
            if (requested != null && !requested.isEmpty() && !requested.containsKey(l.itemId())) {
                continue;
            }
            var it = ctx.item(l.itemId());
            if (it.shippedAt() != null
                    || it.itemType() == ItemType.SERVICE
                    || !l.remainingQty().isPositive()) {
                continue; // 已发出 / 服务行 / 已退完：不在本次范围（全都如此时由调用方报“没有可退的行”）
            }
            Quantity want = requested == null ? null : requested.get(l.itemId());
            if (want != null && (!want.isPositive() || want.compareTo(l.remainingQty()) > 0)) {
                throw new BizException(AftersaleError.AFTERSALE_QUANTITY_EXCEEDED);
            }
            String owner = store.lines.itemLockOwner(l.itemId());
            if (owner != null) {
                log.info("order {} item {} already in aftersale {}, skipped", orderNo, l.itemId(), owner);
                continue;
            }
            lines.add(new LineSpec(l.itemId(), want == null ? l.remainingQty() : want, null));
        }
        if (lines.isEmpty()) {
            log.warn("order {} has nothing to refund for {}", orderNo, trigger);
            return null;
        }
        Agg a = flow.create(new CreateSpec(
                ctx,
                AftersaleType.REFUND_ONLY_UNSHIPPED,
                initiator,
                trigger,
                reason,
                null,
                List.of(),
                lines,
                List.of(),
                false,
                true,
                actor,
                null,
                null));
        for (ItemRow it : a.items) {
            if (unsellable.contains(it.itemId)) {
                it.restockCondition = RestockCondition.DEFECTIVE.name();
                it.updatedAt = s.nowUtc();
                store.lines.updateItem(it);
            }
        }
        flow.intercepts.intercept(a);
        return a.no();
    }
}
