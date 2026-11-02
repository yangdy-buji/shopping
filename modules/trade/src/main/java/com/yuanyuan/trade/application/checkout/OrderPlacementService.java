package com.yuanyuan.trade.application.checkout;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.common.id.IdGenerator;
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
import com.yuanyuan.trade.api.CheckoutSource;
import com.yuanyuan.trade.api.OrderStatus;
import com.yuanyuan.trade.api.ReceiverSnapshot;
import com.yuanyuan.trade.api.TradeError;
import com.yuanyuan.trade.application.limit.PurchaseLimitService;
import com.yuanyuan.trade.application.limit.UnpaidQuota;
import com.yuanyuan.trade.application.order.OrderLines;
import com.yuanyuan.trade.domain.BuiltinFlow;
import com.yuanyuan.trade.domain.CheckoutSession;
import com.yuanyuan.trade.domain.OrderSnapshots;
import com.yuanyuan.trade.domain.TradePriceContext;
import com.yuanyuan.trade.infrastructure.AmountDetailMapper;
import com.yuanyuan.trade.infrastructure.AmountDetailRow;
import com.yuanyuan.trade.infrastructure.OrderItemMapper;
import com.yuanyuan.trade.infrastructure.OrderItemRow;
import com.yuanyuan.trade.infrastructure.ParentOrderMapper;
import com.yuanyuan.trade.infrastructure.ParentOrderRow;
import com.yuanyuan.trade.infrastructure.TradeJson;
import com.yuanyuan.trade.infrastructure.TradeOrderMapper;
import com.yuanyuan.trade.infrastructure.TradeOrderRow;
import com.yuanyuan.trade.infrastructure.TradeSqlMapper;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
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

        // 预生成子单号与订单行 id
        Map<String, String> orderNoByGroup = new LinkedHashMap<>();
        Map<String, String> groupByLine = new HashMap<>();
        for (SplitGroup g : ctx.groups()) {
            orderNoByGroup.put(g.groupKey(), com.yuanyuan.trade.domain.TradeKeys.orderNo(ids.nextId(), userId));
            g.lineKeys().forEach(k -> groupByLine.put(k, g.groupKey()));
        }
        Map<String, Long> itemIds = new LinkedHashMap<>();
        for (PriceLine l : ctx.lines()) {
            itemIds.put(l.lineKey(), ids.nextId());
        }
        String addressHash = receiver == null ? null : receiver.normalizedHash();
        String deviceHash = s.deviceId() == null || s.deviceId().isBlank() ? null : Hashes.sha256Hex(s.deviceId());

        // 10 限购计数
        attempt.resources.add("LIMIT_COUNTER");
        List<PurchaseLimitService.LimitLine> limitLines = new ArrayList<>();
        for (PriceLine l : ctx.lines()) {
            OfferSnapshotView o = ctx.facts().offers.get(l.offerId());
            if (l.itemType() == ItemType.GOODS && o != null) {
                limitLines.add(new PurchaseLimitService.LimitLine(
                        l.lineKey(),
                        orderNoByGroup.get(groupByLine.get(l.lineKey())),
                        itemIds.get(l.lineKey()),
                        o.sellerId(),
                        o.offerId(),
                        o.productId(),
                        o.categoryId(),
                        l.quantity()));
            }
        }
        limits.reserve(
                parentOrderNo,
                new PurchaseLimitService.BuyerIdentity(userId, addressHash, deviceHash),
                limitLines,
                now);

        // 20 待付款配额
        attempt.resources.add("UNPAID_QUOTA");
        unpaid.acquire(userId, addressHash, deviceHash);

        // 30 营销锁定（迭代 2 空实现只登记占用）
        attempt.resources.add("PROMOTION");
        if (ctx.facts().quoteRequest != null) {
            PromotionCalcApi.QuoteRequest req = ctx.facts().quoteRequest;
            PromotionCalcApi.QuoteRequest submitReq = new PromotionCalcApi.QuoteRequest(
                    com.yuanyuan.promotion.api.QuoteMode.SUBMIT,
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

        // 40 库存：按卖家选仓并预占（主商品与赠品，赠品带 parentItemId）
        attempt.resources.add("INVENTORY");
        Map<Long, List<StockApi.LockLine>> lockBySeller = new LinkedHashMap<>();
        Map<String, PriceResult.LineResult> lineResults = new HashMap<>();
        r.lines().forEach(l -> lineResults.put(l.lineKey(), l));
        for (PriceLine l : ctx.lines()) {
            if (!"PHYSICAL".equals(l.fulfillmentType()) || l.itemType() == ItemType.SERVICE) {
                continue;
            }
            PriceResult.LineResult lr = lineResults.get(l.lineKey());
            lockBySeller
                    .computeIfAbsent(l.sellerId(), k -> new ArrayList<>())
                    .add(new StockApi.LockLine(
                            orderNoByGroup.get(groupByLine.get(l.lineKey())),
                            itemIds.get(l.lineKey()),
                            l.itemType().name(),
                            l.parentLineKey() == null ? null : itemIds.get(l.parentLineKey()),
                            l.offerId(),
                            l.productId(),
                            l.quantity(),
                            lr == null ? Money.zero() : lr.itemAmount(),
                            java.util.Set.of(),
                            null));
        }
        boolean lowStock = ctx.facts().lowStock;
        java.util.Set<String> droppedGiftKeys = new java.util.HashSet<>();
        Map<Long, String> lineKeyByItem = new HashMap<>();
        itemIds.forEach((k, v) -> lineKeyByItem.put(v, k));
        for (Map.Entry<Long, List<StockApi.LockLine>> e : lockBySeller.entrySet()) {
            StockApi.SourceAndLockResult res;
            try {
                StockApi.ShipToDto shipTo = receiver == null
                        ? null
                        : new StockApi.ShipToDto(receiver.zip(), receiver.state(), receiver.country());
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
                // 只缺赠品：营销 dropGift 释放份数，主商品照常下单（“赠品送完即止”），赠品行不落单
                for (StockApi.ShortageLine sl : res.giftShortages()) {
                    String key = lineKeyByItem.get(sl.itemId());
                    if (key != null) {
                        droppedGiftKeys.add(key);
                        promotion.dropGift(parentOrderNo, key);
                    }
                }
            }
        }

        // 落单
        Duration timeout = lowStock
                ? config.getDuration("trade.pay-timeout-low-stock", Duration.ofMinutes(5))
                : config.getDuration("trade.pay-timeout", Duration.ofMinutes(15));
        Instant payDeadline = now.plus(timeout);
        Map<Long, String> brands = brands(ctx);
        Map<String, PriceResult.GroupResult> groupResults = new HashMap<>();
        r.groups().forEach(g -> groupResults.put(g.groupKey(), g));

        ParentOrderRow p = new ParentOrderRow();
        p.id = ids.nextId();
        p.parentOrderNo = parentOrderNo;
        p.userId = userId;
        p.source = s.source() == CheckoutSource.BUY_NOW ? "BUY_NOW" : "CART";
        p.bizType = "NORMAL";
        List<Long> cartItemIds = s.input().lines().stream()
                .map(CheckoutSession.LineInput::cartItemId)
                .filter(Objects::nonNull)
                .toList();
        p.cartItemIds = cartItemIds.isEmpty() ? null : TradeJson.write(cartItemIds);
        p.currency = "USD";
        PriceResult.Totals t = r.totals();
        p.totalItemAmount = t.item().amount();
        p.totalDiscount = t.discount().plus(t.shippingDiscount()).amount();
        p.totalFreight = t.freight().amount();
        p.totalTax = t.tax().amount();
        p.totalRegulatoryFee = t.regulatoryFee().amount();
        p.totalPayAmount = t.pay().amount();
        p.taxEstimated = r.taxEstimated();
        p.payStatus = "UNPAID";
        p.payDeadline = LocalDateTime.ofInstant(payDeadline, ZoneOffset.UTC);
        p.closeRetryCount = 0;
        p.submitToken = submitToken;
        Map<String, String> identity = new LinkedHashMap<>();
        if (addressHash != null) {
            identity.put("addressHash", addressHash);
        }
        if (deviceHash != null) {
            identity.put("deviceHash", deviceHash);
        }
        p.riskIdentity = TradeJson.write(identity);
        p.addressChangeCount = 0;
        p.giftOrder = "true".equals(s.input().orderAttrs().get("plat.gift_order"));
        p.extAttrs = s.input().orderAttrs().isEmpty()
                ? null
                : TradeJson.write(s.input().orderAttrs());
        p.createdAt = nowDb;
        p.updatedAt = nowDb;
        p.version = 0;
        parents.insert(p);

        List<OrderLineBrief> briefs = new ArrayList<>();
        List<OrderCreated.AppliedDiscount> discounts = new ArrayList<>();
        Map<String, Map<String, String>> orderExtAttrs = new LinkedHashMap<>();
        for (SplitGroup g : ctx.groups()) {
            String orderNo = orderNoByGroup.get(g.groupKey());
            PriceResult.GroupResult gr = groupResults.get(g.groupKey());
            TradeOrderRow o = new TradeOrderRow();
            o.id = ids.nextId();
            o.orderNo = orderNo;
            o.parentOrderNo = parentOrderNo;
            o.userId = userId;
            o.sellerId = g.sellerId();
            OfferSnapshotView first = g.lineKeys().stream()
                    .map(k -> ctx.line(k)
                            .map(pl -> ctx.facts().offers.get(pl.offerId()))
                            .orElse(null))
                    .filter(Objects::nonNull)
                    .findFirst()
                    .orElse(null);
            o.shopId = first == null ? g.sellerId() : first.shopId();
            o.orderType = "NORMAL";
            o.fulfillmentType = g.fulfillmentType() == null ? "PHYSICAL" : g.fulfillmentType();
            o.billingMode = "ONE_TIME";
            o.splitKey = g.groupKey();
            o.warehouseId = g.warehouseId();
            o.deliveryBy = g.deliveryBy();
            o.shipMode = "PHYSICAL".equals(o.fulfillmentType) ? "CARRIER" : null;
            o.shippingMethod = g.shippingMethod();
            o.status = OrderStatus.WAIT_PAY.name();
            o.flowCode = BuiltinFlow.FLOW_CODE;
            o.orderFlowType = BuiltinFlow.orderFlowType(o.fulfillmentType, o.deliveryBy);
            o.flowVersion = BuiltinFlow.FLOW_VERSION;
            o.stage = BuiltinFlow.stageOf(OrderStatus.WAIT_PAY);
            o.stageEnteredAt = nowDb;
            o.currency = "USD";
            Money zero = Money.zero();
            o.itemAmount = (gr == null ? zero : gr.itemAmount()).amount();
            o.discountAmount = (gr == null ? zero : gr.discount()).amount();
            o.freightAmount = (gr == null ? zero : gr.freight()).amount();
            o.shippingDiscountAmount = (gr == null ? zero : gr.shippingDiscount()).amount();
            o.taxAmount = (gr == null ? zero : gr.tax()).amount();
            o.regulatoryFeeAmount = (gr == null ? zero : gr.regulatoryFee()).amount();
            o.payAmount = (gr == null ? zero : gr.payAmount()).amount();
            o.refundedAmount = BigDecimal.ZERO;
            o.taxEstimated = ctx.taxResult()
                    .map(tr ->
                            tr.groups().stream().anyMatch(gt -> gt.groupKey().equals(g.groupKey()) && gt.estimated()))
                    .orElse(false);
            o.receiverSnapshot = receiver == null ? null : TradeJson.write(receiver);
            o.addressVersion = 1;
            o.aftersaleStatus = "NONE";
            o.refundStatus = "NONE";
            com.yuanyuan.trade.domain.TradePricingFacts.Estimate est =
                    ctx.facts().estimates.get(g.groupKey());
            if (est != null) {
                o.promisedDeliveryFrom = est.earliest();
                o.promisedDeliveryTo = est.latest();
                if (est.shipBy() != null) {
                    // 承诺发货日的业务日末（America/Los_Angeles）；FulfillCommand.promisedShipBy 与 FTC 迟发判定用
                    o.promisedShipBy = LocalDateTime.ofInstant(
                            est.shipBy()
                                    .plusDays(1)
                                    .atStartOfDay(java.time.ZoneId.of("America/Los_Angeles"))
                                    .toInstant()
                                    .minusMillis(1),
                            ZoneOffset.UTC);
                }
            }
            Map<String, String> groupAttrs = s.input().groupAttrs().get(g.groupKey());
            o.extAttrs = groupAttrs == null || groupAttrs.isEmpty() ? null : TradeJson.write(groupAttrs);
            if (groupAttrs != null && !groupAttrs.isEmpty()) {
                orderExtAttrs.put(orderNo, groupAttrs);
            }
            o.createdAt = nowDb;
            o.updatedAt = nowDb;
            o.version = 0;
            orders.insert(o);
            lines.log(orderNo, null, OrderStatus.WAIT_PAY.name(), "CREATE", "BUYER", userId, null, nowDb);

            for (String key : g.lineKeys()) {
                if (droppedGiftKeys.contains(key)) {
                    continue;
                }
                PriceLine pl = ctx.line(key).orElseThrow();
                PriceResult.LineResult lr = lineResults.get(key);
                OfferSnapshotView os = ctx.facts().offers.get(pl.offerId());
                OrderItemRow it = new OrderItemRow();
                it.itemId = itemIds.get(key);
                it.orderNo = orderNo;
                it.sellerId = pl.sellerId();
                it.productId = pl.productId();
                it.offerId = pl.offerId();
                it.itemType = pl.itemType().name();
                it.parentItemId = pl.parentLineKey() == null ? null : itemIds.get(pl.parentLineKey());
                it.serviceMode = pl.serviceMode();
                it.giftPromotionId = pl.giftPromotionId();
                it.giftLineKey = pl.itemType() == ItemType.GIFT ? key : null;
                it.planId = pl.planId() == null ? 0L : pl.planId();
                it.lineKey = key;
                it.cartItemId = s.input()
                        .line(key)
                        .map(CheckoutSession.LineInput::cartItemId)
                        .orElse(null);
                it.title = os == null ? "Item " + pl.offerId() : CheckoutCalculator.title(os);
                it.image = os == null ? null : os.image();
                it.saleAttrs = os == null ? null : TradeJson.write(CheckoutCalculator.saleAttrs(os));
                it.productSnapshot = TradeJson.write(
                        os == null
                                ? new OrderSnapshots.ProductSnapshot(
                                        pl.productId(), 0, null, null, null, null, List.of(), 0)
                                : new OrderSnapshots.ProductSnapshot(
                                        os.productId(),
                                        os.familyId(),
                                        os.gtin(),
                                        brands.get(os.productId()),
                                        null,
                                        os.productType() == null
                                                ? null
                                                : os.productType().name(),
                                        CheckoutCalculator.saleAttrs(os),
                                        os.productVersion()));
                it.offerSnapshot = TradeJson.write(
                        os == null
                                ? new OrderSnapshots.OfferSnapshot(
                                        pl.offerId(),
                                        null,
                                        null,
                                        null,
                                        pl.fulfillmentType(),
                                        null,
                                        null,
                                        null,
                                        false,
                                        0,
                                        null,
                                        null)
                                : new OrderSnapshots.OfferSnapshot(
                                        os.offerId(),
                                        os.sellerSku(),
                                        os.condition() == null
                                                ? null
                                                : os.condition().name(),
                                        os.saleMode() == null
                                                ? null
                                                : os.saleMode().name(),
                                        os.fulfillmentType(),
                                        os.handlingDays(),
                                        os.warranty() == null
                                                ? null
                                                : os.warranty().name(),
                                        os.returnPolicy() == null
                                                ? null
                                                : os.returnPolicy().policyVersion(),
                                        os.giftOnly(),
                                        os.offerVersion(),
                                        os.weightLb(),
                                        hazmatClass(os)));
                it.afterSalePolicy = TradeJson.write(
                        os == null || os.returnPolicy() == null
                                ? new OrderSnapshots.AfterSalePolicy(0, false, false, null)
                                : new OrderSnapshots.AfterSalePolicy(
                                        os.returnPolicy().returnDays(),
                                        false,
                                        !os.returnPolicy().buyerPaysReturnShipping(),
                                        os.returnPolicy().policyVersion()));
                it.taxCode = pl.taxCode();
                it.unitPrice = lr.unitPrice().amount();
                it.regularPrice = lr.regularPrice().amount();
                it.priceSource = lr.priceSource() == null ? "LIST" : lr.priceSource();
                it.priceVersion = lr.priceVersion();
                it.quantity = pl.quantity().value();
                it.itemAmount = lr.itemAmount().amount();
                it.discountAmount = lr.discountAmount().amount();
                it.taxAmount = lr.taxAmount().amount();
                it.payAmount = lr.payAmount().amount();
                it.refundedAmount = BigDecimal.ZERO;
                it.refundedQuantity = BigDecimal.ZERO;
                it.currency = "USD";
                it.aftersaleStatus = "NONE";
                it.createdAt = nowDb;
                it.updatedAt = nowDb;
                it.version = 0;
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
        for (AmountDetail d : r.details()) {
            if (d.lineKey() != null && droppedGiftKeys.contains(d.lineKey())) {
                continue;
            }
            String groupKey = d.lineKey() != null ? groupByLine.get(d.lineKey()) : d.groupKey();
            String orderNo = orderNoByGroup.get(groupKey);
            if (orderNo == null) {
                continue;
            }
            AmountDetailRow row = new AmountDetailRow();
            row.id = ids.nextId();
            row.parentOrderNo = parentOrderNo;
            row.orderNo = orderNo;
            row.itemId = d.lineKey() == null ? null : itemIds.get(d.lineKey());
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
        sql.insertSaga(parentOrderNo, submitToken, userId, "", "DONE", nowDb);
        events.publishEvent(new OrderCreated(
                UUID.randomUUID().toString(),
                parentOrderNo,
                now,
                userId,
                p.source,
                cartItemIds,
                List.copyOf(orderNoByGroup.values()),
                briefs,
                discounts,
                t.pay(),
                payDeadline,
                s.input().orderAttrs(),
                orderExtAttrs));
        return new Placed(parentOrderNo, List.copyOf(orderNoByGroup.values()), t.pay(), payDeadline);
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

    /** 危险品等级：配送限制优先，其次合规信息（履约按它过滤承运服务）。 */
    static String hazmatClass(OfferSnapshotView os) {
        if (os.shipRestriction() != null && os.shipRestriction().hazmatClass() != null) {
            return os.shipRestriction().hazmatClass();
        }
        if (os.compliance() != null
                && os.compliance().hazmat() != null
                && os.compliance().hazmat().hazmat()) {
            return os.compliance().hazmat().hazmatClass();
        }
        return null;
    }
}
