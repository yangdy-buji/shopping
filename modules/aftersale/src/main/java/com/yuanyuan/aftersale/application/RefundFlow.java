package com.yuanyuan.aftersale.application;

import com.yuanyuan.aftersale.api.AftersaleAction;
import com.yuanyuan.aftersale.api.AftersaleError;
import com.yuanyuan.aftersale.api.AftersaleRefundStatus;
import com.yuanyuan.aftersale.api.AftersaleStatus;
import com.yuanyuan.aftersale.api.AftersaleType;
import com.yuanyuan.aftersale.api.GiftHandling;
import com.yuanyuan.aftersale.api.GiftResult;
import com.yuanyuan.aftersale.application.AftersaleStore.Actor;
import com.yuanyuan.aftersale.application.AftersaleStore.Agg;
import com.yuanyuan.aftersale.application.OrderFactsService.OrderContext;
import com.yuanyuan.aftersale.domain.RefundMath;
import com.yuanyuan.aftersale.domain.RefundMath.LineRequest;
import com.yuanyuan.aftersale.domain.RefundMath.LineResult;
import com.yuanyuan.aftersale.domain.RefundMath.Preview;
import com.yuanyuan.aftersale.domain.RestockCondition;
import com.yuanyuan.aftersale.infrastructure.AftersaleRows.GiftRow;
import com.yuanyuan.aftersale.infrastructure.AftersaleRows.ItemRow;
import com.yuanyuan.aftersale.infrastructure.AftersaleRows.OrderRow;
import com.yuanyuan.aftersale.infrastructure.AftersaleRows.SplitRow;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.events.aftersale.AftersaleRefunded;
import com.yuanyuan.events.aftersale.GiftOutcome;
import com.yuanyuan.events.aftersale.RefundSplitBrief;
import com.yuanyuan.events.aftersale.RefundedItem;
import com.yuanyuan.fulfillment.api.FulfillmentApi;
import com.yuanyuan.inventory.api.StockApi;
import com.yuanyuan.inventory.api.StockApi.AllocationView;
import com.yuanyuan.payment.api.PaymentApi;
import com.yuanyuan.payment.api.PaymentApi.RefundRequestCommand;
import com.yuanyuan.payment.api.PaymentApi.RefundView;
import com.yuanyuan.payment.api.PaymentError;
import com.yuanyuan.payment.api.RefundBizType;
import com.yuanyuan.pricing.core.ComponentAmount;
import com.yuanyuan.trade.api.AutoCompleteHoldReason;
import com.yuanyuan.trade.api.OrderTagApi;
import com.yuanyuan.trade.api.TradeInternalApi;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 退款执行（设计“退款金额计算”“执行”、专题“交易状态机与钱货一致性”§2 先锁货再退钱）：
 * 进入退款中时按四层上限复核并生成拆分（RefundCalculator.split），事务提交后以售后单号为幂等键调支付退款；
 * RefundSucceeded → REFUNDED、按仓回补库存、释放行锁与运费锁、恢复自动完成、发 AftersaleRefunded；RefundFailed → 保持退款中并进入“退款失败”队列。
 *
 * <p>人工重试与卡单补偿在 {@link RefundRetries}（iteration-5 #892）。
 */
@Component
class RefundFlow {

    private static final Logger log = LoggerFactory.getLogger(RefundFlow.class);

    private final ServiceWorkOrders services;
    private final NotReceivedFreight notReceivedFreight;

    private final AftersaleSupport s;
    private final AftersaleStore store;
    private final OrderFactsService facts;
    private final PaymentApi payment;
    private final StockApi stock;
    private final TradeInternalApi trade;
    private final FulfillmentApi fulfillment;
    private final OrderTagApi orderTags;

    RefundFlow(
            AftersaleSupport s,
            AftersaleStore store,
            OrderFactsService facts,
            PaymentApi payment,
            StockApi stock,
            TradeInternalApi trade,
            FulfillmentApi fulfillment,
            ServiceWorkOrders services,
            NotReceivedFreight notReceivedFreight,
            OrderTagApi orderTags) {
        this.orderTags = orderTags;
        this.notReceivedFreight = notReceivedFreight;
        this.services = services;
        this.s = s;
        this.store = store;
        this.facts = facts;
        this.payment = payment;
        this.stock = stock;
        this.trade = trade;
        this.fulfillment = fulfillment;
    }

    /**
     * 试算（只读）：候选同意金额与退运费按四层上限与拆分计算。freight 为 null 时取同意时的默认值（与执行同一判定：
     * 待审核的未收到货 / 丢件仅退款按规则退运费，其余取已写入的退运费，E27）。
     */
    Preview preview(Agg a, Map<Long, Money> approved, Money freight) {
        OrderContext ctx = facts.load(a.o.orderNo, a.no(), true);
        Money f = freight != null ? freight : notReceivedFreight.previewDefault(a, ctx);
        return RefundMath.preview(requests(a, ctx, approved), f, labelFee(a.o), projectedGiftDeduction(a), ctx.facts());
    }

    private List<LineRequest> requests(Agg a, OrderContext ctx, Map<Long, Money> approved) {
        List<LineRequest> reqs = new ArrayList<>();
        for (ItemRow it : a.items) {
            Money amount = approved != null && approved.containsKey(it.itemId)
                    ? approved.get(it.itemId)
                    : Money.of(it.effectiveAmount(), SiteContext.currency());
            reqs.add(new LineRequest(ctx.line(it.itemId), AftersaleSupport.qty(it.quantity), amount));
        }
        return reqs;
    }

    private static Money labelFee(OrderRow o) {
        return AftersaleSupport.moneyOrZero(o.returnLabelFee);
    }

    /** 赠品扣减：已扣减的，加上保留并扣款（尚未结算）的。 */
    private static Money projectedGiftDeduction(Agg a) {
        Money sum = Money.zero(SiteContext.currency());
        for (GiftRow g : a.gifts) {
            if (GiftResult.DEDUCTED.name().equals(g.result)
                    || (GiftResult.PENDING.name().equals(g.result)
                            && GiftHandling.KEEP_DEDUCT.name().equals(g.handling))) {
                sum = sum.plus(Money.of(g.deductValue, SiteContext.currency()));
            }
        }
        return sum;
    }

    /**
     * 进入退款中（须在事务内）：赠品“保留并扣款”结算为 DEDUCTED → 四层上限复核 → 写拆分与总额 → 迁移 → 提交后调支付。
     * 退款总额为 0（如赠品扣减抵满）时不经支付直接退款成功。
     */
    void start(Agg a, Actor actor, AftersaleAction action, String content) {
        start(a, actor, action, content, null);
    }

    /** @param mergeIntoLogId 引起退款的操作已写的日志行（验收），迁移并入这一行，不重复显示 */
    void start(Agg a, Actor actor, AftersaleAction action, String content, Long mergeIntoLogId) {
        OrderRow o = a.o;
        if (Boolean.TRUE.equals(o.disputeHold)) {
            throw new BizException(AftersaleError.AFTERSALE_DISPUTE_HOLD);
        }
        for (GiftRow g : a.gifts) {
            if (GiftResult.PENDING.name().equals(g.result)
                    && GiftHandling.KEEP_DEDUCT.name().equals(g.handling)) {
                g.result = GiftResult.DEDUCTED.name();
                store.lines.updateGift(g.id, g.handling, g.result, s.nowUtc());
                for (ItemRow it : a.items) {
                    if (it.itemId.equals(g.giftItemId)) {
                        it.quantity = BigDecimal.ZERO; // 赠品未退回：不计入该行已退件数，也不回补
                        it.restock = false;
                        it.updatedAt = s.nowUtc();
                        store.lines.updateItem(it);
                    }
                }
            }
        }
        Money giftDeduction = Money.zero(SiteContext.currency());
        for (GiftRow g : a.gifts) {
            if (GiftResult.DEDUCTED.name().equals(g.result)) {
                giftDeduction = giftDeduction.plus(Money.of(g.deductValue, SiteContext.currency()));
            }
        }
        OrderContext ctx = facts.load(o.orderNo, o.aftersaleNo, true);
        Money freight = AftersaleSupport.moneyOrZero(o.refundFreightAmount);
        Preview p = RefundMath.preview(requests(a, ctx, null), freight, labelFee(o), giftDeduction, ctx.facts());
        if (!p.valid()) {
            List<String> v = new ArrayList<>(p.orderViolations());
            p.lines().stream().filter(l -> l.violation() != null).forEach(l -> v.add(l.itemId() + ":" + l.violation()));
            throw new BizException(
                    AftersaleError.AFTERSALE_AMOUNT_EXCEEDED,
                    AftersaleError.AFTERSALE_AMOUNT_EXCEEDED.defaultMessage(),
                    Map.of("violations", v));
        }
        store.lines.deleteSplits(o.aftersaleNo);
        for (LineResult l : p.lines()) {
            for (ComponentAmount c : l.splits()) {
                insertSplit(o.aftersaleNo, l.itemId(), c);
            }
        }
        for (ComponentAmount c : p.freightSplits()) {
            insertSplit(o.aftersaleNo, 0L, c);
        }
        o.approvedAmount = p.approvedTotal().amount();
        o.giftDeductionAmount = giftDeduction.amount();
        o.refundTotal = p.refundTotal().amount();
        o.refundStatus = null;
        store.move(a, AftersaleStatus.REFUNDING, null, null, actor, action, content, null, mergeIntoLogId);
        store.log(
                o.aftersaleNo,
                actor,
                AftersaleAction.REFUND_REQUESTED,
                null,
                null,
                "Refund " + p.refundTotal().toPlainString(),
                p.refundTotal(),
                true);
        if (p.refundTotal().isZero()) {
            complete(a, false);
        } else {
            String no = o.aftersaleNo;
            s.afterCommit("dispatch refund " + no, () -> dispatch(no));
        }
    }

    private void insertSplit(String no, long itemId, ComponentAmount c) {
        SplitRow r = new SplitRow();
        r.id = s.id();
        r.aftersaleNo = no;
        r.itemId = itemId;
        r.component = c.component().name();
        r.sourceId = c.sourceId() == null ? "" : c.sourceId();
        r.bearer = c.bearer();
        r.purpose = c.purpose();
        r.amount = c.amount().amount();
        r.currency = c.amount().currency().getCurrencyCode();
        r.createdAt = s.nowUtc();
        store.lines.insertSplit(r);
    }

    /**
     * 调支付退款（不在数据库事务中）：幂等键 (AFTERSALE, 售后单号)；受理后回填退款单号，拒绝时置退款失败。
     *
     * <p>为什么放在提交后：退款中状态与拆分必须先落库（钱货互锁：可退余额以本模块“退款中”占用为准），再调支付；
     * 调用超时等非业务异常不在这里处理，由 aftersale.compensate 按“退款中且无退款单号”重发，支付按同一幂等键去重，不会重复退款。
     */
    void dispatch(String no) {
        OrderRow o = store.orders.find(no);
        if (o == null
                || !AftersaleStatus.REFUNDING.name().equals(o.status)
                || o.refundNo != null
                || Boolean.TRUE.equals(o.disputeHold)) {
            return;
        }
        RefundView v;
        try {
            // 挂起提交后回调里仍绑着的已提交事务：支付建退款单自己开事务提交，渠道请求不依赖调用方事务（变更 iteration-4 #242）
            v = s.outsideTx(st -> payment.refund(new RefundRequestCommand(
                    RefundBizType.AFTERSALE,
                    no,
                    o.payNo,
                    null,
                    Money.of(o.refundTotal, SiteContext.currency()),
                    o.reasonCode,
                    o.orderNo)));
        } catch (BizException e) {
            log.error("aftersale {} refund rejected by payment: {}", no, e.code());
            s.txNew(st -> {
                Agg a = store.lock(no);
                if (a.status() == AftersaleStatus.REFUNDING && a.o.refundNo == null) {
                    if (PaymentError.PAY_REFUND_ON_HOLD.code().equals(e.code())) {
                        a.o.disputeHold = true;
                    }
                    a.o.refundStatus = AftersaleRefundStatus.FAILED.name();
                    store.save(a.o);
                    store.log(no, Actor.SYSTEM, AftersaleAction.REFUND_FAILED, null, null, e.code(), null, false);
                }
                return null;
            });
            return;
        }
        s.txNew(st -> store.orders.bindRefund(no, v.refundNo(), s.nowUtc()));
    }

    /** RefundSucceeded（含线下退款完成）：退款中 → 退款成功（须在监听器事务内）。 */
    void onSucceeded(String no, String refundNo, boolean offline) {
        Agg a = store.lock(no);
        if (a.status() == AftersaleStatus.REFUNDED) {
            return;
        }
        if (a.status() != AftersaleStatus.REFUNDING) {
            store.warnIllegal("RefundSucceeded", a);
            return;
        }
        if (a.o.refundNo == null) {
            a.o.refundNo = refundNo;
        }
        complete(a, offline);
    }

    /** 退款成功收尾：先迁移为已退款，再按仓回补库存、释放行锁与运费锁（钱已退出后货才回到可售，专题“交易状态机与钱货一致性”§2）。 */
    private void complete(Agg a, boolean offline) {
        OrderRow o = a.o;
        o.refundStatus = AftersaleRefundStatus.SUCCEEDED.name();
        store.move(
                a,
                AftersaleStatus.REFUNDED,
                null,
                null,
                Actor.SYSTEM,
                offline ? AftersaleAction.OFFLINE_REFUND : AftersaleAction.REFUND_SUCCEEDED,
                null);
        restock(a);
        if (VirtualAftersale.isVirtual(o.fulfillmentType)) {
            // 虚拟商品：退款成功后撤销权益（冻结次数转已退 / 凭证作废），先于释放与 AftersaleRefunded（交易据此判断完成或关单）
            for (var it : a.items) {
                fulfillment.revoke(new com.yuanyuan.fulfillment.api.FulfillmentApi.RevokeCommand(
                        o.aftersaleNo, o.orderNo, it.itemId, "REFUNDED"));
            }
        }
        releaseAll(a);
        s.publisher.publishEvent(refundedEvent(a));
    }

    /** RefundFailed：保持退款中，refund_status = FAILED（永久失败转线下 OFFLINE_PENDING），进入管理后台“退款失败”队列。 */
    void onFailed(String no, String refundNo, boolean permanent, String failCode) {
        Agg a = store.lock(no);
        if (a.status() != AftersaleStatus.REFUNDING) {
            return;
        }
        if (a.o.refundNo == null) {
            a.o.refundNo = refundNo;
        }
        a.o.refundStatus =
                permanent ? AftersaleRefundStatus.OFFLINE_PENDING.name() : AftersaleRefundStatus.FAILED.name();
        store.save(a.o);
        store.log(no, Actor.SYSTEM, AftersaleAction.REFUND_FAILED, null, null, failCode, null, false);
        log.error("aftersale {} refund {} failed: code={} permanent={}", no, refundNo, failCode, permanent);
    }

    /**
     * 拒付开立（DisputeOpened，迭代 4）：该支付单下未终结的售后单置 dispute_hold，暂停超时自动处理与退款发起并转人工（售后“售后中遇到拒付”）。须在事务内。
     *
     * @return 新暂停的售后单数
     */
    int holdForDispute(String payNo, String disputeNo) {
        int n = 0;
        for (String no : store.orders.openByPayNo(payNo).stream()
                .map(r -> r.aftersaleNo)
                .sorted()
                .toList()) {
            Agg a = store.lock(no);
            if (Boolean.TRUE.equals(a.o.disputeHold)) {
                continue;
            }
            a.o.disputeHold = true;
            store.save(a.o);
            store.log(no, Actor.SYSTEM, AftersaleAction.DISPUTE_HOLD, null, null, "dispute " + disputeNo, null, false);
            n++;
        }
        return n;
    }

    /**
     * 拒付关闭（DisputeClosed，迭代 4）：解除 dispute_hold；退款中但因拒付暂停未能发出（PAY_REFUND_ON_HOLD）的售后单重新发起退款
     * （败诉后可退余额已扣减，超额时支付拒绝并置退款失败，由客服处理）。须在事务内。
     */
    int releaseDispute(String payNo, String disputeNo, String outcome) {
        if (payment.refundOnHold(payNo)) {
            // 同一支付单上还有别的拒付在进行：支付侧仍暂停退款，这里不解除；最后一张关闭时再解除并重发退款
            return 0;
        }
        int n = 0;
        for (String no : store.orders.openByPayNo(payNo).stream()
                .map(r -> r.aftersaleNo)
                .sorted()
                .toList()) {
            Agg a = store.lock(no);
            if (!Boolean.TRUE.equals(a.o.disputeHold)) {
                continue;
            }
            a.o.disputeHold = false;
            boolean redispatch = a.status() == AftersaleStatus.REFUNDING && a.o.refundNo == null;
            if (redispatch) {
                a.o.refundStatus = null;
            }
            store.save(a.o);
            store.log(
                    no,
                    Actor.SYSTEM,
                    AftersaleAction.DISPUTE_HOLD,
                    null,
                    null,
                    "dispute " + disputeNo + " closed: " + outcome,
                    null,
                    false);
            if (redispatch) {
                s.afterCommit("dispatch refund " + no, () -> dispatch(no));
            }
            n++;
        }
        return n;
    }

    /**
     * 回补库存（幂等：每行只调一次）：未发货仅退款按原分配仓释放（可售）；退货按退货仓与验收结果（可售 / 残次）。
     * 首扫即退的退货未验收时不回补，到仓验收时补回。
     */
    void restock(Agg a) {
        OrderRow o = a.o;
        boolean unshipped = AftersaleType.REFUND_ONLY_UNSHIPPED.name().equals(o.type);
        Map<Long, Long> allocationWarehouse = new HashMap<>();
        if (unshipped) {
            for (AllocationView v : stock.getAllocations(o.orderNo)) {
                allocationWarehouse.putIfAbsent(v.itemId(), v.warehouse().id());
            }
        }
        for (ItemRow it : a.items) {
            if (!Boolean.TRUE.equals(it.restock) || Boolean.TRUE.equals(it.restocked) || it.quantity.signum() <= 0) {
                continue;
            }
            Long warehouse = unshipped ? allocationWarehouse.get(it.itemId) : o.returnWarehouseId;
            if (warehouse == null) {
                log.warn("aftersale {} item {} has no warehouse to restock", o.aftersaleNo, it.itemId);
                continue;
            }
            if (store.lines.markRestocked(it.id, s.nowUtc()) == 0) {
                continue;
            }
            it.restocked = true;
            // 未发货的一律回可售，门店标为缺少或损坏的除外（cn-#144）
            boolean resellable = unshipped
                    ? !RestockCondition.DEFECTIVE.name().equals(it.restockCondition)
                    : RestockCondition.isResellable(it.restockCondition);
            stock.restore(new StockApi.RestoreCommand(
                    o.aftersaleNo, o.orderNo, it.itemId, warehouse, new Quantity(it.quantity), resellable, o.bizCode));
        }
    }

    /** 终态时释放：行锁、运费锁、交易自动完成暂停；未发货仅退款另解除发货单的售后暂停。 */
    void releaseAll(Agg a) {
        OrderRow o = a.o;
        store.lines.unlockItems(o.aftersaleNo);
        store.lines.unlockFreight(o.aftersaleNo);
        trade.resumeAutoComplete(o.orderNo, AutoCompleteHoldReason.AFTERSALE, o.aftersaleNo);
        services.releaseChildren(a);
        if (AftersaleType.REFUND_ONLY_UNSHIPPED.name().equals(o.type)
                && !VirtualAftersale.isVirtual(o.fulfillmentType)) {
            fulfillment.releaseDelivery(o.aftersaleNo, o.orderNo);
        }
        if (VirtualAftersale.isVirtual(o.fulfillmentType)) {
            // 关闭 / 驳回后关闭 / 退款失败转人工关闭：解冻（退款成功时已 revoke，这里为空操作）
            fulfillment.unfreeze(o.aftersaleNo);
        }
    }

    /**
     * 组装退款到账事件：按售后单的退款拆分归到各行与运费（行 id 为 0 的是运费），列出退款行（跳过未退回的赠品）与赠品处理结果
     * （已扣价值的带扣款金额），带退款与运费金额、退货面单费、赠品扣款、责任方、是否已发货、是否扫描即退等。
     */
    private AftersaleRefunded refundedEvent(Agg a) {
        OrderRow o = a.o;
        List<SplitRow> splits = store.lines.splits(o.aftersaleNo);
        Map<Long, List<RefundSplitBrief>> byItem = new HashMap<>();
        List<RefundSplitBrief> freightSplits = new ArrayList<>();
        for (SplitRow r : splits) {
            RefundSplitBrief b = new RefundSplitBrief(
                    r.itemId, r.component, r.sourceId, r.bearer, Money.of(r.amount, SiteContext.currency()), r.purpose);
            if (r.itemId == 0L) {
                freightSplits.add(b);
            } else {
                byItem.computeIfAbsent(r.itemId, k -> new ArrayList<>()).add(b);
            }
        }
        List<RefundedItem> items = new ArrayList<>();
        for (ItemRow it : a.items) {
            Money amount = Money.of(it.effectiveAmount(), SiteContext.currency());
            if (it.quantity.signum() == 0 && amount.isZero()) {
                continue; // 未退回的赠品
            }
            items.add(new RefundedItem(
                    it.itemId,
                    it.offerId,
                    it.productId == null ? 0L : it.productId,
                    it.itemType,
                    new Quantity(it.quantity),
                    amount,
                    Boolean.TRUE.equals(it.restock),
                    byItem.getOrDefault(it.itemId, List.of())));
        }
        List<GiftOutcome> gifts = new ArrayList<>();
        for (GiftRow g : a.gifts) {
            if (!GiftResult.PENDING.name().equals(g.result)) {
                boolean deducted = GiftResult.DEDUCTED.name().equals(g.result);
                gifts.add(new GiftOutcome(
                        g.giftItemId,
                        g.offerId,
                        new Quantity(g.quantity),
                        g.result,
                        deducted
                                ? Money.of(g.deductValue, SiteContext.currency())
                                : Money.zero(SiteContext.currency())));
            }
        }
        return new AftersaleRefunded(
                DomainEvent.newEventId(),
                o.aftersaleNo,
                s.now(),
                o.aftersaleNo,
                o.orderNo,
                o.parentOrderNo,
                o.userId,
                o.sellerId,
                o.refundNo,
                AftersaleSupport.moneyOrZero(o.refundTotal),
                AftersaleSupport.moneyOrZero(o.refundFreightAmount),
                AftersaleSupport.moneyOrZero(o.sellerBorneFreight),
                freightSplits,
                AftersaleSupport.moneyOrZero(o.returnLabelFee),
                AftersaleSupport.moneyOrZero(o.giftDeductionAmount),
                Money.zero(SiteContext.currency()),
                o.responsibility,
                !AftersaleType.REFUND_ONLY_UNSHIPPED.name().equals(o.type),
                items,
                gifts,
                o.type,
                o.systemTrigger,
                Boolean.TRUE.equals(o.refundOnScan),
                o.reasonCode,
                orderTags.isTestOrder(o.orderNo),
                o.bizCode);
    }
}
