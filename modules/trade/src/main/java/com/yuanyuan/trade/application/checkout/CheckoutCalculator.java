package com.yuanyuan.trade.application.checkout;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.inventory.api.StockApi;
import com.yuanyuan.pricing.core.AmountComponent;
import com.yuanyuan.pricing.core.AmountDetail;
import com.yuanyuan.pricing.core.ItemType;
import com.yuanyuan.pricing.core.PriceLine;
import com.yuanyuan.pricing.core.PriceResult;
import com.yuanyuan.pricing.core.PriceSnapshot;
import com.yuanyuan.pricing.core.PriceWarning;
import com.yuanyuan.pricing.core.PricingMode;
import com.yuanyuan.pricing.core.SplitGroup;
import com.yuanyuan.product.api.OfferInternalApi.OfferSnapshotView;
import com.yuanyuan.product.api.VariantAttr;
import com.yuanyuan.trade.api.ActionPermission;
import com.yuanyuan.trade.api.CheckoutApi.CheckoutLineView;
import com.yuanyuan.trade.api.CheckoutApi.CheckoutResult;
import com.yuanyuan.trade.api.CheckoutApi.CouponOptionView;
import com.yuanyuan.trade.api.CheckoutApi.DeliveryEstimateView;
import com.yuanyuan.trade.api.CheckoutApi.PriceChange;
import com.yuanyuan.trade.api.CheckoutApi.PromoCodeView;
import com.yuanyuan.trade.api.CheckoutApi.RiskChallenge;
import com.yuanyuan.trade.api.CheckoutApi.SplitGroupView;
import com.yuanyuan.trade.api.PriceBreakdownView;
import com.yuanyuan.trade.api.ReceiverSnapshot;
import com.yuanyuan.trade.api.SaleAttr;
import com.yuanyuan.trade.application.pricing.PricingService;
import com.yuanyuan.trade.domain.CheckoutSession;
import com.yuanyuan.trade.domain.CheckoutSnapshot;
import com.yuanyuan.trade.domain.PriceWarnings;
import com.yuanyuan.trade.domain.TradePriceContext;
import com.yuanyuan.trade.domain.TradePricingFacts;
import com.yuanyuan.trade.domain.TradePricingInput;
import com.yuanyuan.user.api.BuyerApi;
import com.yuanyuan.user.api.RiskApi;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 结算会话的一次计算（CONFIRM / SUBMIT 同一条流水线）：解析收货地址快照 → 计价 → 风控判定（RiskApi.assess SUBMIT_ORDER，带 lowStock）→
 * 组装领域结果 CheckoutResult（分组、金额、警告、变化、可执行操作）→ 签发新的 submitToken 与计价快照。分组键变化时，配送方式由同卖家、同履约类型的
 * 新分组继承并给出 GROUP_CHANGED。
 */
@Component
public class CheckoutCalculator {

    private static final Logger log = LoggerFactory.getLogger(CheckoutCalculator.class);

    private final PricingService pricing;
    private final BuyerApi buyers;
    private final RiskApi risk;
    private final Clock clock;

    CheckoutCalculator(PricingService pricing, BuyerApi buyers, RiskApi risk, Clock clock) {
        this.pricing = pricing;
        this.buyers = buyers;
        this.risk = risk;
        this.clock = clock;
    }

    /**
     * @param input 计算所用的输入（配送方式继承后可能被规范化，见 {@link #normalizedInput}）
     * @param token 本次签发的 submitToken
     */
    public record Calculation(
            CheckoutSession.Input input,
            CheckoutResult result,
            PricingService.Priced priced,
            CheckoutSnapshot snapshot,
            String token,
            ReceiverSnapshot receiver) {

        public CheckoutSession.Input normalizedInput() {
            return input;
        }
    }

    public Calculation compute(
            CheckoutSession s,
            CheckoutSession.Input input,
            PricingMode mode,
            String clientIp,
            TradePricingInput.TaxReuse reuse,
            CheckoutResult previous,
            List<PriceChange> notices,
            long requestSeq,
            long resultVersion) {
        return compute(s, input, mode, clientIp, reuse, previous, notices, requestSeq, resultVersion, null);
    }

    /**
     * @param knownVerdict 本会话已有的风控结论（刷新与操作复用，不重复计频）；为空时调 RiskApi.assess（创建会话与提交，每次新 requestId）
     */
    public Calculation compute(
            CheckoutSession s,
            CheckoutSession.Input input,
            PricingMode mode,
            String clientIp,
            TradePricingInput.TaxReuse reuse,
            CheckoutResult previous,
            List<PriceChange> notices,
            long requestSeq,
            long resultVersion,
            String knownVerdict) {
        ReceiverSnapshot receiver = receiver(s.userId(), input.addressId());
        PricingService.Priced priced = price(s, input, mode, clientIp, reuse, receiver);
        Map<String, String> inherited = inheritShipping(
                input.shippingByGroup(),
                priced.result().groups(),
                priced.context().groups(),
                previous);
        List<PriceChange> changes = new ArrayList<>(notices == null ? List.of() : notices);
        if (!inherited.equals(input.shippingByGroup())) {
            input = input.withShippingMap(inherited);
            priced = price(s, input, mode, clientIp, reuse, receiver);
        }
        RiskApi.RiskAssessment verdict =
                assess(s, input, clientIp, priced.context().facts().lowStock, receiver);
        String token = Hashes.randomToken();
        Instant now = clock.instant();
        CheckoutResult result =
                assemble(s, input, priced, receiver, verdict, token, previous, changes, requestSeq, resultVersion, now);
        CheckoutSnapshot snapshot = new CheckoutSnapshot(
                s.sid(),
                s.userId(),
                resultVersion,
                PriceSnapshot.from(priced.result(), priced.context().facts().taxInputDigest),
                priced.context().facts().taxResultForReuse,
                verdict == null
                        ? RiskApi.RiskVerdict.ALLOW.name()
                        : verdict.verdict().name(),
                now);
        return new Calculation(input, result, priced, snapshot, token, receiver);
    }

    private PricingService.Priced price(
            CheckoutSession s,
            CheckoutSession.Input input,
            PricingMode mode,
            String clientIp,
            TradePricingInput.TaxReuse reuse,
            ReceiverSnapshot receiver) {
        List<PriceLine> lines = new ArrayList<>();
        for (CheckoutSession.LineInput l : input.lines()) {
            lines.add(PricingService.line(l.lineKey(), l.offerId(), l.planId(), l.quantity()));
        }
        TradePricingInput in = new TradePricingInput(
                receiver,
                input.shippingByGroup(),
                input.promoCodes().isEmpty() ? null : input.promoCodes().getLast(),
                s.deviceId(),
                clientIp,
                reuse,
                input.couponMode(),
                input.itemCouponId(),
                input.shippingCouponId());
        return pricing.price(mode, s.userId(), lines, in);
    }

    /** 收货地址快照；地址为空返回空。email 取账号邮箱（变更 #24）。 */
    public ReceiverSnapshot receiver(long userId, Long addressId) {
        if (addressId == null) {
            return null;
        }
        BuyerApi.AddressSnapshot a = buyers.addressForOrder(userId, addressId);
        BuyerApi.BuyerView buyer = buyers.getBuyer(userId);
        BuyerApi.Address d = a.address();
        return new ReceiverSnapshot(
                d.receiverName(),
                d.phone(),
                buyer == null ? null : buyer.email(),
                d.line1(),
                d.line2(),
                d.city(),
                d.region(),
                d.postalCode(),
                d.country() == null ? "US" : d.country(),
                true,
                a.poBox(),
                a.military(),
                a.residential(),
                a.normalizedHash());
    }

    /** 默认地址（创建会话时地址为空）。 */
    public Long defaultAddress(long userId) {
        return buyers.listAddresses(userId).stream()
                .filter(BuyerApi.AddressView::isDefault)
                .map(BuyerApi.AddressView::id)
                .findFirst()
                .orElse(null);
    }

    private RiskApi.RiskAssessment assess(
            CheckoutSession s, CheckoutSession.Input input, String ip, boolean lowStock, ReceiverSnapshot receiver) {
        try {
            return risk.assess(new RiskApi.RiskAssessRequest(
                    java.util.UUID.randomUUID().toString(),
                    RiskApi.RiskScene.SUBMIT_ORDER,
                    "BUYER",
                    String.valueOf(s.userId()),
                    receiver == null ? null : receiver.email(),
                    input.addressId(),
                    ip,
                    s.deviceId(),
                    s.sid(),
                    Map.of(RiskApi.ATTR_LOW_STOCK, String.valueOf(lowStock))));
        } catch (RuntimeException e) {
            // 风控超时或不可用按 ALLOW 降级并告警（RiskApi 契约）
            log.warn(
                    "risk assess degraded to ALLOW: sid={}, error={}",
                    s.sid(),
                    e.getClass().getSimpleName());
            return null;
        }
    }

    /** 已不存在的分组键上的配送方式，由同卖家、同履约类型的新分组继承。 */
    static Map<String, String> inheritShipping(
            Map<String, String> chosen,
            List<PriceResult.GroupResult> groupResults,
            List<SplitGroup> groups,
            CheckoutResult previous) {
        Map<String, String> next = new LinkedHashMap<>();
        Set<String> current = new java.util.HashSet<>();
        groups.forEach(g -> current.add(g.groupKey()));
        for (Map.Entry<String, String> e : chosen.entrySet()) {
            if (current.contains(e.getKey())) {
                next.put(e.getKey(), e.getValue());
                continue;
            }
            if (previous == null) {
                continue;
            }
            SplitGroupView old = previous.groups().stream()
                    .filter(g -> g.groupKey().equals(e.getKey()))
                    .findFirst()
                    .orElse(null);
            if (old == null) {
                continue;
            }
            for (SplitGroup g : groups) {
                if (g.sellerId() == old.sellerId()
                        && Objects.equals(g.fulfillmentType(), old.fulfillmentType())
                        && !chosen.containsKey(g.groupKey())) {
                    next.putIfAbsent(g.groupKey(), e.getValue());
                }
            }
        }
        return next;
    }

    // ---------------------------------------------------------------- 组装

    private CheckoutResult assemble(
            CheckoutSession s,
            CheckoutSession.Input input,
            PricingService.Priced priced,
            ReceiverSnapshot receiver,
            RiskApi.RiskAssessment verdict,
            String token,
            CheckoutResult previous,
            List<PriceChange> changes,
            long requestSeq,
            long resultVersion,
            Instant now) {
        PriceResult r = priced.result();
        TradePriceContext ctx = priced.context();
        TradePricingFacts facts = ctx.facts();
        Money zero = Money.zero();
        Map<String, PriceResult.LineResult> lineResults = new LinkedHashMap<>();
        r.lines().forEach(l -> lineResults.put(l.lineKey(), l));
        Map<String, CheckoutSession.LineInput> inputs = new HashMap<>();
        input.lines().forEach(l -> inputs.put(l.lineKey(), l));

        List<PriceWarning> warnings = new ArrayList<>(r.warnings());
        boolean physical = ctx.lines().stream().anyMatch(l -> "PHYSICAL".equals(l.fulfillmentType()));
        if (physical && receiver == null) {
            warnings.add(PriceWarnings.of(PriceWarnings.ADDRESS_REQUIRED, null, "Please add a shipping address."));
        }
        if (verdict != null && verdict.verdict() == RiskApi.RiskVerdict.BLOCK) {
            warnings.add(new PriceWarning(
                    "RISK_BLOCKED", null, "We can't complete this request. Please contact support.", true));
        } else if (verdict != null
                && verdict.verdict() == RiskApi.RiskVerdict.CHALLENGE
                && verdict.challengeProvider() == null) {
            // 迭代 2 没有人机验证：按“稍后再试”提示，提交时拒绝（RISK_CHALLENGE_REQUIRED，变更 iteration-2 #72）
            warnings.add(new PriceWarning("RISK_CHALLENGE", null, "Too many attempts. Please try again later.", true));
        }

        List<SplitGroupView> groups = new ArrayList<>();
        List<ActionPermission> actions = new ArrayList<>();
        long goodsLines =
                ctx.lines().stream().filter(l -> l.itemType() == ItemType.GOODS).count();
        Map<String, PriceResult.GroupResult> groupResults = new HashMap<>();
        r.groups().forEach(g -> groupResults.put(g.groupKey(), g));
        List<SplitGroup> splitGroups = ctx.groups().isEmpty()
                ? List.of(new SplitGroup(
                        "G-ALL",
                        ctx.lines().isEmpty() ? 0 : ctx.lines().getFirst().sellerId(),
                        "PHYSICAL",
                        null,
                        null,
                        null,
                        null,
                        null,
                        ctx.lines().stream().map(PriceLine::lineKey).toList()))
                : ctx.groups();
        for (SplitGroup g : splitGroups) {
            List<CheckoutLineView> lines = new ArrayList<>();
            for (String key : g.lineKeys()) {
                PriceLine pl = ctx.line(key).orElse(null);
                PriceResult.LineResult lr = lineResults.get(key);
                if (pl == null || lr == null) {
                    continue;
                }
                OfferSnapshotView o = facts.offers.get(pl.offerId());
                CheckoutSession.LineInput in = inputs.get(key);
                Quantity max = facts.maxPurchasable.get(key);
                lines.add(new CheckoutLineView(
                        key,
                        pl.itemType(),
                        pl.parentLineKey(),
                        pl.offerId(),
                        pl.productId(),
                        o == null ? null : title(o),
                        o == null ? null : o.image(),
                        o == null ? List.of() : saleAttrs(o),
                        lr.unitPrice(),
                        lr.regularPrice(),
                        pl.quantity(),
                        lr.itemAmount(),
                        lr.discountAmount(),
                        lr.taxAmount(),
                        lr.payAmount(),
                        max,
                        in == null || in.extAttrs() == null ? Map.of() : in.extAttrs()));
                if (pl.itemType() == ItemType.GOODS) {
                    Map<String, Object> c = new LinkedHashMap<>();
                    c.put("min", 1);
                    if (max != null) {
                        c.put("maxQuantity", max.value().intValue());
                    }
                    actions.add(new ActionPermission("CHANGE_QTY", key, true, null, c));
                    actions.add(new ActionPermission("CHANGE_SKU", key, true, null, Map.of()));
                    actions.add(
                            goodsLines > 1
                                    ? new ActionPermission("REMOVE_LINE", key, true, null, Map.of())
                                    : new ActionPermission(
                                            "REMOVE_LINE", key, false, "At least one item is required.", Map.of()));
                }
            }
            PriceResult.GroupResult gr = groupResults.get(g.groupKey());
            List<String> options = facts.shippingOptions.getOrDefault(g.groupKey(), List.of());
            boolean needsShipping = "PHYSICAL".equals(g.fulfillmentType());
            TradePricingFacts.Estimate est = facts.estimates.get(g.groupKey());
            StockApi.WarehouseBrief w = g.warehouseId() == null ? null : facts.warehouses.get(g.warehouseId());
            groups.add(new SplitGroupView(
                    g.groupKey(),
                    g.sellerId(),
                    null,
                    g.fulfillmentType(),
                    g.deliveryBy(),
                    w == null ? null : "Ships from " + w.state(),
                    needsShipping,
                    options,
                    g.shippingMethod(),
                    gr == null ? zero : gr.freight(),
                    est == null ? null : new DeliveryEstimateView(est.earliest(), est.latest(), est.beforeCutoff()),
                    lines));
            if (needsShipping && !options.isEmpty()) {
                actions.add(new ActionPermission("SET_SHIPPING", g.groupKey(), true, null, Map.of("options", options)));
            }
            actions.add(new ActionPermission(
                    "SET_FIELD",
                    "groupAttrs." + g.groupKey() + ".plat.delivery_note",
                    true,
                    null,
                    Map.of("maxLength", 240)));
        }
        actions.add(new ActionPermission("SET_ADDRESS", "address", true, null, Map.of()));
        actions.add(new ActionPermission("APPLY_PROMO_CODE", "promoCode", true, null, Map.of()));
        for (String code : input.promoCodes()) {
            actions.add(new ActionPermission("REMOVE_PROMO_CODE", code, true, null, Map.of()));
        }
        actions.add(new ActionPermission(
                "SET_FIELD", "orderAttrs.plat.gift_order", true, null, Map.of("valueType", "BOOL")));
        actions.add(new ActionPermission(
                "SET_FIELD", "orderAttrs.plat.gift_message", true, null, Map.of("maxLength", 240)));
        List<CouponOptionView> couponOptions = couponOptions(facts.quoteResult);
        for (CouponOptionView o : couponOptions) {
            if (o.selected()) {
                actions.add(new ActionPermission("REMOVE_COUPON", String.valueOf(o.couponId()), true, null, Map.of()));
            } else {
                actions.add(new ActionPermission(
                        "APPLY_COUPON", String.valueOf(o.couponId()), o.usable(), o.unusableReason(), Map.of()));
            }
        }
        actions.add(new ActionPermission(
                "SET_COUPON_MODE",
                "coupon",
                true,
                null,
                Map.of(
                        "mode",
                        input.couponMode() == null ? "AUTO" : input.couponMode().name())));
        for (String unsupported : List.of("SELECT_GIFT", "TOGGLE_SERVICE", "HOLD_SLOT")) {
            actions.add(new ActionPermission(unsupported, "*", false, "Not available yet.", Map.of()));
        }

        PriceBreakdownView price = breakdown(r, ctx);
        List<PromoCodeView> promoCodes = new ArrayList<>();
        for (String code : input.promoCodes()) {
            TradePricingFacts.PromoOutcome o = facts.promoOutcomes.get(code);
            promoCodes.add(new PromoCodeView(
                    code, o != null && o.valid(), o == null ? "This code isn't valid." : o.message()));
        }
        changes.addAll(diff(previous, groups, price));
        RiskChallenge challenge = verdict != null
                        && verdict.verdict() == RiskApi.RiskVerdict.CHALLENGE
                        && verdict.challengeProvider() != null
                ? new RiskChallenge(verdict.challengeProvider(), null)
                : null;
        return new CheckoutResult(
                s.sid(),
                s.source(),
                resultVersion,
                now.plus(CheckoutStore.SESSION_TTL),
                token,
                input.addressId(),
                receiver,
                groups,
                price,
                couponOptions,
                promoCodes,
                warnings,
                challenge,
                requestSeq,
                changes,
                actions);
    }

    /** 营销券候选（商品券在前、运费券在后）；优惠码兑换前的虚拟券不列出（在优惠码组件展示）。 */
    static List<CouponOptionView> couponOptions(com.yuanyuan.promotion.api.PromotionCalcApi.QuoteResult q) {
        List<CouponOptionView> out = new ArrayList<>();
        if (q == null) {
            return out;
        }
        com.yuanyuan.promotion.api.PromotionCalcApi.Selection chosen = q.chosen();
        List<com.yuanyuan.promotion.api.PromotionCalcApi.CouponOption> all = new ArrayList<>();
        if (q.couponOptions() != null) {
            all.addAll(q.couponOptions());
        }
        if (q.shippingCouponOptions() != null) {
            all.addAll(q.shippingCouponOptions());
        }
        for (com.yuanyuan.promotion.api.PromotionCalcApi.CouponOption o : all) {
            if (o.couponId() == null) {
                continue;
            }
            boolean selected = chosen != null
                    && (o.couponId().equals(chosen.couponId()) || o.couponId().equals(chosen.shippingCouponId()));
            out.add(new CouponOptionView(
                    o.couponId(),
                    o.name(),
                    o.expectedDiscount() == null ? Money.zero() : o.expectedDiscount(),
                    selected,
                    o.usable(),
                    unusableText(o)));
        }
        return out;
    }

    static String unusableText(com.yuanyuan.promotion.api.PromotionCalcApi.CouponOption o) {
        if (o.reason() == null) {
            return null;
        }
        return switch (o.reason()) {
            case THRESHOLD_NOT_MET ->
                o.shortfall() != null && o.shortfall().isPositive()
                        ? "Spend $" + o.shortfall().toPlainString() + " more to use this coupon."
                        : "Your order doesn't meet the minimum spend.";
            case OUT_OF_SCOPE -> "Not valid for items in your order.";
            case NOT_STACKABLE_WITH_PROMOTION ->
                "Can't be combined with the current promotion; using it replaces that discount.";
            case NOT_STARTED -> "This coupon isn't active yet.";
            case EXPIRED -> "This coupon has expired.";
            case LOCKED_BY_OTHER_ORDER -> "This coupon is being used by another order.";
        };
    }

    static PriceBreakdownView breakdown(PriceResult r, TradePriceContext ctx) {
        Money orderPromo = Money.zero();
        Money coupon = Money.zero();
        for (AmountDetail d : r.details()) {
            if (d.component() == AmountComponent.ORDER_PROMO
                    || d.component() == AmountComponent.GIFT_PROMO
                    || d.component() == AmountComponent.ITEM_PROMO) {
                orderPromo = orderPromo.minus(d.amount());
            } else if (d.component() == AmountComponent.COUPON) {
                coupon = coupon.minus(d.amount());
            }
        }
        Money saved = r.totals().discount().plus(r.totals().shippingDiscount());
        for (PriceLine l : ctx.lines()) {
            if (l.regularPrice() != null
                    && l.unitPrice() != null
                    && l.regularPrice().greaterThan(l.unitPrice())
                    && l.itemType() == ItemType.GOODS) {
                saved = saved.plus(
                        l.regularPrice().minus(l.unitPrice()).times(l.quantity().value()));
            }
        }
        PriceResult.Totals t = r.totals();
        return new PriceBreakdownView(
                t.item(),
                orderPromo,
                coupon,
                t.freight(),
                t.shippingDiscount(),
                t.tax(),
                t.regulatoryFee(),
                t.pay(),
                saved);
    }

    /** 与上次计算相比的变化：运费、税、分组、单价。 */
    static List<PriceChange> diff(CheckoutResult previous, List<SplitGroupView> groups, PriceBreakdownView price) {
        List<PriceChange> out = new ArrayList<>();
        if (previous == null) {
            return out;
        }
        Map<String, SplitGroupView> old = new HashMap<>();
        previous.groups().forEach(g -> old.put(g.groupKey(), g));
        boolean groupChanged =
                groups.size() != old.size() || groups.stream().anyMatch(g -> !old.containsKey(g.groupKey()));
        if (groupChanged) {
            out.add(new PriceChange("GROUP_CHANGED", null, "Your items have been regrouped for shipping.", null));
        }
        for (SplitGroupView g : groups) {
            SplitGroupView o = old.get(g.groupKey());
            if (o != null
                    && o.freight() != null
                    && g.freight() != null
                    && !o.freight().equals(g.freight())) {
                Money delta = g.freight().minus(o.freight());
                out.add(new PriceChange(
                        "FREIGHT_CHANGED",
                        null,
                        "Shipping "
                                + (delta.isPositive()
                                        ? "+$" + delta.toPlainString()
                                        : "-$" + delta.negate().toPlainString()),
                        delta));
            }
            if (o != null) {
                Map<String, CheckoutLineView> oldLines = new HashMap<>();
                o.lines().forEach(l -> oldLines.put(l.lineKey(), l));
                for (CheckoutLineView l : g.lines()) {
                    CheckoutLineView ol = oldLines.get(l.lineKey());
                    if (ol != null
                            && ol.offerId() == l.offerId()
                            && ol.unitPrice() != null
                            && !ol.unitPrice().equals(l.unitPrice())) {
                        out.add(new PriceChange(
                                "PRICE_CHANGED",
                                l.lineKey(),
                                "The price of this item has changed.",
                                l.unitPrice().minus(ol.unitPrice())));
                    }
                }
            }
        }
        if (previous.price() != null
                && previous.price().tax() != null
                && !previous.price().tax().equals(price.tax())) {
            out.add(new PriceChange(
                    "TAX_CHANGED",
                    null,
                    "Sales tax updated.",
                    price.tax().minus(previous.price().tax())));
        }
        return out;
    }

    static String title(OfferSnapshotView o) {
        return o.titleSuffix() == null || o.titleSuffix().isBlank() ? o.title() : o.title() + " " + o.titleSuffix();
    }

    static List<SaleAttr> saleAttrs(OfferSnapshotView o) {
        List<SaleAttr> out = new ArrayList<>();
        if (o.variantAttrs() != null) {
            for (VariantAttr a : o.variantAttrs()) {
                out.add(new SaleAttr("", a.value()));
            }
        }
        return out;
    }
}
