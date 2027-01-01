package com.yuanyuan.trade.application.checkout;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.pricing.core.ItemType;
import com.yuanyuan.pricing.core.PriceLine;
import com.yuanyuan.pricing.core.PriceResult;
import com.yuanyuan.pricing.core.SplitGroup;
import com.yuanyuan.product.api.OfferInternalApi.OfferSnapshotView;
import com.yuanyuan.trade.api.CheckoutSource;
import com.yuanyuan.trade.api.OrderStatus;
import com.yuanyuan.trade.api.ReceiverSnapshot;
import com.yuanyuan.trade.domain.BuiltinFlow;
import com.yuanyuan.trade.domain.CheckoutSession;
import com.yuanyuan.trade.domain.OfferDisplay;
import com.yuanyuan.trade.domain.OrderSnapshots;
import com.yuanyuan.trade.domain.PayStatus;
import com.yuanyuan.trade.domain.SplitPlanner;
import com.yuanyuan.trade.domain.TradePriceContext;
import com.yuanyuan.trade.domain.TradePricingFacts;
import com.yuanyuan.trade.infrastructure.OrderItemRow;
import com.yuanyuan.trade.infrastructure.ParentOrderRow;
import com.yuanyuan.trade.infrastructure.TradeJson;
import com.yuanyuan.trade.infrastructure.TradeOrderRow;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 落单的行对象组装（从 {@link OrderPlacementService} 拆出的纯函数）：父单、子单、订单行。金额一律取计价结果（PriceResult），不在这里重新计算；
 * id 由调用方预先生成后传入。
 *
 * <p>金额口径（专题 04 §4.3）：父单 total_discount = 商品优惠 + 运费优惠；子单把商品优惠（discount_amount）与运费优惠
 * （shipping_discount_amount）分列；订单行 pay_amount = 行原价 − 行优惠 + 行税，是售后退款上限。金额字段 DECIMAL(18,2)，币种一期 USD。
 */
final class OrderRows {

    private OrderRows() {}

    static List<Long> cartItemIds(CheckoutSession s) {
        return s.input().lines().stream()
                .map(CheckoutSession.LineInput::cartItemId)
                .filter(Objects::nonNull)
                .toList();
    }

    /**
     * 去掉提交时被放弃的赠品行（只缺赠品，“赠品送完即止”）后的计价结果：行与行级明细删除，所在子单与父单合计扣除该行的
     * 商品金额、行优惠、行税与行实付，使子单 / 父单金额与落库的订单行、金额明细之和一致（iteration-4 #281）。
     * 子单级明细（运费、运费优惠、运费税、州规定费用）不动。赠品被等额 GIFT_PROMO 冲为 0、计税基数是优惠后净额 0，
     * 行实付通常为 0，所以应付不变；行税不为 0 时应付随之减少（金额变化不算价格变化，06-交易“提交订单”第 4 步）。
     */
    static PriceResult withoutLines(PriceResult r, java.util.Set<String> dropped) {
        if (dropped == null || dropped.isEmpty()) {
            return r;
        }
        Money zero = Money.zero(r.totals().pay().currency());
        Map<String, Money[]> byGroup = new LinkedHashMap<>();
        Money item = zero;
        Money discount = zero;
        Money tax = zero;
        Money pay = zero;
        List<PriceResult.LineResult> lines = new java.util.ArrayList<>();
        for (PriceResult.LineResult l : r.lines()) {
            if (!dropped.contains(l.lineKey())) {
                lines.add(l);
                continue;
            }
            Money[] acc = byGroup.computeIfAbsent(l.groupKey(), k -> new Money[] {zero, zero, zero, zero});
            acc[0] = acc[0].plus(l.itemAmount());
            acc[1] = acc[1].plus(l.discountAmount());
            acc[2] = acc[2].plus(l.taxAmount());
            acc[3] = acc[3].plus(l.payAmount());
            item = item.plus(l.itemAmount());
            discount = discount.plus(l.discountAmount());
            tax = tax.plus(l.taxAmount());
            pay = pay.plus(l.payAmount());
        }
        List<PriceResult.GroupResult> groups = new java.util.ArrayList<>();
        for (PriceResult.GroupResult g : r.groups()) {
            Money[] acc = byGroup.get(g.groupKey());
            groups.add(
                    acc == null
                            ? g
                            : new PriceResult.GroupResult(
                                    g.groupKey(),
                                    g.sellerId(),
                                    g.itemAmount().minus(acc[0]),
                                    g.discount().minus(acc[1]),
                                    g.freight(),
                                    g.shippingDiscount(),
                                    g.freightTax(),
                                    g.regulatoryFee(),
                                    g.tax().minus(acc[2]),
                                    g.payAmount().minus(acc[3])));
        }
        PriceResult.Totals t = r.totals();
        PriceResult.Totals totals = new PriceResult.Totals(
                t.item().minus(item),
                t.discount().minus(discount),
                t.freight(),
                t.shippingDiscount(),
                t.tax().minus(tax),
                t.regulatoryFee(),
                t.pay().minus(pay));
        List<com.yuanyuan.pricing.core.AmountDetail> details = r.details().stream()
                .filter(d -> d.lineKey() == null || !dropped.contains(d.lineKey()))
                .toList();
        return new PriceResult(
                r.mode(),
                List.copyOf(lines),
                List.copyOf(groups),
                totals,
                details,
                r.warnings(),
                r.taxCalculationIds(),
                r.taxEstimated(),
                r.quoteId(),
                r.promotionVersionDigest());
    }

    /** 父单：金额汇总取计价结果的合计（合计只来自明细之和，与子单之和一致）；风控身份（地址 / 设备哈希）供待付款配额回减与已付统计。 */
    static ParentOrderRow parent(
            long id,
            CheckoutSession s,
            PriceResult r,
            String parentOrderNo,
            String submitToken,
            String addressHash,
            String deviceHash,
            Instant payDeadline,
            LocalDateTime nowDb) {
        ParentOrderRow p = new ParentOrderRow();
        p.id = id;
        p.parentOrderNo = parentOrderNo;
        p.userId = s.userId();
        p.source = s.source() == CheckoutSource.BUY_NOW ? "BUY_NOW" : "CART";
        p.bizType = "NORMAL";
        List<Long> cartItemIds = cartItemIds(s);
        p.cartItemIds = cartItemIds.isEmpty() ? null : TradeJson.write(cartItemIds);
        p.currency = SiteContext.currencyCode();
        PriceResult.Totals t = r.totals();
        p.totalItemAmount = t.item().amount();
        p.totalDiscount = t.discount().plus(t.shippingDiscount()).amount();
        p.totalFreight = t.freight().amount();
        p.totalTax = t.tax().amount();
        p.totalRegulatoryFee = t.regulatoryFee().amount();
        p.totalPayAmount = t.pay().amount();
        p.taxEstimated = r.taxEstimated();
        p.payStatus = PayStatus.UNPAID.name();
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
        // 礼品单标记来自订单级属性 plat.gift_order（结算页 SET_FIELD 或购物车留言带入），落库供后续展示与履约使用
        p.giftOrder = "true".equals(s.input().orderAttrs().get("plat.gift_order"));
        p.extAttrs = s.input().orderAttrs().isEmpty()
                ? null
                : TradeJson.write(s.input().orderAttrs());
        p.createdAt = nowDb;
        p.updatedAt = nowDb;
        p.version = 0;
        return p;
    }

    /** 子单：一个拆单分组一张，金额取分组计价结果；流程与阶段来自内置流程，承诺送达 / 发货取 SPLIT 步骤的预计送达。 */
    static TradeOrderRow order(
            long id,
            CheckoutSession s,
            TradePriceContext ctx,
            SplitGroup g,
            PriceResult.GroupResult gr,
            String orderNo,
            String parentOrderNo,
            ReceiverSnapshot receiver,
            LocalDateTime nowDb) {
        TradeOrderRow o = new TradeOrderRow();
        o.id = id;
        o.orderNo = orderNo;
        o.parentOrderNo = parentOrderNo;
        o.userId = s.userId();
        o.sellerId = g.sellerId();
        OfferSnapshotView first = firstOffer(ctx, g);
        // 店铺取分组内第一个有快照的行；一期自营一个卖家一个店铺
        o.shopId = first == null ? g.sellerId() : first.shopId();
        o.orderType = "NORMAL";
        o.fulfillmentType = FulfillmentType.orPhysical(g.fulfillmentType());
        o.billingMode = "ONE_TIME";
        o.splitKey = g.groupKey();
        o.warehouseId = g.warehouseId();
        o.deliveryBy = g.deliveryBy();
        fillFlow(o, ctx, g, nowDb);
        fillAmounts(o, ctx, g, gr);
        o.receiverSnapshot = receiver == null ? null : TradeJson.write(receiver);
        o.addressVersion = 1;
        o.aftersaleStatus = "NONE";
        o.refundStatus = "NONE";
        fillPromise(o, ctx, g);
        Map<String, String> groupAttrs = s.input().groupAttrs().get(g.groupKey());
        o.extAttrs = groupAttrs == null || groupAttrs.isEmpty() ? null : TradeJson.write(groupAttrs);
        o.createdAt = nowDb;
        o.updatedAt = nowDb;
        o.version = 0;
        return o;
    }

    /** 分组内第一个有 offer 快照的行的快照（没有时为 null）。 */
    private static OfferSnapshotView firstOffer(TradePriceContext ctx, SplitGroup g) {
        return g.lineKeys().stream()
                .map(k -> ctx.line(k)
                        .map(pl -> ctx.facts().offers.get(pl.offerId()))
                        .orElse(null))
                .filter(Objects::nonNull)
                .findFirst()
                .orElse(null);
    }

    /** 子单的配送模式、配送方式、状态与内置流程、阶段。 */
    private static void fillFlow(TradeOrderRow o, TradePriceContext ctx, SplitGroup g, LocalDateTime nowDb) {
        // 一期实物一律快递（送装一体 PROVIDER_DELIVERY 未上线，SHIP_MODE 拆单维度恒不区分，变更 #81）
        boolean provider = g.lineKeys().stream().anyMatch(ctx.facts().providerDelivery::containsKey);
        o.shipMode =
                o.fulfillmentType == FulfillmentType.PHYSICAL ? (provider ? "PROVIDER_DELIVERY" : "CARRIER") : null;
        if (SplitPlanner.PICKUP.equals(g.shippingMethod())) {
            o.shipMode = "PICKUP";
            o.pickupStoreId = ctx.facts().pickup.store().storeId();
            o.pickupStoreName = ctx.facts().pickup.store().name();
        }
        if (SplitPlanner.INSTANT.equals(g.shippingMethod())) {
            var i = ctx.facts().instant.store();
            o.shipMode = SplitPlanner.INSTANT;
            o.instantSnapshot = TradeJson.write(
                    new OrderSnapshots.InstantDelivery(i.storeId(), i.name(), i.distanceMeters(), i.readyAt()));
        }
        boolean hasInstall = g.lineKeys().stream()
                .map(k -> ctx.line(k).orElse(null))
                .filter(Objects::nonNull)
                .anyMatch(pl -> pl.itemType() == ItemType.SERVICE);
        o.shippingMethod = g.shippingMethod();
        o.status = OrderStatus.WAIT_PAY.name();
        o.flowCode = BuiltinFlow.FLOW_CODE;
        o.orderFlowType = BuiltinFlow.orderFlowType(o.fulfillmentType, o.deliveryBy, hasInstall);
        o.flowVersion = BuiltinFlow.FLOW_VERSION;
        o.stage = BuiltinFlow.stageOf(OrderStatus.WAIT_PAY);
        o.stageEnteredAt = nowDb;
    }

    /** 子单金额取分组计价结果（没有时为 0），以及估算税标记与运费的价内税额、税率。 */
    private static void fillAmounts(TradeOrderRow o, TradePriceContext ctx, SplitGroup g, PriceResult.GroupResult gr) {
        o.currency = SiteContext.currencyCode();
        Money zero = Money.zero(SiteContext.currency());
        o.itemAmount = (gr == null ? zero : gr.itemAmount()).amount();
        o.discountAmount = (gr == null ? zero : gr.discount()).amount();
        o.freightAmount = (gr == null ? zero : gr.freight()).amount();
        o.shippingDiscountAmount = (gr == null ? zero : gr.shippingDiscount()).amount();
        o.taxAmount = (gr == null ? zero : gr.tax()).amount();
        o.regulatoryFeeAmount = (gr == null ? zero : gr.regulatoryFee()).amount();
        o.payAmount = (gr == null ? zero : gr.payAmount()).amount();
        o.refundedAmount = BigDecimal.ZERO;
        // 降级估算税的子单打标，支付后由税务补算任务重算（变更 iteration-2 #101）
        o.taxEstimated = ctx.taxResult()
                .map(tr -> tr.groups().stream().anyMatch(gt -> gt.groupKey().equals(g.groupKey()) && gt.estimated()))
                .orElse(false);
        // 价内含税（cn-#37）：运费的价内税额与税率
        ctx.taxResult()
                .flatMap(tr -> tr.groups().stream()
                        .filter(gt -> gt.groupKey().equals(g.groupKey()) && gt.includedFreight() != null)
                        .findFirst())
                .ifPresent(gt -> {
                    o.includedFreightTax = gt.includedFreight().tax().amount();
                    o.freightTaxRate = gt.includedFreight().rate();
                });
    }

    /** 冻结承诺送达区间与承诺发货时间（取 SPLIT 步骤的预计送达）。 */
    private static void fillPromise(TradeOrderRow o, TradePriceContext ctx, SplitGroup g) {
        // 承诺送达区间与承诺发货时间在下单时冻结（FTC 邮购规则按承诺发货时间考核；04-库存“仓库对其他领域的影响”合规行）
        TradePricingFacts.Estimate est = ctx.facts().estimates.get(g.groupKey());
        if (est != null) {
            o.promisedDeliveryFrom = est.earliest();
            o.promisedDeliveryTo = est.latest();
            if (est.shipBy() != null) {
                o.promisedShipBy = OrderSnapshotFactory.promisedShipBy(est.shipBy());
            }
        }
    }

    /** 订单行：单价与金额取计价行结果，商品 / offer / 售后政策快照在下单时冻结。 */
    static OrderItemRow item(
            long itemId,
            Long parentItemId,
            CheckoutSession s,
            TradePriceContext ctx,
            PriceLine pl,
            PriceResult.LineResult lr,
            String key,
            String orderNo,
            Map<Long, String> brands,
            Map<String, com.yuanyuan.config.api.ExtDefinitionView> defs,
            LocalDateTime nowDb) {
        OfferSnapshotView os = ctx.facts().offers.get(pl.offerId());
        OrderItemRow it = new OrderItemRow();
        it.itemId = itemId;
        it.orderNo = orderNo;
        it.sellerId = pl.sellerId();
        it.productId = pl.productId();
        it.offerId = pl.offerId();
        it.itemType = pl.itemType().name();
        it.parentItemId = parentItemId;
        it.serviceMode = pl.serviceMode();
        it.giftPromotionId = pl.giftPromotionId();
        it.giftLineKey = pl.itemType() == ItemType.GIFT ? key : null;
        it.planId = pl.planId() == null ? 0L : pl.planId();
        it.lineKey = key;
        it.cartItemId =
                s.input().line(key).map(CheckoutSession.LineInput::cartItemId).orElse(null);
        it.title = os == null ? "Item %d".formatted(pl.offerId()) : OfferDisplay.title(os);
        it.image = os == null ? null : os.image();
        it.saleAttrs = os == null ? null : TradeJson.write(OfferDisplay.saleAttrs(os));
        it.productSnapshot = OrderSnapshotFactory.productSnapshot(os, pl, brands);
        it.offerSnapshot = OrderSnapshotFactory.offerSnapshot(os, pl);
        it.afterSalePolicy = OrderSnapshotFactory.afterSalePolicy(os);
        // 下单快照，不可改：商品标签 + 商品属性 + 买家选择（买家优先；专题“模型扩展与打标”§7）
        Map<String, String> tagSnapshot = com.yuanyuan.trade.domain.LineAttrs.tagSnapshot(defs, os);
        Map<String, String> attrSnapshot = com.yuanyuan.trade.domain.LineAttrs.attrSnapshot(
                defs,
                os,
                s.input().line(key).map(CheckoutSession.LineInput::extAttrs).orElse(Map.of()));
        it.tags = tagSnapshot.isEmpty() ? null : TradeJson.write(tagSnapshot);
        it.extAttrs = attrSnapshot.isEmpty() ? null : TradeJson.write(attrSnapshot);
        it.taxCode = pl.taxCode();
        it.unitPrice = lr.unitPrice().amount();
        it.regularPrice = lr.regularPrice().amount();
        it.priceSource = lr.priceSource() == null ? "LIST" : lr.priceSource();
        it.priceVersion = lr.priceVersion();
        it.quantity = pl.quantity().value();
        it.itemAmount = lr.itemAmount().amount();
        it.discountAmount = lr.discountAmount().amount();
        it.taxAmount = lr.taxAmount().amount();
        // 价内含税（中国站 cn-#37）：含在价格里的税额与税率，供发票与报表；价外税站点为空
        ctx.taxResult().map(tr -> tr.includedByLine().get(key)).ifPresent(inc -> {
            it.includedTaxAmount = inc.tax().amount();
            it.taxRate = inc.rate();
        });
        it.payAmount = lr.payAmount().amount();
        it.refundedAmount = BigDecimal.ZERO;
        it.refundedQuantity = BigDecimal.ZERO;
        it.currency = SiteContext.currencyCode();
        it.aftersaleStatus = "NONE";
        it.createdAt = nowDb;
        it.updatedAt = nowDb;
        it.version = 0;
        return it;
    }
}
