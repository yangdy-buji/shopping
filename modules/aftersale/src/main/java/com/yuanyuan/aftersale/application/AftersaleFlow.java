package com.yuanyuan.aftersale.application;

import com.yuanyuan.aftersale.api.AftersaleAction;
import com.yuanyuan.aftersale.api.AftersaleError;
import com.yuanyuan.aftersale.api.AftersaleStatus;
import com.yuanyuan.aftersale.api.AftersaleType;
import com.yuanyuan.aftersale.api.GiftChoice;
import com.yuanyuan.aftersale.api.GiftHandling;
import com.yuanyuan.aftersale.api.GiftResult;
import com.yuanyuan.aftersale.api.Initiator;
import com.yuanyuan.aftersale.api.InspectResult;
import com.yuanyuan.aftersale.api.ReturnMethod;
import com.yuanyuan.aftersale.api.SystemTrigger;
import com.yuanyuan.aftersale.application.AftersaleStore.Actor;
import com.yuanyuan.aftersale.application.AftersaleStore.Agg;
import com.yuanyuan.aftersale.application.OrderFactsService.OrderContext;
import com.yuanyuan.aftersale.domain.AftersaleTransitions;
import com.yuanyuan.aftersale.domain.RefundMath;
import com.yuanyuan.aftersale.domain.RefundMath.LineFacts;
import com.yuanyuan.aftersale.domain.ReturnPolicyEngine.ReasonDef;
import com.yuanyuan.aftersale.domain.TimeoutRules;
import com.yuanyuan.aftersale.infrastructure.AftersaleRows.EvidenceRow;
import com.yuanyuan.aftersale.infrastructure.AftersaleRows.GiftRow;
import com.yuanyuan.aftersale.infrastructure.AftersaleRows.ItemRow;
import com.yuanyuan.aftersale.infrastructure.AftersaleRows.OrderRow;
import com.yuanyuan.aftersale.infrastructure.AftersaleRows.ReturnShipmentRow;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.cs.api.CsCaseInternalApi;
import com.yuanyuan.cs.api.CsCaseInternalApi.OpenSystemCaseCommand;
import com.yuanyuan.cs.api.Priority;
import com.yuanyuan.events.aftersale.AftersaleClosed;
import com.yuanyuan.events.aftersale.AftersaleCreated;
import com.yuanyuan.events.aftersale.AftersaleReshipped;
import com.yuanyuan.events.aftersale.ReshipLineBrief;
import com.yuanyuan.fulfillment.api.FulfillmentApi;
import com.yuanyuan.fulfillment.api.FulfillmentApi.CreateReturnLabelCommand;
import com.yuanyuan.fulfillment.api.FulfillmentApi.InterceptCommand;
import com.yuanyuan.fulfillment.api.FulfillmentApi.InterceptLine;
import com.yuanyuan.fulfillment.api.FulfillmentApi.InterceptResultView;
import com.yuanyuan.fulfillment.api.FulfillmentApi.ReshipAllocation;
import com.yuanyuan.fulfillment.api.FulfillmentApi.ReshipCommand;
import com.yuanyuan.fulfillment.api.FulfillmentApi.ReshipView;
import com.yuanyuan.fulfillment.api.FulfillmentApi.ReturnLabelView;
import com.yuanyuan.fulfillment.api.FulfillmentApi.ReturnLineDto;
import com.yuanyuan.fulfillment.api.FulfillmentApi.TrackReturnCommand;
import com.yuanyuan.inventory.api.StockApi;
import com.yuanyuan.inventory.api.StockApi.AllocationView;
import com.yuanyuan.inventory.api.StockShortageException;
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
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 售后单编排（设计“关键流程”“系统发起的售后”）：建单（行锁、自动完成暂停、赠品）、同意与路由、拦截（先锁货再退钱）、
 * 退货（预付面单、自寄、首扫、签收、验收）、补发、关闭（作废未用面单）与转客服。写方法须在事务内调用。
 */
@Component
class AftersaleFlow {

    private static final Logger log = LoggerFactory.getLogger(AftersaleFlow.class);

    /** 不涉及赠品退回的原因：未收到货、丢件、退回发件人（赠品视为同样未收到，不扣）。 */
    static final Set<String> NO_GIFT_REASONS = Set.of("NOT_RECEIVED", "PACKAGE_LOST", "RETURN_TO_SENDER");

    final AftersaleSupport s;
    final AftersaleStore store;
    final OrderFactsService facts;
    final RefundFlow refund;
    final TimeoutConfigs timeouts;
    private final FulfillmentApi fulfillment;
    private final StockApi stock;
    private final PromotionCalcApi promotion;
    private final CsCaseInternalApi cs;
    private final TradeInternalApi trade;

    AftersaleFlow(
            AftersaleSupport s,
            AftersaleStore store,
            OrderFactsService facts,
            RefundFlow refund,
            TimeoutConfigs timeouts,
            FulfillmentApi fulfillment,
            StockApi stock,
            PromotionCalcApi promotion,
            CsCaseInternalApi cs,
            TradeInternalApi trade) {
        this.s = s;
        this.store = store;
        this.facts = facts;
        this.refund = refund;
        this.timeouts = timeouts;
        this.fulfillment = fulfillment;
        this.stock = stock;
        this.promotion = promotion;
        this.cs = cs;
        this.trade = trade;
    }

    // ================================================================ 建单

    record LineSpec(long itemId, Quantity quantity, Money amount) {}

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
            throw new BizException(AftersaleError.AFTERSALE_QUANTITY_EXCEEDED, "no items");
        }
        Map<Long, ItemRow> items = new LinkedHashMap<>();
        for (LineSpec l : spec.lines()) {
            if (items.containsKey(l.itemId())) {
                throw new BizException(AftersaleError.AFTERSALE_QUANTITY_EXCEEDED, "duplicate item " + l.itemId());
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
                items.put(gi.itemId(), itemRow(no, ctx, new LineSpec(gi.itemId(), q, Money.zero()), spec.type()));
                if (!unshipped) {
                    gifts.add(giftRow(no, gi, g, q, choice(spec, gi.itemId())));
                }
            }
        }
        for (ItemRow it : items.values()) {
            if (unshipped || spec.restockAtWarehouse() != null) {
                it.restock = true;
                it.restockCondition = "RESELLABLE";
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
                addEvidence(o.aftersaleNo, logId, spec.actor(), key);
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

        OrderRow o = new OrderRow();
        o.id = s.id();
        o.aftersaleNo = no;
        o.orderNo = ctx.order().orderNo();
        o.parentOrderNo = ctx.order().parentOrderNo();
        o.payNo = ctx.order().payNo() != null
                ? ctx.order().payNo()
                : ctx.refundable().payNo();
        o.userId = ctx.order().userId();
        o.sellerId = ctx.order().sellerId();
        o.initiator = spec.initiator().name();
        o.systemTrigger = spec.trigger() == null ? null : spec.trigger().name();
        o.type = spec.type().name();
        o.fulfillmentType =
                ctx.order().fulfillmentType() == null ? "PHYSICAL" : ctx.order().fulfillmentType();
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
        o.currency = "USD";
        o.interveneStatus = "NONE";
        o.disputeHold = ctx.order().disputeHold();
        o.refundOnScan = false;
        o.reshipWithReturn = false;
        o.resubmitCount = 0;
        o.caseNo = spec.caseNo();
        o.returnWarehouseId = spec.restockAtWarehouse();
        Instant now = s.now();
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
                addEvidence(no, logId, spec.actor(), key);
            }
        }
        Agg a = store.get(no);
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
                Money.usd(o.applyAmount),
                a.itemIds(),
                null));
        s.publisher.publishEvent(store.statusChanged(a, null, null));
        return a;
    }

    void addEvidence(String no, Long logId, Actor actor, String key) {
        if (key == null || key.isBlank()) {
            return;
        }
        EvidenceRow e = new EvidenceRow();
        e.id = s.id();
        e.aftersaleNo = no;
        e.logId = logId;
        e.uploaderType = actor.type().name();
        e.fileKey = AftersaleStore.truncate(key, 255);
        e.mimeType = key.endsWith(".mp4") ? "video/mp4" : key.endsWith(".png") ? "image/png" : "image/jpeg";
        e.createdAt = s.nowUtc();
        store.misc.insertEvidence(e);
    }

    private ItemRow itemRow(String no, OrderContext ctx, LineSpec l, AftersaleType type) {
        ItemForAftersale it = ctx.item(l.itemId());
        LineFacts lf = ctx.line(l.itemId());
        Quantity q = l.quantity() == null ? lf.remainingQty() : l.quantity();
        if (q.isNegative() || (q.isZero() && type != AftersaleType.REFUND_ONLY_SHIPPED)) {
            throw new BizException(AftersaleError.AFTERSALE_QUANTITY_EXCEEDED, "item " + l.itemId());
        }
        Money amount = l.amount() != null ? l.amount() : RefundMath.quantityCap(lf, q);
        if (it.itemType() == ItemType.GIFT) {
            amount = Money.zero();
        }
        String v = RefundMath.lineViolation(lf, q, amount);
        if (RefundMath.QUANTITY_EXCEEDED.equals(v)) {
            throw new BizException(AftersaleError.AFTERSALE_QUANTITY_EXCEEDED, "item " + l.itemId());
        }
        if (v != null) {
            throw new BizException(AftersaleError.AFTERSALE_AMOUNT_EXCEEDED, "item " + l.itemId() + " " + v);
        }
        ItemRow r = new ItemRow();
        r.id = s.id();
        r.aftersaleNo = no;
        r.itemId = it.itemId();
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
        r.restock = false;
        r.restocked = false;
        r.currency = "USD";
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
                            i.giftValue() == null ? Money.zero() : i.giftValue()));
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
            throw new BizException(AftersaleError.AFTERSALE_GIFT_CHOICE_REQUIRED, "gift " + giftItemId);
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
        r.currency = "USD";
        r.createdAt = s.nowUtc();
        r.updatedAt = r.createdAt;
        return r;
    }

    // ================================================================ 同意与路由

    /**
     * 同意（政策内由系统自动同意，政策外由客服）：可按行改金额（不超过按件上限与行可退余额）、追加退运费（取子单运费锁）；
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
        for (ItemRow it : a.items) {
            Money amount = approved != null && approved.containsKey(it.itemId)
                    ? approved.get(it.itemId)
                    : Money.usd(it.applyAmount);
            String v = RefundMath.lineViolation(ctx.line(it.itemId), AftersaleSupport.qty(it.quantity), amount);
            if (v != null) {
                throw new BizException(AftersaleError.AFTERSALE_AMOUNT_EXCEEDED, "item " + it.itemId + " " + v);
            }
            it.approvedAmount = amount.amount();
            it.updatedAt = s.nowUtc();
            store.lines.updateItem(it);
        }
        Money f = freight == null ? Money.zero() : freight;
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
        BigDecimal sum = BigDecimal.ZERO;
        for (ItemRow it : a.items) {
            sum = sum.add(it.approvedAmount);
        }
        o.approvedAmount = sum;
        AftersaleType type = AftersaleType.valueOf(o.type);
        switch (type) {
            case RETURN_REFUND -> {
                if (method == ReturnMethod.RETURNLESS) {
                    o.returnMethod = ReturnMethod.RETURNLESS.name();
                    keepAllGifts(a);
                    refund.start(a, actor, AftersaleAction.APPROVE, content);
                } else {
                    setupReturn(a, method == null ? ReturnMethod.PREPAID_LABEL : method, warehouseId, chargeLabel, ctx);
                    moveToWaitReturn(a, actor, content);
                }
            }
            case REFUND_ONLY_SHIPPED -> {
                keepAllGifts(a);
                refund.start(a, actor, AftersaleAction.APPROVE, content);
            }
            case RESHIP -> {
                if (reshipWithReturn) {
                    o.reshipWithReturn = true;
                    setupReturn(a, ReturnMethod.PREPAID_LABEL, warehouseId, false, ctx);
                    moveToWaitReturn(a, actor, content);
                } else {
                    keepAllGifts(a);
                    store.move(
                            a, AftersaleStatus.RESHIPPING, null, null, actor, AftersaleAction.RESHIP_APPROVED, content);
                    scheduleReship(o.aftersaleNo);
                }
            }
            case REFUND_ONLY_UNSHIPPED -> throw new BizException(AftersaleError.AFTERSALE_STATE_INVALID);
        }
    }

    private void moveToWaitReturn(Agg a, Actor actor, String content) {
        Instant deadline =
                timeouts.deadline(a.o.type, AftersaleStatus.WAIT_BUYER_RETURN.name(), TimeoutRules.ANY, s.now());
        store.move(a, AftersaleStatus.WAIT_BUYER_RETURN, null, deadline, actor, AftersaleAction.APPROVE, content);
        if (a.shipment != null) {
            a.shipment.shipBy = AftersaleSupport.utc(deadline);
            a.shipment.updatedAt = s.nowUtc();
            store.misc.updateShipment(a.shipment);
            a.shipment.version++;
        }
        ReturnMethod m = a.o.returnMethod == null ? null : ReturnMethod.valueOf(a.o.returnMethod);
        if (m == ReturnMethod.PREPAID_LABEL || m == ReturnMethod.QR_CODE) {
            String no = a.no();
            s.afterCommit("return label " + no, () -> ensureLabel(no));
        }
    }

    /** 买家不寄回任何东西时（仅退款、免退货），须退赠品按保留并扣款处理。 */
    private void keepAllGifts(Agg a) {
        for (GiftRow g : a.gifts) {
            if (GiftResult.PENDING.name().equals(g.result)
                    && GiftHandling.RETURN.name().equals(g.handling)) {
                g.handling = GiftHandling.KEEP_DEDUCT.name();
                store.lines.updateGift(g.id, g.handling, g.result, s.nowUtc());
            }
        }
    }

    /** 退货仓：按原发货仓（一期无单独退货规则，变更 #87）；写地址快照（仓编码、邮编、州）与退货物流行。 */
    private void setupReturn(Agg a, ReturnMethod method, Long warehouseId, boolean chargeLabel, OrderContext ctx) {
        OrderRow o = a.o;
        Long wid = warehouseId;
        Map<String, Object> address = new LinkedHashMap<>();
        for (AllocationView v : stock.getAllocations(o.orderNo)) {
            if (wid == null || wid == v.warehouse().id()) {
                wid = v.warehouse().id();
                address.put("warehouseId", v.warehouse().id());
                address.put("code", v.warehouse().code());
                address.put("postalCode", v.warehouse().postalCode());
                address.put("state", v.warehouse().state());
                break;
            }
        }
        if (wid == null) {
            throw new BizException(AftersaleError.AFTERSALE_NOT_ELIGIBLE, "no return warehouse");
        }
        o.returnMethod = method.name();
        o.returnWarehouseId = wid;
        o.returnAddressSnapshot = address.isEmpty() ? null : AftersaleSupport.json(address);
        ReturnShipmentRow r = store.misc.shipment(o.aftersaleNo);
        if (r == null) {
            r = new ReturnShipmentRow();
            r.id = s.id();
            r.aftersaleNo = o.aftersaleNo;
            r.method = method.name();
            r.chargeBuyer = chargeLabel;
            r.currency = "USD";
            r.createdAt = s.nowUtc();
            r.updatedAt = r.createdAt;
            store.misc.insertShipment(r);
            r.version = 0;
            r.labelVoided = false;
        }
        a.shipment = r;
    }

    /** 生成预付面单（幂等：已有面单直接返回）；面单费按责任计入从退款扣除的面单费或卖家承担运费。独立事务。 */
    ReturnShipmentRow ensureLabel(String no) {
        return s.txNew(st -> {
            Agg a = store.lock(no);
            ReturnShipmentRow r = a.shipment;
            if (r == null || r.labelUrl != null || Boolean.TRUE.equals(r.labelVoided)) {
                return r;
            }
            ReturnMethod m = ReturnMethod.valueOf(r.method);
            boolean waiting = a.status() == AftersaleStatus.WAIT_BUYER_RETURN;
            if (!waiting || (m != ReturnMethod.PREPAID_LABEL && m != ReturnMethod.QR_CODE)) {
                return r;
            }
            List<ReturnLineDto> lines = a.items.stream()
                    .filter(i -> i.quantity.signum() > 0)
                    .map(i -> new ReturnLineDto(i.itemId, new Quantity(i.quantity)))
                    .toList();
            boolean charge = Boolean.TRUE.equals(r.chargeBuyer);
            ReturnLabelView v = fulfillment.createReturnLabel(
                    new CreateReturnLabelCommand(no, a.o.orderNo, a.o.returnWarehouseId, lines, charge));
            r.packageNo = v.packageNo();
            r.carrierCode = v.carrierCode();
            r.trackingNo = v.trackingNo();
            r.labelUrl = v.labelUrl();
            r.qrCodeUrl = v.qrCodeUrl();
            r.labelFee = v.fee() == null ? BigDecimal.ZERO : v.fee().amount();
            r.labelExpiresAt = AftersaleSupport.utc(v.expiresAt());
            r.updatedAt = s.nowUtc();
            store.misc.updateShipment(r);
            r.version++;
            if (charge) {
                a.o.returnLabelFee = r.labelFee;
            } else {
                a.o.sellerBorneFreight = AftersaleSupport.moneyOrZero(a.o.sellerBorneFreight)
                        .plus(Money.usd(r.labelFee))
                        .amount();
            }
            store.save(a.o);
            return r;
        });
    }

    // ================================================================ 拦截（未发货仅退款）

    /** 一行拦截结果（同步返回与 InterceptResult 事件共用）。 */
    record InterceptOutcome(long itemId, Quantity intercepted, boolean success, String reason) {}

    /** 暂停自动打单并按行拦截；自营仓同步出结果，3PL 等 InterceptResult 事件。 */
    void intercept(Agg a) {
        OrderRow o = a.o;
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
                        ? Money.zero()
                        : RefundMath.quantityCap(lf, x.intercepted());
                it.maxRefundable = cap.amount();
                it.applyAmount = cap.amount();
                it.updatedAt = s.nowUtc();
                store.lines.updateItem(it);
            }
            it.approvedAmount = it.applyAmount;
            store.lines.updateItem(it);
        }
        a.items = store.lines.items(o.aftersaleNo);
        boolean systemCase = o.systemTrigger != null
                && !SystemTrigger.BUYER_CANCEL_IN_COOLING.name().equals(o.systemTrigger)
                && !SystemTrigger.BUYER_CANCEL_REQUEST.name().equals(o.systemTrigger);
        if (a.items.isEmpty()) {
            close(
                    a,
                    "INTERCEPT_FAILED",
                    Actor.SYSTEM,
                    AftersaleAction.INTERCEPT_FAILED,
                    "Items already shipped: " + failed);
            if (systemCase || "SELLER".equals(o.initiator)) {
                openCase(a, "INTERCEPT_FAILED", "Intercept failed, items already shipped", Priority.P2);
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
                openCase(a, "INTERCEPT_FAILED", "Partially intercepted, some items already shipped", Priority.P2);
            }
        }
        BigDecimal sum = BigDecimal.ZERO;
        for (ItemRow it : a.items) {
            sum = sum.add(it.applyAmount);
        }
        o.applyAmount = sum;
        if (coversWholeOrder(ctx, a.items)) {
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

    // ================================================================ 退货

    /** 买家自寄：填写运单（运费自理）→ 退货在途；作废未使用的预付面单；订阅轨迹。 */
    void submitReturn(Agg a, String carrierCode, String trackingNo, Actor actor) {
        AftersaleTransitions.require(a.status(), AftersaleStatus.WAIT_BUYER_RETURN);
        if (trackingNo == null || trackingNo.isBlank() || carrierCode == null || carrierCode.isBlank()) {
            throw new BizException(AftersaleError.AFTERSALE_TRACKING_INVALID);
        }
        ReturnShipmentRow used = store.misc.shipmentByTracking(carrierCode, trackingNo);
        if (used != null && !used.aftersaleNo.equals(a.no())) {
            throw new BizException(AftersaleError.AFTERSALE_TRACKING_INVALID);
        }
        ReturnShipmentRow r = a.shipment;
        if (r == null) {
            throw new BizException(AftersaleError.AFTERSALE_STATE_INVALID);
        }
        boolean hadLabel = r.labelUrl != null && !Boolean.TRUE.equals(r.labelVoided);
        if (hadLabel) {
            fulfillment.voidReturnLabel(a.no());
            r.labelVoided = true;
            if (Boolean.TRUE.equals(r.chargeBuyer)) {
                a.o.returnLabelFee = BigDecimal.ZERO;
            }
        }
        Instant now = s.now();
        r.method = ReturnMethod.BUYER_SELF.name();
        r.carrierCode = carrierCode.trim();
        r.trackingNo = trackingNo.trim();
        r.shippedAt = AftersaleSupport.utc(now);
        Instant inTransit = timeouts.deadline(a.o.type, AftersaleStatus.WAIT_SELLER_RECEIVE.name(), "IN_TRANSIT", now);
        r.inTransitDeadlineAt = AftersaleSupport.utc(inTransit);
        r.updatedAt = s.nowUtc();
        store.misc.updateShipment(r);
        r.version++;
        a.o.returnMethod = ReturnMethod.BUYER_SELF.name();
        store.move(
                a,
                AftersaleStatus.WAIT_SELLER_RECEIVE,
                "IN_TRANSIT",
                inTransit,
                actor,
                AftersaleAction.SUBMIT_RETURN,
                r.carrierCode + " " + r.trackingNo);
        String no = a.no();
        String carrier = r.carrierCode;
        String tracking = r.trackingNo;
        s.afterCommit(
                "track return " + no, () -> fulfillment.trackReturn(new TrackReturnCommand(no, carrier, tracking)));
    }

    /**
     * 退货首扫（ReturnShipmentScanned）：待买家退货 → 退货在途；命中首扫即退（风险低、非滥用、无风控标记、金额不超过阈值）立即退款，到仓后补验收。
     *
     * @param fastRefund 由调用方按买家风险预判
     */
    void onReturnScanned(Agg a, Instant scannedAt, boolean fastRefund) {
        ReturnShipmentRow r = a.shipment;
        if (r == null) {
            return;
        }
        if (r.shippedAt == null) {
            r.shippedAt = AftersaleSupport.utc(scannedAt);
        }
        if (a.status() == AftersaleStatus.WAIT_BUYER_RETURN) {
            Instant inTransit =
                    timeouts.deadline(a.o.type, AftersaleStatus.WAIT_SELLER_RECEIVE.name(), "IN_TRANSIT", scannedAt);
            r.inTransitDeadlineAt = AftersaleSupport.utc(inTransit);
            r.updatedAt = s.nowUtc();
            store.misc.updateShipment(r);
            r.version++;
            store.move(
                    a,
                    AftersaleStatus.WAIT_SELLER_RECEIVE,
                    "IN_TRANSIT",
                    inTransit,
                    Actor.SYSTEM,
                    AftersaleAction.RETURN_SCANNED,
                    r.carrierCode + " " + r.trackingNo);
        } else if (a.status() == AftersaleStatus.WAIT_SELLER_RECEIVE) {
            r.updatedAt = s.nowUtc();
            store.misc.updateShipment(r);
            r.version++;
        } else {
            store.warnIllegal("ReturnShipmentScanned", a);
            return;
        }
        if (fastRefund && AftersaleType.RETURN_REFUND.name().equals(a.o.type) && a.o.riskFlag == null) {
            a.o.refundOnScan = true;
            refund.start(a, Actor.SYSTEM, AftersaleAction.RETURN_SCANNED, "Refund on first carrier scan");
        }
    }

    /** 退货签收（ReturnShipmentSigned）：记签收与邮编，节点改为“待验收”（3 个工作日自动验收）；有风控标记时关闭自动验收。 */
    void onReturnSigned(Agg a, Instant signedAt, String signedZip, String riskFlag) {
        ReturnShipmentRow r = a.shipment;
        if (r == null) {
            return;
        }
        r.signedAt = AftersaleSupport.utc(signedAt);
        r.signedZip = signedZip;
        if (r.shippedAt == null) {
            r.shippedAt = r.signedAt;
        }
        r.updatedAt = s.nowUtc();
        store.misc.updateShipment(r);
        r.version++;
        if (riskFlag != null) {
            a.o.riskFlag = riskFlag;
        }
        if (a.status() == AftersaleStatus.WAIT_BUYER_RETURN) {
            Instant d = timeouts.deadline(
                    a.o.type, AftersaleStatus.WAIT_SELLER_RECEIVE.name(), TimeoutRules.RECEIVED, signedAt);
            store.move(
                    a,
                    AftersaleStatus.WAIT_SELLER_RECEIVE,
                    TimeoutRules.RECEIVED,
                    d,
                    Actor.SYSTEM,
                    AftersaleAction.RETURN_SIGNED,
                    signedZip);
        } else if (a.status() == AftersaleStatus.WAIT_SELLER_RECEIVE) {
            Instant d = timeouts.deadline(
                    a.o.type, AftersaleStatus.WAIT_SELLER_RECEIVE.name(), TimeoutRules.RECEIVED, signedAt);
            store.touchNode(a, TimeoutRules.RECEIVED, d);
            store.log(a.no(), Actor.SYSTEM, AftersaleAction.RETURN_SIGNED, null, null, signedZip, null, true);
        } else {
            store.save(a.o);
            store.log(a.no(), Actor.SYSTEM, AftersaleAction.RETURN_SIGNED, null, null, signedZip, null, true);
        }
        if (riskFlag != null) {
            store.log(a.no(), Actor.SYSTEM, AftersaleAction.RISK_FLAGGED, null, null, riskFlag, null, false);
        }
    }

    /** 验收参数。 */
    record InspectInput(
            InspectResult result,
            String remark,
            List<String> evidenceKeys,
            List<Long> restockItemIds,
            Map<Long, Boolean> giftReturned,
            Map<Long, Money> inspectedAmounts,
            Actor actor) {}

    /**
     * 到仓验收：MISMATCH → 已拒绝并转客服（首扫已退的由客服追回）；其余按行调低金额、确认赠品是否退回、标记回补（可售 / 残次）后退款，
     * 补发单回补原件后进入补发中。首扫即退的单在退款中或已退款时补验收，只记录结果与回补。
     */
    void inspect(Agg a, InspectInput in) {
        OrderRow o = a.o;
        ReturnShipmentRow r = a.shipment;
        boolean waiting = a.status() == AftersaleStatus.WAIT_SELLER_RECEIVE;
        boolean postRefund = Boolean.TRUE.equals(o.refundOnScan)
                && (a.status() == AftersaleStatus.REFUNDING || a.status() == AftersaleStatus.REFUNDED)
                && r != null
                && r.inspectResult == null;
        if (!waiting && !postRefund) {
            throw new BizException(AftersaleError.AFTERSALE_STATE_INVALID);
        }
        if (in.result() == null) {
            throw new BizException(AftersaleError.AFTERSALE_STATE_INVALID, "result required");
        }
        if (r == null) {
            r = new ReturnShipmentRow();
            r.id = s.id();
            r.aftersaleNo = o.aftersaleNo;
            r.method = o.returnMethod == null ? ReturnMethod.BUYER_SELF.name() : o.returnMethod;
            r.currency = "USD";
            r.chargeBuyer = false;
            r.createdAt = s.nowUtc();
            r.updatedAt = r.createdAt;
            store.misc.insertShipment(r);
            r.version = 0;
            r.labelVoided = false;
            a.shipment = r;
        }
        r.inspectResult = in.result().name();
        r.inspectRemark = in.remark() == null ? null : AftersaleStore.truncate(in.remark(), 1000);
        r.inspectorId = in.actor().id();
        r.inspectedAt = s.nowUtc();
        if (r.signedAt == null) {
            r.signedAt = r.inspectedAt;
        }
        r.updatedAt = s.nowUtc();
        store.misc.updateShipment(r);
        r.version++;
        long logId = store.logId(
                o.aftersaleNo,
                in.actor(),
                AftersaleAction.INSPECT,
                in.result() + (in.remark() == null ? "" : ": " + in.remark()),
                null,
                true);
        if (in.evidenceKeys() != null) {
            for (String k : in.evidenceKeys()) {
                addEvidence(o.aftersaleNo, logId, in.actor(), k);
            }
        }

        if (in.result() == InspectResult.MISMATCH) {
            if (waiting) {
                Instant d = timeouts.deadline(o.type, AftersaleStatus.REJECTED.name(), TimeoutRules.ANY, s.now());
                store.move(
                        a,
                        AftersaleStatus.REJECTED,
                        null,
                        d,
                        in.actor(),
                        AftersaleAction.REJECT,
                        "Returned item doesn't match",
                        InspectResult.MISMATCH.name());
            } else {
                s.publisher.publishEvent(store.statusChanged(a, o.status, InspectResult.MISMATCH.name()));
            }
            openCase(
                    a,
                    "AFTERSALE_TRANSFER",
                    postRefund ? "Mismatch after refund, recover funds" : "Return mismatch",
                    postRefund ? Priority.P1 : Priority.P2);
            return;
        }

        // 赠品
        for (GiftRow g : a.gifts) {
            if (!GiftResult.PENDING.name().equals(g.result)) {
                continue;
            }
            boolean returned = GiftHandling.RETURN.name().equals(g.handling)
                    && in.giftReturned() != null
                    && Boolean.TRUE.equals(in.giftReturned().get(g.giftItemId));
            if (postRefund) {
                // 已退款：不能再扣，只记结果
                g.result = returned ? GiftResult.RETURNED.name() : GiftResult.DEDUCTED.name();
            } else if (returned) {
                g.result = GiftResult.RETURNED.name();
            } else {
                g.handling = GiftHandling.KEEP_DEDUCT.name();
            }
            store.lines.updateGift(g.id, g.handling, g.result, s.nowUtc());
            if (!returned) {
                store.log(
                        o.aftersaleNo,
                        in.actor(),
                        AftersaleAction.GIFT_DEDUCTED,
                        null,
                        null,
                        "Gift " + g.giftItemId + " not returned",
                        Money.usd(g.deductValue),
                        true);
            }
        }
        // 回补标记与调低金额
        Set<Long> resellable = in.restockItemIds() == null ? null : new HashSet<>(in.restockItemIds());
        for (ItemRow it : a.items) {
            boolean giftKept = false;
            for (GiftRow g : a.gifts) {
                if (g.giftItemId.equals(it.itemId)
                        && !GiftHandling.RETURN.name().equals(g.handling)) {
                    giftKept = true;
                }
            }
            if (giftKept) {
                continue;
            }
            boolean sellable =
                    resellable != null ? resellable.contains(it.itemId) : in.result() == InspectResult.RESELLABLE;
            it.restock = true;
            it.restockCondition = sellable ? "RESELLABLE" : "DEFECTIVE";
            Money lowered =
                    in.inspectedAmounts() == null ? null : in.inspectedAmounts().get(it.itemId);
            if (lowered != null && !postRefund) {
                Money approved = Money.usd(it.approvedAmount != null ? it.approvedAmount : it.applyAmount);
                if (lowered.isNegative() || lowered.greaterThan(approved)) {
                    throw new BizException(AftersaleError.AFTERSALE_AMOUNT_EXCEEDED, "item " + it.itemId);
                }
                it.inspectedAmount = lowered.amount();
            }
            it.updatedAt = s.nowUtc();
            store.lines.updateItem(it);
        }
        if (postRefund) {
            if (a.status() == AftersaleStatus.REFUNDED) {
                refund.restock(a);
            }
            return;
        }
        if (AftersaleType.RESHIP.name().equals(o.type)) {
            refund.restock(a);
            store.move(
                    a,
                    AftersaleStatus.RESHIPPING,
                    null,
                    null,
                    in.actor(),
                    AftersaleAction.RESHIP_APPROVED,
                    null,
                    in.result().name());
            scheduleReship(o.aftersaleNo);
            return;
        }
        refund.start(a, in.actor(), AftersaleAction.INSPECT, in.result().name());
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
                    null));
            a.o.reshipDeliveryNo = v.deliveryNos() == null || v.deliveryNos().isEmpty()
                    ? null
                    : v.deliveryNos().get(0);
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
                    : Money.zero();
            it.applyAmount = cap.amount();
            it.approvedAmount = cap.amount();
            it.maxRefundable = cap.amount();
            it.updatedAt = s.nowUtc();
            store.lines.updateItem(it);
        }
        keepAllGifts(a);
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
                o.responsibility));
    }

    // ================================================================ 关闭与转客服

    /** 关闭：释放行锁、运费锁、自动完成暂停与发货单暂停，作废未使用的退货面单，发 AftersaleClosed。 */
    void close(Agg a, String reason, Actor actor, AftersaleAction action, String content) {
        OrderRow o = a.o;
        o.closeReason = reason;
        store.move(a, AftersaleStatus.CLOSED, null, null, actor, action, content);
        refund.releaseAll(a);
        ReturnShipmentRow r = a.shipment;
        if (r != null && r.labelUrl != null && r.shippedAt == null && !Boolean.TRUE.equals(r.labelVoided)) {
            fulfillment.voidReturnLabel(o.aftersaleNo);
            r.labelVoided = true;
            r.updatedAt = s.nowUtc();
            store.misc.updateShipment(r);
            r.version++;
        }
        s.publisher.publishEvent(new AftersaleClosed(
                DomainEvent.newEventId(), o.aftersaleNo, s.now(), o.aftersaleNo, o.orderNo, o.userId, reason));
    }

    /** 转客服（幂等：来源类型 + 售后单号）；售后单状态不变，工单号写入售后单与时间线。 */
    String openCase(Agg a, String sourceType, String subject, Priority priority) {
        OrderRow o = a.o;
        String caseNo = cs.openSystemCase(new OpenSystemCaseCommand(
                sourceType, o.aftersaleNo, o.orderNo, o.aftersaleNo, o.userId, o.sellerId, subject, priority));
        if (caseNo != null && !caseNo.equals(o.caseNo)) {
            o.caseNo = caseNo;
            store.save(o);
        }
        store.log(
                o.aftersaleNo,
                Actor.SYSTEM,
                AftersaleAction.TRANSFERRED_TO_CS,
                null,
                null,
                sourceType + " " + caseNo,
                null,
                false);
        log.info("aftersale {} transferred to cs: {} {}", o.aftersaleNo, sourceType, caseNo);
        return caseNo;
    }
}
