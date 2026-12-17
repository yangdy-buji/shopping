package com.yuanyuan.aftersale.application;

import com.yuanyuan.aftersale.api.AftersaleAction;
import com.yuanyuan.aftersale.api.AftersaleError;
import com.yuanyuan.aftersale.api.AftersaleStatus;
import com.yuanyuan.aftersale.api.AftersaleType;
import com.yuanyuan.aftersale.api.GiftChoice;
import com.yuanyuan.aftersale.api.GiftHandling;
import com.yuanyuan.aftersale.api.GiftResult;
import com.yuanyuan.aftersale.api.Initiator;
import com.yuanyuan.aftersale.api.ReturnMethod;
import com.yuanyuan.aftersale.api.SystemTrigger;
import com.yuanyuan.aftersale.application.AftersaleStore.Actor;
import com.yuanyuan.aftersale.application.AftersaleStore.Agg;
import com.yuanyuan.aftersale.application.OrderFactsService.OrderContext;
import com.yuanyuan.aftersale.domain.AftersaleTransitions;
import com.yuanyuan.aftersale.domain.RefundMath;
import com.yuanyuan.aftersale.domain.RefundMath.LineFacts;
import com.yuanyuan.aftersale.domain.RestockCondition;
import com.yuanyuan.aftersale.domain.ReturnPolicyEngine.ReasonDef;
import com.yuanyuan.aftersale.domain.TimeoutRules;
import com.yuanyuan.aftersale.infrastructure.AftersaleRows.GiftRow;
import com.yuanyuan.aftersale.infrastructure.AftersaleRows.ItemRow;
import com.yuanyuan.aftersale.infrastructure.AftersaleRows.OrderRow;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.events.aftersale.AftersaleCreated;
import com.yuanyuan.pricing.core.ItemType;
import com.yuanyuan.promotion.api.PromotionCalcApi;
import com.yuanyuan.promotion.api.PromotionCalcApi.GiftReturnItem;
import com.yuanyuan.promotion.api.PromotionCalcApi.GiftReturnQuery;
import com.yuanyuan.promotion.api.PromotionCalcApi.GiftReturnRequirement;
import com.yuanyuan.trade.api.AutoCompleteHoldReason;
import com.yuanyuan.trade.api.TradeInternalApi;
import com.yuanyuan.trade.api.TradeInternalApi.ItemForAftersale;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * 售后单编排（设计“关键流程”“系统发起的售后”）：建单（行锁、自动完成暂停、须退赠品）、同意与路由。写方法须在事务内调用。
 * 拦截、退货、补发、关闭与转客服分别在 {@link InterceptFlow}、{@link ReturnFlow}、{@link ReshipFlow}、{@link AftersaleCloser}，
 * 经本类的同名字段访问（与 {@link #refund} 一致），协作类之间不反向依赖本类。
 */
@Component
class AftersaleFlow {

    /** 不涉及赠品退回的原因：未收到货、丢件、退回发件人（赠品视为同样未收到，不扣）。 */
    /** 不要求退回赠品、不扣赠品价值的原因（召回：赠品留给买家，变更 iteration-5 #70）。 */
    static final Set<String> NO_GIFT_REASONS = Set.of(
            "NOT_RECEIVED",
            "PACKAGE_LOST",
            "RETURN_TO_SENDER",
            "PRODUCT_RECALL",
            "SERVICE_NOT_NEEDED",
            "SITE_NOT_READY",
            "INSTALL_QUALITY",
            ServiceAftersale.UNFULFILLED);

    final AftersaleSupport s;
    final AftersaleStore store;
    final OrderFactsService facts;
    final RefundFlow refund;
    final TimeoutConfigs timeouts;
    final InterceptFlow intercepts;
    final ReturnFlow returns;
    final ReshipFlow reships;
    final AftersaleCloser closer;
    private final PromotionCalcApi promotion;
    private final TradeInternalApi trade;
    final VirtualAftersale virtual;
    final ServiceWorkOrders services;
    final NotReceivedFreight notReceivedFreight;
    final RefundRetries refundRetries;

    AftersaleFlow(
            AftersaleSupport s,
            AftersaleStore store,
            OrderFactsService facts,
            RefundFlow refund,
            TimeoutConfigs timeouts,
            InterceptFlow intercepts,
            ReturnFlow returns,
            ReshipFlow reships,
            AftersaleCloser closer,
            PromotionCalcApi promotion,
            TradeInternalApi trade,
            VirtualAftersale virtual,
            ServiceWorkOrders services,
            NotReceivedFreight notReceivedFreight,
            RefundRetries refundRetries) {
        this.refundRetries = refundRetries;
        this.notReceivedFreight = notReceivedFreight;
        this.services = services;
        this.virtual = virtual;
        this.s = s;
        this.store = store;
        this.facts = facts;
        this.refund = refund;
        this.timeouts = timeouts;
        this.intercepts = intercepts;
        this.returns = returns;
        this.reships = reships;
        this.closer = closer;
        this.promotion = promotion;
        this.trade = trade;
    }

    // ================================================================ 建单

    /** @param uses 服务券退几次（虚拟商品，迭代 5 切片 5A；其他行为空） */
    record LineSpec(long itemId, Quantity quantity, Money amount, Integer uses) {
        LineSpec(long itemId, Quantity quantity, Money amount) {
            this(itemId, quantity, amount, null);
        }
    }

    /**
     * 建单参数。
     *
     * @param giftChoiceRequired 买家须为须退赠品选择处理方式（否则默认保留并扣款）
     * @param restockAtWarehouse 非空：退款成功后按该仓回补（退回发件人的包裹已在仓）
     */
    record CreateSpec(
            OrderContext ctx,
            AftersaleType type,
            Initiator initiator,
            SystemTrigger trigger,
            ReasonDef reason,
            String description,
            List<String> evidenceKeys,
            List<LineSpec> lines,
            List<GiftChoice> giftChoices,
            boolean giftChoiceRequired,
            boolean policyIn,
            Actor actor,
            String caseNo,
            Long restockAtWarehouse) {}

    /** 建好的行与赠品。 */
    record Built(Map<Long, ItemRow> items, List<GiftRow> gifts) {}

    /** 校验行与金额（按件上限、行可退余额）并带入须退赠品。 */
    Built build(String no, CreateSpec spec) {
        OrderContext ctx = spec.ctx();
        boolean unshipped = spec.type() == AftersaleType.REFUND_ONLY_UNSHIPPED;
        if (spec.lines() == null || spec.lines().isEmpty()) {
            throw new BizException(
                    AftersaleError.AFTERSALE_QUANTITY_EXCEEDED,
                    MessageText.variant(AftersaleError.AFTERSALE_QUANTITY_EXCEEDED, "noItems"));
        }
        Map<Long, ItemRow> items = new LinkedHashMap<>();
        for (LineSpec l : spec.lines()) {
            if (items.containsKey(l.itemId())) {
                throw new BizException(
                        AftersaleError.AFTERSALE_QUANTITY_EXCEEDED,
                        MessageText.variant(AftersaleError.AFTERSALE_QUANTITY_EXCEEDED, "duplicateItem", l.itemId()));
            }
            items.put(l.itemId(), itemRow(no, ctx, l, spec.type()));
        }
        List<GiftRow> gifts = new ArrayList<>();
        if (!NO_GIFT_REASONS.contains(spec.reason().code())) {
            for (GiftReturnItem g : giftsToReturn(ctx, items.values())) {
                ItemForAftersale gi = giftItem(ctx, g.giftLineKey());
                if (gi == null || items.containsKey(gi.itemId())) {
                    continue;
                }
                Quantity q = g.qtyToReturn() == null ? gi.quantity() : g.qtyToReturn();
                LineFacts gl = ctx.line(gi.itemId());
                if (q.compareTo(gl.remainingQty()) > 0) {
                    q = gl.remainingQty();
                }
                if (!q.isPositive()) {
                    continue;
                }
                items.put(
                        gi.itemId(),
                        itemRow(
                                no,
                                ctx,
                                new LineSpec(gi.itemId(), q, Money.zero(SiteContext.currency())),
                                spec.type()));
                if (!unshipped) {
                    gifts.add(giftRow(no, gi, g, q, choice(spec, gi.itemId())));
                }
            }
        }
        for (ItemRow it : items.values()) {
            if (ItemType.SERVICE.name().equals(it.itemType)) {
                continue; // 服务行不占库存，不回补
            }
            if (unshipped || spec.restockAtWarehouse() != null) {
                it.restock = true;
                it.restockCondition = RestockCondition.RESELLABLE.name();
            }
        }
        return new Built(items, gifts);
    }

    /** 买家修改或被拒后重提：整体替换行与赠品（重新加行锁），更新原因与说明。 */
    void replaceItems(Agg a, CreateSpec spec) {
        OrderRow o = a.o;
        Built b = build(o.aftersaleNo, spec);
        store.lines.unlockItems(o.aftersaleNo);
        for (ItemRow it : a.items) {
            store.lines.deleteItem(o.aftersaleNo, it.itemId);
        }
        store.lines.deleteGifts(o.aftersaleNo);
        LocalLocks.lock(store, s, o.aftersaleNo, b.items().keySet());
        BigDecimal apply = BigDecimal.ZERO;
        for (ItemRow it : b.items().values()) {
            store.lines.insertItem(it);
            apply = apply.add(it.applyAmount);
        }
        for (GiftRow g : b.gifts()) {
            store.lines.insertGift(g);
        }
        o.type = spec.type().name();
        o.reasonCode = spec.reason().code();
        o.responsibility = spec.reason().responsibility().name();
        o.description = spec.description() == null ? null : AftersaleStore.truncate(spec.description(), 1000);
        o.applyAmount = apply;
        o.approvedAmount = null;
        o.policyIn = spec.policyIn();
        long logId = store.logId(o.aftersaleNo, spec.actor(), AftersaleAction.MODIFY, spec.description(), null, true);
        if (spec.evidenceKeys() != null) {
            for (String key : spec.evidenceKeys()) {
                store.addEvidence(o.aftersaleNo, logId, spec.actor(), key);
            }
        }
        a.items = store.lines.items(o.aftersaleNo);
        a.gifts = store.lines.gifts(o.aftersaleNo);
    }

    /** 建单：校验行与金额 → 须退赠品 → 行锁 → 交易暂停自动完成 → 落库 → AftersaleCreated。 */
    Agg create(CreateSpec spec) {
        OrderContext ctx = spec.ctx();
        String no = s.no("AS");
        boolean unshipped = spec.type() == AftersaleType.REFUND_ONLY_UNSHIPPED;
        Built built = build(no, spec);
        Map<Long, ItemRow> items = built.items();
        List<GiftRow> gifts = built.gifts();

        LocalLocks.lock(store, s, no, items.keySet());
        trade.pauseAutoComplete(ctx.order().orderNo(), AutoCompleteHoldReason.AFTERSALE, no);

        OrderRow o = newOrderRow(no, spec, ctx, items);
        Instant now = s.now();
        initNode(o, unshipped, now);
        persist(no, spec, o, items, gifts);
        Agg a = store.get(no);
        publishCreated(a, o, no, now);
        services.holdChildren(a);
        return a;
    }

    /** 新售后单主行：订单快照、发起方、类型与原因、申请金额（行申请金额之和）及各金额与标记的初始值。 */
    private OrderRow newOrderRow(String no, CreateSpec spec, OrderContext ctx, Map<Long, ItemRow> items) {
        OrderRow o = new OrderRow();
        o.id = s.id();
        o.aftersaleNo = no;
        o.orderNo = ctx.order().orderNo();
        o.parentOrderNo = ctx.order().parentOrderNo();
        o.bizCode = ctx.order().bizCode();
        o.payNo = ctx.order().payNo() != null
                ? ctx.order().payNo()
                : ctx.refundable().payNo();
        o.userId = ctx.order().userId();
        o.sellerId = ctx.order().sellerId();
        o.initiator = spec.initiator().name();
        o.systemTrigger = spec.trigger() == null ? null : spec.trigger().name();
        o.type = spec.type().name();
        o.fulfillmentType = FulfillmentType.orPhysical(ctx.order().fulfillmentType());
        o.deliveryBy = ctx.order().deliveryBy();
        o.reasonCode = spec.reason().code();
        o.responsibility = spec.reason().responsibility().name();
        o.description = spec.description() == null ? null : AftersaleStore.truncate(spec.description(), 1000);
        o.policyIn = spec.policyIn();
        BigDecimal apply = BigDecimal.ZERO;
        for (ItemRow it : items.values()) {
            apply = apply.add(it.applyAmount);
        }
        o.applyAmount = apply;
        o.refundFreightAmount = BigDecimal.ZERO;
        o.sellerBorneFreight = BigDecimal.ZERO;
        o.returnLabelFee = BigDecimal.ZERO;
        o.giftDeductionAmount = BigDecimal.ZERO;
        o.currency = SiteContext.currencyCode();
        o.interveneStatus = "NONE";
        o.disputeHold = ctx.order().disputeHold();
        o.refundOnScan = false;
        o.reshipWithReturn = false;
        o.resubmitCount = 0;
        o.caseNo = spec.caseNo();
        o.returnWarehouseId = spec.restockAtWarehouse();
        return o;
    }

    /** 初始节点：未发货仅退款进拦截中，其余进待审核（政策复核）；按超时配置算节点截止，写创建与更新时间、版本 0。 */
    private void initNode(OrderRow o, boolean unshipped, Instant now) {
        if (unshipped) {
            o.status = AftersaleStatus.INTERCEPTING.name();
            o.subNode = TimeoutRules.ANY;
        } else {
            o.status = AftersaleStatus.WAIT_SELLER_AUDIT.name();
            o.subNode = "POLICY_REVIEW";
        }
        o.nodeDeadlineAt = AftersaleSupport.utc(timeouts.deadline(o.type, o.status, o.subNode, now));
        o.createdAt = AftersaleSupport.utc(now);
        o.updatedAt = o.createdAt;
        o.version = 0;
    }

    /** 落库：主行、售后行、赠品行，再写申请日志与凭证。 */
    private void persist(String no, CreateSpec spec, OrderRow o, Map<Long, ItemRow> items, List<GiftRow> gifts) {
        store.orders.insert(o);
        for (ItemRow it : items.values()) {
            store.lines.insertItem(it);
        }
        for (GiftRow g : gifts) {
            store.lines.insertGift(g);
        }
        long logId = store.logId(no, spec.actor(), AftersaleAction.APPLY, spec.description(), null, true);
        if (spec.evidenceKeys() != null) {
            for (String key : spec.evidenceKeys()) {
                store.addEvidence(no, logId, spec.actor(), key);
            }
        }
    }

    /** 发布 AftersaleCreated 与首个 AftersaleStatusChanged。 */
    private void publishCreated(Agg a, OrderRow o, String no, Instant now) {
        s.publisher.publishEvent(new AftersaleCreated(
                DomainEvent.newEventId(),
                no,
                now,
                no,
                o.orderNo,
                o.parentOrderNo,
                o.userId,
                o.sellerId,
                o.type,
                o.initiator,
                o.systemTrigger,
                o.reasonCode,
                Money.of(o.applyAmount, SiteContext.currency()),
                a.itemIds(),
                null,
                o.bizCode));
        s.publisher.publishEvent(store.statusChanged(a, null, null));
    }

    private ItemRow itemRow(String no, OrderContext ctx, LineSpec l, AftersaleType type) {
        ItemForAftersale it = ctx.item(l.itemId());
        LineFacts lf = ctx.line(l.itemId());
        Quantity q = l.quantity() == null ? lf.remainingQty() : l.quantity();
        if (q.isNegative() || (q.isZero() && type != AftersaleType.REFUND_ONLY_SHIPPED)) {
            throw new BizException(
                    AftersaleError.AFTERSALE_QUANTITY_EXCEEDED,
                    MessageText.variant(AftersaleError.AFTERSALE_QUANTITY_EXCEEDED, "item", l.itemId()));
        }
        if (l.quantity() != null && !q.isWhole()) { // 申请件数只收整数（cn-#75）；缺省取剩余件数，不受影响
            throw new BizException(
                    AftersaleError.AFTERSALE_QUANTITY_EXCEEDED,
                    MessageText.variant(AftersaleError.AFTERSALE_QUANTITY_EXCEEDED, "wholeNumber"));
        }
        Money amount = l.amount() != null ? l.amount() : RefundMath.quantityCap(lf, q);
        // 赠品不退款；补发（换同款）金额为 0（07-售后“补发”：申请金额为 0，无货转退款时再按件上限改写）
        if (it.itemType() == ItemType.GIFT || type == AftersaleType.RESHIP) {
            amount = Money.zero(SiteContext.currency());
        }
        String v = RefundMath.lineViolation(lf, q, amount);
        if (RefundMath.QUANTITY_EXCEEDED.equals(v)) {
            throw new BizException(
                    AftersaleError.AFTERSALE_QUANTITY_EXCEEDED,
                    MessageText.variant(AftersaleError.AFTERSALE_QUANTITY_EXCEEDED, "item", l.itemId()));
        }
        if (v != null) {
            throw new BizException(
                    AftersaleError.AFTERSALE_AMOUNT_EXCEEDED,
                    MessageText.variant(AftersaleError.AFTERSALE_AMOUNT_EXCEEDED, "itemViolations", l.itemId(), v));
        }
        ItemRow r = new ItemRow();
        r.id = s.id();
        r.aftersaleNo = no;
        r.itemId = it.itemId();
        if (it.itemType() == ItemType.SERVICE) {
            var wo = services.latest(ctx.order().orderNo(), it.itemId());
            r.workOrderNo = wo == null ? null : wo.workOrderNo();
        }
        r.offerId = it.offerId();
        r.productId = it.productId();
        r.title = it.title() == null ? "Item " + it.itemId() : AftersaleStore.truncate(it.title(), 255);
        r.itemType = it.itemType().name();
        r.parentItemId = it.parentItemId();
        r.quantity = q.value();
        r.lineQuantity = it.quantity().value();
        r.linePayAmount = lf.linePay().amount();
        r.lineRefundedBefore = lf.lineRefunded().amount();
        r.maxRefundable = RefundMath.quantityCap(lf, q).amount();
        r.applyAmount = amount.amount();
        r.virtualUses = l.uses();
        r.restock = false;
        r.restocked = false;
        r.currency = SiteContext.currencyCode();
        r.createdAt = s.nowUtc();
        r.updatedAt = r.createdAt;
        return r;
    }

    /**
     * 须一并退回的赠品（营销 checkGiftReturn，传入此前已退与本次要退的行）。整单退完时所有赠品行都须退回，不再调营销。
     * 行键：适配层用订单行 id 作为 lineKey，营销返回的 giftLineKey 按 order_item.gift_line_key 换回赠品行。
     */
    List<GiftReturnItem> giftsToReturn(OrderContext ctx, java.util.Collection<ItemRow> rows) {
        Map<Long, Quantity> returning = new HashMap<>();
        for (ItemRow r : rows) {
            if (ItemType.GOODS.name().equals(r.itemType) && r.quantity.signum() > 0) {
                returning.put(r.itemId, new Quantity(r.quantity));
            }
        }
        if (returning.isEmpty()) {
            return List.of();
        }
        boolean hasGift = ctx.items().values().stream().anyMatch(i -> i.itemType() == ItemType.GIFT);
        if (!hasGift) {
            return List.of();
        }
        boolean wholeOrder = true;
        for (LineFacts l : ctx.lines().values()) {
            if (l.itemType() == ItemType.GOODS) {
                Quantity q = returning.getOrDefault(l.itemId(), Quantity.ZERO);
                if (q.compareTo(l.remainingQty()) < 0) {
                    wholeOrder = false;
                }
            }
        }
        if (wholeOrder) {
            List<GiftReturnItem> all = new ArrayList<>();
            for (ItemForAftersale i : ctx.items().values()) {
                if (i.itemType() == ItemType.GIFT) {
                    all.add(new GiftReturnItem(
                            giftKey(i),
                            i.giftPromotionId(),
                            i.offerId(),
                            ctx.line(i.itemId()).remainingQty(),
                            i.giftValue() == null ? Money.zero(SiteContext.currency()) : i.giftValue()));
                }
            }
            return all;
        }
        List<PromotionCalcApi.ReturningLine> lines = new ArrayList<>();
        for (LineFacts l : ctx.lines().values()) {
            if (l.itemType() != ItemType.GOODS) {
                continue;
            }
            Quantity q = l.refundedQty().plus(returning.getOrDefault(l.itemId(), Quantity.ZERO));
            if (q.isPositive()) {
                lines.add(new PromotionCalcApi.ReturningLine(String.valueOf(l.itemId()), q));
            }
        }
        GiftReturnRequirement req =
                promotion.checkGiftReturn(new GiftReturnQuery(ctx.order().parentOrderNo(), lines));
        return req == null || req.items() == null ? List.of() : req.items();
    }

    private static String giftKey(ItemForAftersale i) {
        return i.giftLineKey() != null ? i.giftLineKey() : String.valueOf(i.itemId());
    }

    private static ItemForAftersale giftItem(OrderContext ctx, String giftLineKey) {
        for (ItemForAftersale i : ctx.items().values()) {
            if (i.itemType() == ItemType.GIFT
                    && (giftLineKey.equals(i.giftLineKey()) || giftLineKey.equals(String.valueOf(i.itemId())))) {
                return i;
            }
        }
        return null;
    }

    private static GiftHandling choice(CreateSpec spec, long giftItemId) {
        if (spec.giftChoices() != null) {
            for (GiftChoice c : spec.giftChoices()) {
                if (c.giftItemId() == giftItemId && c.handling() != null) {
                    return c.handling();
                }
            }
        }
        if (spec.giftChoiceRequired()) {
            throw new BizException(
                    AftersaleError.AFTERSALE_GIFT_CHOICE_REQUIRED,
                    MessageText.variant(AftersaleError.AFTERSALE_GIFT_CHOICE_REQUIRED, "gift", giftItemId));
        }
        return spec.type() == AftersaleType.RETURN_REFUND ? GiftHandling.RETURN : GiftHandling.KEEP_DEDUCT;
    }

    private GiftRow giftRow(String no, ItemForAftersale gi, GiftReturnItem g, Quantity q, GiftHandling handling) {
        GiftRow r = new GiftRow();
        r.id = s.id();
        r.aftersaleNo = no;
        r.giftItemId = gi.itemId();
        r.promotionId =
                g.promotionId() != null ? g.promotionId() : gi.giftPromotionId() == null ? 0L : gi.giftPromotionId();
        r.offerId = gi.offerId();
        r.title = gi.title() == null ? "" : AftersaleStore.truncate(gi.title(), 255);
        r.quantity = q.value();
        r.deductValue = g.deductIfNotReturned() != null
                ? g.deductIfNotReturned().amount()
                : gi.giftValue() == null ? BigDecimal.ZERO : gi.giftValue().amount();
        r.handling = handling.name();
        r.result = GiftResult.PENDING.name();
        r.currency = SiteContext.currencyCode();
        r.createdAt = s.nowUtc();
        r.updatedAt = r.createdAt;
        return r;
    }

    // ================================================================ 同意与路由

    /**
     * 同意（政策内由系统自动同意，政策外由客服）：可按行改金额（不超过按件上限与行可退余额）、追加退运费（取子单运费锁；
     * freight 为 null 时按 {@link NotReceivedFreight} 规则，未收到货 / 丢件退完子单商品时退运费余额）；
     * 退货退款 → 待买家退货（预付面单）或免退货直接退款；仅退款 → 退款中；补发 → 补发中或须寄回时待买家退货。
     */
    void approve(
            Agg a,
            Map<Long, Money> approved,
            Money freight,
            ReturnMethod method,
            Long warehouseId,
            boolean reshipWithReturn,
            boolean chargeLabel,
            Actor actor,
            String content) {
        AftersaleTransitions.require(a.status(), AftersaleStatus.WAIT_SELLER_AUDIT);
        OrderRow o = a.o;
        OrderContext ctx = facts.load(o.orderNo, o.aftersaleNo, false);
        approveLines(a, approved, ctx);
        applyFreight(a, ctx, freight);
        BigDecimal sum = BigDecimal.ZERO;
        for (ItemRow it : a.items) {
            sum = sum.add(it.approvedAmount);
        }
        o.approvedAmount = sum;
        AftersaleType type = AftersaleType.valueOf(o.type);
        switch (type) {
            case RETURN_REFUND -> routeReturnRefund(a, ctx, method, warehouseId, chargeLabel, actor, content);
            case REFUND_ONLY_SHIPPED -> routeRefundOnlyShipped(a, actor, content);
            case RESHIP -> routeReship(a, ctx, warehouseId, reshipWithReturn, actor, content);
            case REFUND_ONLY_UNSHIPPED -> throw new BizException(AftersaleError.AFTERSALE_STATE_INVALID);
        }
    }

    /** 逐行定同意金额（未给的取申请金额），校验不超过按件上限与行可退余额后写回。 */
    private void approveLines(Agg a, Map<Long, Money> approved, OrderContext ctx) {
        for (ItemRow it : a.items) {
            Money amount = approved != null && approved.containsKey(it.itemId)
                    ? approved.get(it.itemId)
                    : Money.of(it.applyAmount, SiteContext.currency());
            String v = RefundMath.lineViolation(ctx.line(it.itemId), AftersaleSupport.qty(it.quantity), amount);
            if (v != null) {
                throw new BizException(
                        AftersaleError.AFTERSALE_AMOUNT_EXCEEDED,
                        MessageText.variant(AftersaleError.AFTERSALE_AMOUNT_EXCEEDED, "itemViolations", it.itemId, v));
            }
            it.approvedAmount = amount.amount();
            it.updatedAt = s.nowUtc();
            store.lines.updateItem(it);
        }
    }

    /** 退运费：未显式给时按未收到货 / 丢件规则；给了正数时取子单运费锁、校验不超过运费余额并累计卖家承担运费。 */
    private void applyFreight(Agg a, OrderContext ctx, Money freight) {
        OrderRow o = a.o;
        // 未显式给退运费（null）：未收到货 / 丢件的仅退款按规则退运费（E27，#710），其余不退
        if (freight == null) {
            if (AftersaleType.REFUND_ONLY_SHIPPED.name().equals(o.type)) {
                notReceivedFreight.apply(a, ctx);
            }
        }
        Money f = freight == null ? Money.zero(SiteContext.currency()) : freight;
        if (f.isNegative()) {
            throw new BizException(AftersaleError.AFTERSALE_FREIGHT_EXCEEDED);
        }
        if (f.isPositive()) {
            if (store.lines.lockFreight(o.orderNo, o.aftersaleNo, s.nowUtc()) == 0
                    && !o.aftersaleNo.equals(store.lines.freightLockOwner(o.orderNo))) {
                throw new BizException(AftersaleError.AFTERSALE_FREIGHT_LOCKED);
            }
            if (f.greaterThan(ctx.facts().freightBalance())) {
                throw new BizException(AftersaleError.AFTERSALE_FREIGHT_EXCEEDED);
            }
            o.refundFreightAmount = f.amount();
            o.sellerBorneFreight =
                    AftersaleSupport.moneyOrZero(o.sellerBorneFreight).plus(f).amount();
        }
    }

    /** 退货退款路由：免退货直接退款（赠品全留），否则建退货并进待买家退货。 */
    private void routeReturnRefund(
            Agg a,
            OrderContext ctx,
            ReturnMethod method,
            Long warehouseId,
            boolean chargeLabel,
            Actor actor,
            String content) {
        OrderRow o = a.o;
        if (method == ReturnMethod.RETURNLESS) {
            o.returnMethod = ReturnMethod.RETURNLESS.name();
            store.keepAllGifts(a);
            refund.start(a, actor, AftersaleAction.APPROVE, content);
        } else {
            returns.setupReturn(a, method == null ? ReturnMethod.PREPAID_LABEL : method, warehouseId, chargeLabel, ctx);
            returns.moveToWaitReturn(a, actor, content);
        }
    }

    /** 已发货仅退款路由：赠品全留，虚拟商品按申请金额冻结，然后进入退款中。 */
    private void routeRefundOnlyShipped(Agg a, Actor actor, String content) {
        OrderRow o = a.o;
        store.keepAllGifts(a);
        if (VirtualAftersale.isVirtual(o.fulfillmentType)) {
            // 虚拟商品：金额以冻结结果为准（客服同意即 override：已查看凭证、不可退券经核实后退）
            for (ItemRow it : a.items) {
                it.approvedAmount = it.applyAmount;
                store.lines.updateItem(it);
            }
            o.approvedAmount = o.applyAmount;
            virtual.freeze(a, true);
        }
        refund.start(a, actor, AftersaleAction.APPROVE, content);
    }

    /** 补发路由：须寄回时建退货并进待买家退货，否则赠品全留、进补发中并排补发。 */
    private void routeReship(
            Agg a, OrderContext ctx, Long warehouseId, boolean reshipWithReturn, Actor actor, String content) {
        OrderRow o = a.o;
        if (reshipWithReturn) {
            o.reshipWithReturn = true;
            returns.setupReturn(a, ReturnMethod.PREPAID_LABEL, warehouseId, false, ctx);
            returns.moveToWaitReturn(a, actor, content);
        } else {
            store.keepAllGifts(a);
            store.move(a, AftersaleStatus.RESHIPPING, null, null, actor, AftersaleAction.RESHIP_APPROVED, content);
            reships.scheduleReship(o.aftersaleNo);
        }
    }
}
