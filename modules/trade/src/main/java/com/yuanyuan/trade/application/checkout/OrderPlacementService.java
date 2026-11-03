package com.yuanyuan.trade.application.checkout;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.config.LegalVersions;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.events.trade.OrderCreated;
import com.yuanyuan.events.trade.OrderLineBrief;
import com.yuanyuan.inventory.api.StockApi;
import com.yuanyuan.inventory.api.StockShortageException;
import com.yuanyuan.pricing.core.AmountComponent;
import com.yuanyuan.pricing.core.AmountDetail;
import com.yuanyuan.pricing.core.ItemType;
import com.yuanyuan.pricing.core.PriceLine;
import com.yuanyuan.pricing.core.PriceResult;
import com.yuanyuan.pricing.core.SplitGroup;
import com.yuanyuan.product.api.OfferInternalApi.OfferSnapshotView;
import com.yuanyuan.product.api.ProductBuyerApi;
import com.yuanyuan.promotion.api.PromotionCalcApi;
import com.yuanyuan.promotion.api.QuoteMode;
import com.yuanyuan.trade.api.OperatorType;
import com.yuanyuan.trade.api.OrderStatus;
import com.yuanyuan.trade.api.ReceiverSnapshot;
import com.yuanyuan.trade.api.TradeError;
import com.yuanyuan.trade.application.limit.PurchaseLimitService;
import com.yuanyuan.trade.application.limit.UnpaidQuota;
import com.yuanyuan.trade.application.order.OrderLines;
import com.yuanyuan.trade.domain.CheckoutSession;
import com.yuanyuan.trade.domain.TradeKeys;
import com.yuanyuan.trade.domain.TradePriceContext;
import com.yuanyuan.trade.infrastructure.AmountDetailMapper;
import com.yuanyuan.trade.infrastructure.AmountDetailRow;
import com.yuanyuan.trade.infrastructure.OrderItemMapper;
import com.yuanyuan.trade.infrastructure.OrderItemRow;
import com.yuanyuan.trade.infrastructure.ParentOrderMapper;
import com.yuanyuan.trade.infrastructure.ParentOrderRow;
import com.yuanyuan.trade.infrastructure.TradeOrderMapper;
import com.yuanyuan.trade.infrastructure.TradeOrderRow;
import com.yuanyuan.trade.infrastructure.TradeSqlMapper;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 落单（交易“提交订单 submit”第 2–6 步；订单资源 SPI 的一期形态）：在同一本地事务内按顺序预占资源——10 限购计数、20 待付款配额、30 营销 lock、
 * 40 库存 sourceAndLock——再写父单、子单、订单行、金额明细、订单日志并发布 OrderCreated。任一步失败整体回滚，Redis 计数在回滚回调中扣回。
 * sourceAndLock 的实际发货仓与预拆单不一致时回滚并按价格变化处理（{@link WarehouseChanged}）。
 * 一期不抽出 OrderResourceHandler SPI 与 submit_resource 台账（二期拆分服务时启用，变更 #86）。
 */
@Service
public class OrderPlacementService {

    private final PurchaseLimitService limits;
    private final UnpaidQuota unpaid;
    private final PromotionCalcApi promotion;
    private final StockApi stock;
    private final ProductBuyerApi products;
    private final ParentOrderMapper parents;
    private final TradeOrderMapper orders;
    private final OrderItemMapper items;
    private final AmountDetailMapper details;
    private final TradeSqlMapper sql;
    private final OrderLines lines;
    private final IdGenerator ids;
    private final SysConfig config;
    private final ApplicationEventPublisher events;
    private final Clock clock;

    OrderPlacementService(
            PurchaseLimitService limits,
            UnpaidQuota unpaid,
            PromotionCalcApi promotion,
            StockApi stock,
            ProductBuyerApi products,
            ParentOrderMapper parents,
            TradeOrderMapper orders,
            OrderItemMapper items,
            AmountDetailMapper details,
            TradeSqlMapper sql,
            OrderLines lines,
            IdGenerator ids,
            SysConfig config,
            ApplicationEventPublisher events,
            Clock clock) {
        this.limits = limits;
        this.unpaid = unpaid;
        this.promotion = promotion;
        this.stock = stock;
        this.products = products;
        this.parents = parents;
        this.orders = orders;
        this.items = items;
        this.details = details;
        this.sql = sql;
        this.lines = lines;
        this.ids = ids;
        this.config = config;
        this.events = events;
        this.clock = clock;
    }

    /** 实际分配的发货仓与预拆单不一致（回滚后按价格变化处理）。 */
    public static final class WarehouseChanged extends RuntimeException {
        public WarehouseChanged() {
            super("allocation warehouse differs from preview");
        }
    }

    /** 落单结果。 */
    public record Placed(String parentOrderNo, List<String> orderNos, Money payAmount, Instant payDeadline) {}

    /** 已尝试占用的资源类型（SubmitAborted.resources），由调用方在失败时读取。 */
    public static final class Attempt {
        public final List<String> resources = new ArrayList<>();
    }

    /** 预生成的单号与行 id：子单号按拆单分组，订单行 id 按计价行（资源预占与落单共用同一套编号）。 */
    private record Keys(
            Map<String, String> orderNoByGroup, Map<String, String> groupByLine, Map<String, Long> itemIds) {

        String orderNoOfLine(String lineKey) {
            return orderNoByGroup.get(groupByLine.get(lineKey));
        }
    }

    /** 库存预占的结果：是否低库存（缩短付款时限）与只缺赠品时被放弃的赠品行。 */
    private record StockOutcome(boolean lowStock, Set<String> droppedGiftKeys) {}

    @Transactional
    public Placed place(
            CheckoutSession s,
            CheckoutCalculator.Calculation calc,
            String parentOrderNo,
            String submitToken,
            Attempt attempt) {
        TradePriceContext ctx = calc.priced().context();
        PriceResult r = calc.priced().result();
        ReceiverSnapshot receiver = calc.receiver();
        Instant now = clock.instant();
        LocalDateTime nowDb = LocalDateTime.ofInstant(now, ZoneOffset.UTC);
        long userId = s.userId();
        Keys keys = keys(ctx, userId);
        String addressHash = receiver == null ? null : receiver.normalizedHash();
        String deviceHash = s.deviceId() == null || s.deviceId().isBlank() ? null : Hashes.sha256Hex(s.deviceId());

        // 资源按固定顺序预占（10 → 20 → 30 → 40）；任一步抛异常整个事务回滚，Redis 计数由各自的回滚回调扣回，
        // attempt.resources 记录已尝试的资源供废单事件（SubmitAborted）使用
        attempt.resources.add("LIMIT_COUNTER");
        reserveLimits(
                ctx, keys, parentOrderNo, new PurchaseLimitService.BuyerIdentity(userId, addressHash, deviceHash), now);
        attempt.resources.add("UNPAID_QUOTA");
        unpaid.acquire(userId, addressHash, deviceHash);
        attempt.resources.add("PROMOTION");
        lockPromotion(ctx, parentOrderNo);
        attempt.resources.add("INVENTORY");
        StockOutcome stockOutcome = lockStock(ctx, r, receiver, parentOrderNo, keys);

        // 落单：付款时限按是否低库存取不同的 sys_config（低库存缩短，减少恶意占库存）
        Duration timeout = stockOutcome.lowStock()
                ? config.getDuration("trade.pay-timeout-low-stock", Duration.ofMinutes(5))
                : config.getDuration("trade.pay-timeout", Duration.ofMinutes(15));
        Instant payDeadline = now.plus(timeout);
        ParentOrderRow p = OrderRows.parent(
                ids.nextId(), s, r, parentOrderNo, submitToken, addressHash, deviceHash, payDeadline, nowDb);
        // 下单即接受当时有效的条款：服务端按当前版本记录（隐私与合规“下单时记录所接受的条款版本”，review 跟进 D #204）
        p.termsVersion = LegalVersions.termsVersion(config);
        parents.insert(p);

        Written written = writeOrders(s, ctx, r, parentOrderNo, receiver, keys, stockOutcome.droppedGiftKeys(), nowDb);
        List<OrderCreated.AppliedDiscount> discounts =
                writeDetails(r, parentOrderNo, keys, stockOutcome.droppedGiftKeys(), nowDb);
        sql.insertSaga(parentOrderNo, submitToken, userId, "", "DONE", nowDb);
        List<String> orderNos = List.copyOf(keys.orderNoByGroup().values());
        PriceResult.Totals t = r.totals();
        events.publishEvent(new OrderCreated(
                UUID.randomUUID().toString(),
                parentOrderNo,
                now,
                userId,
                p.source,
                OrderRows.cartItemIds(s),
                orderNos,
                written.briefs(),
                discounts,
                t.pay(),
                payDeadline,
                s.input().orderAttrs(),
                written.orderExtAttrs()));
        return new Placed(parentOrderNo, orderNos, t.pay(), payDeadline);
    }

    /** 落单写入的产出：OrderCreated 需要的行摘要与各子单扩展属性。 */
    private record Written(List<OrderLineBrief> briefs, Map<String, Map<String, String>> orderExtAttrs) {}

    /** 逐个拆单分组写子单、订单日志（CREATE）与订单行；只缺赠品时被放弃的赠品行不落单。 */
    private Written writeOrders(
            CheckoutSession s,
            TradePriceContext ctx,
            PriceResult r,
            String parentOrderNo,
            ReceiverSnapshot receiver,
            Keys keys,
            Set<String> droppedGiftKeys,
            LocalDateTime nowDb) {
        Map<Long, String> brands = brands(ctx);
        Map<String, PriceResult.GroupResult> groupResults = new HashMap<>();
        r.groups().forEach(g -> groupResults.put(g.groupKey(), g));
        Map<String, PriceResult.LineResult> lineResults = lineResults(r);
        List<OrderLineBrief> briefs = new ArrayList<>();
        Map<String, Map<String, String>> orderExtAttrs = new LinkedHashMap<>();
        for (SplitGroup g : ctx.groups()) {
            String orderNo = keys.orderNoByGroup().get(g.groupKey());
            TradeOrderRow o = OrderRows.order(
                    ids.nextId(), s, ctx, g, groupResults.get(g.groupKey()), orderNo, parentOrderNo, receiver, nowDb);
            orders.insert(o);
            if (o.extAttrs != null) {
                orderExtAttrs.put(orderNo, s.input().groupAttrs().get(g.groupKey()));
            }
            lines.log(
                    orderNo,
                    null,
                    OrderStatus.WAIT_PAY.name(),
                    "CREATE",
                    OperatorType.BUYER.name(),
                    s.userId(),
                    null,
                    nowDb);
            for (String key : g.lineKeys()) {
                if (droppedGiftKeys.contains(key)) {
                    continue; // 赠品送完即止：不落单
                }
                PriceLine pl = ctx.line(key).orElseThrow();
                PriceResult.LineResult lr = lineResults.get(key);
                OrderItemRow it = OrderRows.item(
                        keys.itemIds().get(key),
                        pl.parentLineKey() == null ? null : keys.itemIds().get(pl.parentLineKey()),
                        s,
                        ctx,
                        pl,
                        lr,
                        key,
                        orderNo,
                        brands,
                        nowDb);
                items.insert(it);
                briefs.add(new OrderLineBrief(
                        orderNo,
                        it.itemId,
                        it.itemType,
                        it.parentItemId,
                        it.offerId,
                        it.productId,
                        it.title,
                        it.image,
                        pl.quantity(),
                        lr.unitPrice(),
                        lr.payAmount(),
                        Map.of()));
            }
        }
        return new Written(briefs, orderExtAttrs);
    }

    private Keys keys(TradePriceContext ctx, long userId) {
        Map<String, String> orderNoByGroup = new LinkedHashMap<>();
        Map<String, String> groupByLine = new HashMap<>();
        for (SplitGroup g : ctx.groups()) {
            orderNoByGroup.put(g.groupKey(), TradeKeys.orderNo(ids.nextId(), userId));
            g.lineKeys().forEach(k -> groupByLine.put(k, g.groupKey()));
        }
        Map<String, Long> itemIds = new LinkedHashMap<>();
        for (PriceLine l : ctx.lines()) {
            itemIds.put(l.lineKey(), ids.nextId());
        }
        return new Keys(orderNoByGroup, groupByLine, itemIds);
    }

    private static Map<String, PriceResult.LineResult> lineResults(PriceResult r) {
        Map<String, PriceResult.LineResult> out = new HashMap<>();
        r.lines().forEach(l -> out.put(l.lineKey(), l));
        return out;
    }

    /** 10 限购计数：只计主商品（GOODS），按卖家 / 商品 / 类目规则原子校验并累加（专题“防恶意占库存与限购”）。 */
    private void reserveLimits(
            TradePriceContext ctx,
            Keys keys,
            String parentOrderNo,
            PurchaseLimitService.BuyerIdentity buyer,
            Instant now) {
        List<PurchaseLimitService.LimitLine> limitLines = new ArrayList<>();
        for (PriceLine l : ctx.lines()) {
            OfferSnapshotView o = ctx.facts().offers.get(l.offerId());
            if (l.itemType() == ItemType.GOODS && o != null) {
                limitLines.add(new PurchaseLimitService.LimitLine(
                        l.lineKey(),
                        keys.orderNoOfLine(l.lineKey()),
                        keys.itemIds().get(l.lineKey()),
                        o.sellerId(),
                        o.offerId(),
                        o.productId(),
                        o.categoryId(),
                        l.quantity()));
            }
        }
        limits.reserve(parentOrderNo, buyer, limitLines, now);
    }

    /** 30 营销锁定：用结算时的试算请求以 SUBMIT 模式锁券与名额，营销比对优惠总额，不一致即拒绝（价格变化）。 */
    private void lockPromotion(TradePriceContext ctx, String parentOrderNo) {
        PromotionCalcApi.QuoteRequest req = ctx.facts().quoteRequest;
        if (req == null) {
            return;
        }
        PromotionCalcApi.QuoteRequest submitReq = new PromotionCalcApi.QuoteRequest(
                QuoteMode.SUBMIT,
                req.buyerId(),
                req.currency(),
                req.at(),
                req.lines(),
                req.freights(),
                req.selection(),
                req.promoCode(),
                req.shipTo(),
                req.client(),
                req.unavailableGiftOfferIds());
        Money expectedDiscount =
                ctx.promotionQuote().map(q -> q.totalDiscount()).orElse(Money.zero());
        promotion.lock(new PromotionCalcApi.LockCommand(parentOrderNo, submitReq, expectedDiscount));
    }

    /**
     * 40 库存：按卖家选仓并预占实物行（主商品与赠品，赠品带 parentItemId）。实际分配仓与预拆单不一致 → {@link WarehouseChanged}（整单回滚，
     * 按价格变化让买家确认新拆单）；只缺赠品 → 营销 dropGift 释放份数、赠品行不落单，主商品照常下单（“赠品送完即止”）。
     */
    private StockOutcome lockStock(
            TradePriceContext ctx, PriceResult r, ReceiverSnapshot receiver, String parentOrderNo, Keys keys) {
        Map<String, PriceResult.LineResult> lineResults = lineResults(r);
        Map<Long, List<StockApi.LockLine>> lockBySeller = new LinkedHashMap<>();
        for (PriceLine l : ctx.lines()) {
            if (l.fulfillmentType() != FulfillmentType.PHYSICAL || l.itemType() == ItemType.SERVICE) {
                continue;
            }
            PriceResult.LineResult lr = lineResults.get(l.lineKey());
            lockBySeller
                    .computeIfAbsent(l.sellerId(), k -> new ArrayList<>())
                    .add(new StockApi.LockLine(
                            keys.orderNoOfLine(l.lineKey()),
                            keys.itemIds().get(l.lineKey()),
                            l.itemType().name(),
                            l.parentLineKey() == null ? null : keys.itemIds().get(l.parentLineKey()),
                            l.offerId(),
                            l.productId(),
                            l.quantity(),
                            lr == null ? Money.zero() : lr.itemAmount(),
                            Set.of(),
                            null));
        }
        boolean lowStock = ctx.facts().lowStock;
        Set<String> droppedGiftKeys = new HashSet<>();
        Map<Long, String> lineKeyByItem = new HashMap<>();
        keys.itemIds().forEach((k, v) -> lineKeyByItem.put(v, k));
        StockApi.ShipToDto shipTo =
                receiver == null ? null : new StockApi.ShipToDto(receiver.zip(), receiver.state(), receiver.country());
        for (Map.Entry<Long, List<StockApi.LockLine>> e : lockBySeller.entrySet()) {
            StockApi.SourceAndLockResult res;
            try {
                res = stock.sourceAndLock(
                        new StockApi.SourceAndLockCommand(parentOrderNo, e.getKey(), shipTo, e.getValue()));
            } catch (StockShortageException ex) {
                throw new BizException(
                        TradeError.TRADE_STOCK_NOT_ENOUGH,
                        TradeError.TRADE_STOCK_NOT_ENOUGH.defaultMessage(),
                        ex.details());
            }
            lowStock |= res.lowStock();
            for (StockApi.AllocationView a : res.allocations()) {
                String lineKey = lineKeyByItem.get(a.itemId());
                SplitGroup g = ctx.groups().stream()
                        .filter(x -> x.lineKeys().contains(lineKey))
                        .findFirst()
                        .orElse(null);
                if (g != null
                        && g.warehouseId() != null
                        && a.warehouse() != null
                        && a.warehouse().id() != g.warehouseId()) {
                    throw new WarehouseChanged();
                }
            }
            if (res.onlyGiftShort()) {
                for (StockApi.ShortageLine sl : res.giftShortages()) {
                    String key = lineKeyByItem.get(sl.itemId());
                    if (key != null) {
                        droppedGiftKeys.add(key);
                        promotion.dropGift(parentOrderNo, key);
                    }
                }
            }
        }
        return new StockOutcome(lowStock, droppedGiftKeys);
    }

    /**
     * 金额明细 order_amount_detail：计价结果的明细逐条落库（金额的唯一来源，退款按它拆分）。行级明细归到行所在子单、子单级（运费等）按分组；
     * 被放弃的赠品行不落；TAX 明细缺 sourceId 时记子单的税务计算 ID（税务 commit / reverse 用）。返回各子单的优惠（OrderCreated.discounts）。
     */
    private List<OrderCreated.AppliedDiscount> writeDetails(
            PriceResult r, String parentOrderNo, Keys keys, Set<String> droppedGiftKeys, LocalDateTime nowDb) {
        List<OrderCreated.AppliedDiscount> discounts = new ArrayList<>();
        for (AmountDetail d : r.details()) {
            if (d.lineKey() != null && droppedGiftKeys.contains(d.lineKey())) {
                continue;
            }
            String groupKey = d.lineKey() != null ? keys.groupByLine().get(d.lineKey()) : d.groupKey();
            String orderNo = keys.orderNoByGroup().get(groupKey);
            if (orderNo == null) {
                continue;
            }
            AmountDetailRow row = new AmountDetailRow();
            row.id = ids.nextId();
            row.parentOrderNo = parentOrderNo;
            row.orderNo = orderNo;
            row.itemId = d.lineKey() == null ? null : keys.itemIds().get(d.lineKey());
            row.type = d.component().name();
            row.amount = d.amount().amount();
            row.currency = "USD";
            row.bearer = d.bearer();
            row.purpose = d.purpose();
            row.sourceType = d.sourceType();
            row.sourceId = d.component() == AmountComponent.TAX
                            && (d.sourceId() == null || d.sourceId().isBlank())
                    ? r.taxCalculationIds().getOrDefault(groupKey, "")
                    : d.sourceId();
            row.createdAt = nowDb;
            details.insert(row);
            if (d.amount().isNegative() && d.component() != AmountComponent.TAX) {
                discounts.add(new OrderCreated.AppliedDiscount(
                        orderNo, d.component().name(), d.sourceId(), d.amount().negate()));
            }
        }
        return discounts;
    }

    /** 品牌名（订单行产品快照）：取商品卡片，一次批量调用。 */
    private Map<Long, String> brands(TradePriceContext ctx) {
        List<Long> productIds = ctx.lines().stream()
                .map(PriceLine::productId)
                .filter(id -> id > 0)
                .distinct()
                .toList();
        Map<Long, String> out = new HashMap<>();
        if (!productIds.isEmpty()) {
            products.batchGetCards(productIds).forEach(c -> out.put(c.productId(), c.brandName()));
        }
        return out;
    }
}
