package com.yuanyuan.aftersale.application;

import com.yuanyuan.aftersale.api.AftersaleBuyerApi.ReportNotReceivedCommand;
import com.yuanyuan.aftersale.api.AftersaleError;
import com.yuanyuan.aftersale.api.AftersaleStatus;
import com.yuanyuan.aftersale.api.AftersaleType;
import com.yuanyuan.aftersale.api.Initiator;
import com.yuanyuan.aftersale.api.ItemApply;
import com.yuanyuan.aftersale.application.AftersaleFlow.CreateSpec;
import com.yuanyuan.aftersale.application.AftersaleFlow.LineSpec;
import com.yuanyuan.aftersale.application.AftersaleStore.Actor;
import com.yuanyuan.aftersale.application.AftersaleStore.Agg;
import com.yuanyuan.aftersale.application.OrderFactsService.OrderContext;
import com.yuanyuan.aftersale.domain.RefundMath;
import com.yuanyuan.aftersale.domain.ReturnPolicyEngine;
import com.yuanyuan.aftersale.domain.ReturnPolicyEngine.BuyerRisk;
import com.yuanyuan.aftersale.domain.ReturnPolicyEngine.InrOutcome;
import com.yuanyuan.aftersale.domain.ReturnPolicyEngine.PolicyConfig;
import com.yuanyuan.aftersale.domain.ReturnPolicyEngine.ReasonDef;
import com.yuanyuan.aftersale.infrastructure.AftersaleRows.ItemRow;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.cs.api.Priority;
import com.yuanyuan.fulfillment.api.Direction;
import com.yuanyuan.fulfillment.api.FulfillmentApi;
import com.yuanyuan.fulfillment.api.FulfillmentApi.PackageView;
import com.yuanyuan.pricing.core.ItemType;
import com.yuanyuan.trade.api.TradeInternalApi.ItemForAftersale;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** 未收到货（INR）申请、签收证明判定与丢件后的补发 / 退款选择（从 {@link BuyerAftersaleService} 拆出，iteration-5 #893）。 */
@Component
class NotReceivedClaims {

    private static final Logger log = LoggerFactory.getLogger(NotReceivedClaims.class);

    private final AftersaleSupport s;
    private final AftersaleStore store;
    private final AftersaleFlow flow;
    private final AftersaleApplications apps;
    private final OrderFactsService facts;
    private final ReasonCatalog reasons;
    private final FulfillmentApi fulfillment;
    private final PickupLimits pickupLimits;

    NotReceivedClaims(
            AftersaleSupport s,
            AftersaleStore store,
            AftersaleFlow flow,
            AftersaleApplications apps,
            OrderFactsService facts,
            ReasonCatalog reasons,
            FulfillmentApi fulfillment,
            PickupLimits pickupLimits) {
        this.pickupLimits = pickupLimits;
        this.s = s;
        this.store = store;
        this.flow = flow;
        this.apps = apps;
        this.facts = facts;
        this.reasons = reasons;
        this.fulfillment = fulfillment;
    }

    /**
     * 买家报“未收到货”（未指定行时取全部已发货且未退完的商品行）：行上有等买家选择的丢件系统单时按本次选择处理它；行被其他售后占用则拒绝。
     * 各行须已发货、未退完且已到可报未收到的时间，按可退上限累计金额，再按签收证明、买家风险与金额判定：可自动的建单后系统直接同意，
     * 否则建单进人工审核节点并开 P2 客服工单。买家要求补发时建补发单（行金额为 0），否则建已发货仅退款单。返回售后单号。
     */
    String notReceived(ReportNotReceivedCommand cmd) {
        OrderContext ctx = facts.load(cmd.orderNo(), "", false);
        if (ctx.order().userId() != cmd.buyerId()) {
            throw new BizException(AftersaleError.AFTERSALE_ORDER_NOT_FOUND);
        }
        pickupLimits.require(ctx, false);
        List<ItemApply> items = itemsOrShipped(cmd, ctx);
        String lostNo = resolveLostChoice(cmd, items);
        if (lostNo != null) {
            return lostNo;
        }
        List<LineSpec> lines = apps.lines(ctx, items, true);
        PolicyConfig cfg = s.policy();
        Instant now = s.now();
        Money amount = claimAmount(ctx, lines, cfg, now);
        BuyerRisk risk = apps.risk(ctx.order().userId());
        // 自提单以门店的交货记录为凭证（cn-#144）
        boolean proof = (ctx.order().pickup() && ctx.order().deliveredAt() != null)
                || deliveryProof(cmd.orderNo(), lines, ctx.order().shipToZip3());
        InrOutcome outcome = ReturnPolicyEngine.judgeInr(proof, risk, amount, cfg);
        ReasonDef reason = reasons.require("NOT_RECEIVED");
        AftersaleType type =
                cmd.preferReship() && !ctx.order().pickup() ? AftersaleType.RESHIP : AftersaleType.REFUND_ONLY_SHIPPED;
        if (type == AftersaleType.RESHIP) {
            lines = zeroAmounts(lines);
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
        routeClaim(a, auto, now);
        return a.no();
    }

    /** 申请的行：未指定时取全部已发货且未退完的商品行；都已退完则拒绝。 */
    private static List<ItemApply> itemsOrShipped(ReportNotReceivedCommand cmd, OrderContext ctx) {
        List<ItemApply> items = cmd.items();
        if (items == null || items.isEmpty()) {
            boolean shipped = ctx.items().values().stream().anyMatch(NotReceivedClaims::shippedGoods);
            items = claimableItems(ctx).stream()
                    .map(id -> new ItemApply(id, null, null))
                    .toList();
            if (shipped && items.isEmpty()) {
                throw alreadyRefunded();
            }
        }
        return items;
    }

    private static boolean shippedGoods(ItemForAftersale it) {
        return it.itemType() == ItemType.GOODS && it.shippedAt() != null;
    }

    /** 可报未收到的行：已发货且未退完的商品行（订单详情入口 {@link OrderEntries} 同此判定）。 */
    static List<Long> claimableItems(OrderContext ctx) {
        return ctx.items().values().stream()
                .filter(it ->
                        shippedGoods(it) && ctx.line(it.itemId()).remainingQty().isPositive())
                .map(ItemForAftersale::itemId)
                .toList();
    }

    /** 该行是否已到可报未收到的时间。 */
    static boolean open(OrderContext ctx, long itemId, PolicyConfig cfg, Instant now) {
        Instant opens =
                ReturnPolicyEngine.inrOpensAt(ctx.timing(itemId), ctx.order().promisedDeliveryLatest(), cfg);
        return opens == null || !now.isBefore(opens);
    }

    private static BizException alreadyRefunded() {
        return new BizException(
                AftersaleError.AFTERSALE_NOT_ELIGIBLE,
                MessageText.variant(AftersaleError.AFTERSALE_NOT_ELIGIBLE, "alreadyRefunded"));
    }

    /** 行被占用时：是本买家等选择的丢件系统单则按本次选择处理并返回其单号，否则拒绝；都未占用返回 null。 */
    private String resolveLostChoice(ReportNotReceivedCommand cmd, List<ItemApply> items) {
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
        return null;
    }

    /** 校验各行已发货、未退完且已到可报未收到的时间，累计按件可退上限作为申请金额。 */
    private static Money claimAmount(OrderContext ctx, List<LineSpec> lines, PolicyConfig cfg, Instant now) {
        Money amount = Money.zero(SiteContext.currency());
        for (LineSpec l : lines) {
            ItemForAftersale it = ctx.item(l.itemId());
            if (it.shippedAt() == null) {
                throw new BizException(
                        AftersaleError.AFTERSALE_NOT_ELIGIBLE,
                        MessageText.variant(AftersaleError.AFTERSALE_NOT_ELIGIBLE, "notShipped"));
            }
            // 已退完的行再报会建出金额为 0 的售后单（变更 iteration-5 #1048）
            if (!ctx.line(l.itemId()).remainingQty().isPositive()) {
                throw alreadyRefunded();
            }
            if (!open(ctx, l.itemId(), cfg, now)) {
                throw new BizException(AftersaleError.AFTERSALE_NOT_RECEIVED_TOO_EARLY);
            }
            amount = amount.plus(RefundMath.quantityCap(ctx.line(l.itemId()), l.quantity()));
        }
        return amount;
    }

    /** 补发单的行：件数不变、金额置 0。 */
    private static List<LineSpec> zeroAmounts(List<LineSpec> lines) {
        List<LineSpec> zero = new ArrayList<>();
        for (LineSpec l : lines) {
            zero.add(new LineSpec(l.itemId(), l.quantity(), Money.zero(SiteContext.currency())));
        }
        return zero;
    }

    /** 建单后：可自动的由系统直接同意，否则进人工审核节点并开 P2 客服工单。 */
    private void routeClaim(Agg a, boolean auto, Instant now) {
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
}
