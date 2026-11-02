package com.yuanyuan.trade.application.cart;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.events.trade.CartItemAdded;
import com.yuanyuan.events.trade.CartItemRemoved;
import com.yuanyuan.product.api.OfferInternalApi;
import com.yuanyuan.product.api.OfferInternalApi.OfferSnapshotView;
import com.yuanyuan.product.api.PriceQueryApi;
import com.yuanyuan.product.api.ProductBuyerApi;
import com.yuanyuan.product.api.VariantOption;
import com.yuanyuan.trade.api.CartAction;
import com.yuanyuan.trade.api.CartApi;
import com.yuanyuan.trade.api.TradeError;
import com.yuanyuan.trade.application.FieldWhitelist;
import com.yuanyuan.trade.application.limit.PurchaseLimitService;
import com.yuanyuan.trade.domain.OfferDisplay;
import com.yuanyuan.trade.domain.PriceWarnings;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 购物车（交易“服务接口”CartApi；专题“结算页与购物车组件化协议”§6；系统交互 §4.0）。登录与游客共用：一批操作在内存模型上按顺序执行，
 * 全部成功才写回（登录：本地事务；游客：Redis 比较 version）。版本语义：expectVersion 不一致不报错，按最新数据执行。
 * 加购只校验，不占库存、不锁券、不计限购。登录购物车加购同用户同 offer 5 分钟内只发一次 CartItemAdded。
 */
@Service
class CartService implements CartApi {

    static final int USER_MAX_LINES = 120;
    static final int GUEST_MAX_LINES = 50;
    /** capFlags 位 1：不可加购。 */
    static final long CAP_NO_CART = 1L << 1;

    private static final Duration ADDED_EVENT_WINDOW = Duration.ofMinutes(5);

    private final CartStores stores;
    private final CartCatalog catalog;
    private final CartViews views;
    private final FieldWhitelist whitelist;
    private final OfferInternalApi offers;
    private final ProductBuyerApi products;
    private final ApplicationEventPublisher events;
    private final StringRedisTemplate redis;
    private final TransactionTemplate tx;
    private final Clock clock;

    CartService(
            CartStores stores,
            CartCatalog catalog,
            CartViews views,
            FieldWhitelist whitelist,
            OfferInternalApi offers,
            ProductBuyerApi products,
            ApplicationEventPublisher events,
            StringRedisTemplate redis,
            TransactionTemplate tx,
            Clock clock) {
        this.stores = stores;
        this.catalog = catalog;
        this.views = views;
        this.whitelist = whitelist;
        this.offers = offers;
        this.products = products;
        this.events = events;
        this.redis = redis;
        this.tx = tx;
        this.clock = clock;
    }

    // ---------------------------------------------------------------- 读

    @Override
    public CartResult list(CartOwner owner) {
        validate(owner);
        CartModel m = load(owner);
        return views.build(owner.userId(), m, 0, List.of());
    }

    @Override
    public int count(CartOwner owner) {
        validate(owner);
        return load(owner).lines.size();
    }

    // ---------------------------------------------------------------- 加购

    @Override
    public CartResult add(CartOwner owner, AddCartItemCommand cmd) {
        validate(owner);
        requireQuantity(cmd.quantity());
        if (cmd.optionalServiceOfferIds() != null
                && !cmd.optionalServiceOfferIds().isEmpty()) {
            throw new BizException(TradeError.TRADE_CART_ACTION_UNSUPPORTED, "Add-on services aren't available yet.");
        }
        CartCatalog.Facts facts = catalog.load(List.of(cmd.offerId()));
        OfferSnapshotView o = facts.offers().get(cmd.offerId());
        String notAllowed = addVerdict(o, facts, cmd.offerId());
        if (notAllowed != null) {
            throw new BizException(TradeError.TRADE_CART_NOT_ALLOWED, notAllowed);
        }
        List<CartAdjustment> adjustments = new ArrayList<>();
        Mutation result = mutate(owner, (m, adj) -> {
            long plan = cmd.planId() == null ? 0 : cmd.planId();
            String attrKey = "";
            if (cmd.extAttrs() != null && !cmd.extAttrs().isEmpty()) {
                adj.add(new CartAdjustment(
                        null, "ATTR_DROPPED", "Item options aren't available yet and were removed."));
            }
            Optional<CartModel.Line> existing = m.find(cmd.offerId(), plan, "", attrKey);
            CartModel.Line line;
            if (existing.isPresent()) {
                line = existing.get();
                line.quantity = line.quantity.plus(cmd.quantity());
                adj.add(new CartAdjustment(line.lineKey, "MERGED", "Quantity updated in your cart."));
            } else {
                if (m.lines.size() >= maxLines(owner)) {
                    throw new BizException(TradeError.TRADE_CART_FULL);
                }
                line = new CartModel.Line();
                line.offerId = o.offerId();
                line.productId = o.productId();
                line.sellerId = o.sellerId();
                line.planId = plan;
                line.quantity = cmd.quantity();
                line.selected = true;
                line.addPrice = facts.prices().get(o.offerId()).unitPrice();
                line.createdAt = clock.instant();
                line.lineKey = owner.userId() == null ? CartModel.guestKey(line) : "new:" + UUID.randomUUID();
                m.lines.addFirst(line);
            }
            cap(owner, m, line, facts, adj);
            return line;
        });
        adjustments.addAll(result.adjustments());
        if (owner.userId() != null) {
            publishAdded(owner.userId(), result.line(), facts);
        }
        return views.build(owner.userId(), result.model(), 0, adjustments);
    }

    /** 加购判定：不存在、下架、不可售、gift_only、预售、能力位不可加购、无有效价、缺货 → 不可加购（返回面向买家的原因）。 */
    static String addVerdict(OfferSnapshotView o, CartCatalog.Facts facts, long offerId) {
        if (o == null) {
            return "This item is no longer available.";
        }
        if ((o.capFlags() & CAP_NO_CART) != 0) {
            return "This item can't be added to the cart.";
        }
        String reason = facts.invalidReason(offerId);
        if (reason == null) {
            return null;
        }
        return switch (reason) {
            case PriceWarnings.GIFT_ONLY -> "This item is only available as a gift.";
            case PriceWarnings.SALE_MODE_UNSUPPORTED -> "Pre-orders aren't supported yet.";
            case PriceWarnings.OUT_OF_STOCK -> "This item is out of stock.";
            default -> "This item is no longer available.";
        };
    }

    private void publishAdded(long userId, CartModel.Line line, CartCatalog.Facts facts) {
        Boolean first = redis.opsForValue()
                .setIfAbsent("trade:cart:added:" + userId + ":" + line.offerId, "1", ADDED_EVENT_WINDOW);
        if (!Boolean.TRUE.equals(first)) {
            return;
        }
        tx.executeWithoutResult(s -> events.publishEvent(new CartItemAdded(
                UUID.randomUUID().toString(),
                String.valueOf(userId),
                clock.instant(),
                userId,
                line.lineKey,
                line.offerId,
                line.productId,
                line.quantity,
                facts.prices().get(line.offerId).unitPrice())));
    }

    // ---------------------------------------------------------------- 操作列表

    @Override
    public CartResult applyActions(CartOwner owner, CartActionsCommand cmd) {
        validate(owner);
        if (cmd.actions() == null || cmd.actions().isEmpty()) {
            return views.build(owner.userId(), load(owner), cmd.requestSeq(), List.of());
        }
        List<CartModel.Line> removed = new ArrayList<>();
        List<String> removeReasons = new ArrayList<>();
        Mutation result = mutate(owner, (m, adj) -> {
            removed.clear();
            removeReasons.clear();
            Set<Long> offerIds = new HashSet<>();
            m.lines.forEach(l -> offerIds.add(l.offerId));
            for (CartAction a : cmd.actions()) {
                if (a instanceof CartAction.ChangeSku cs) {
                    offerIds.add(cs.newOfferId());
                }
            }
            CartCatalog.Facts facts = catalog.load(offerIds);
            for (CartAction a : cmd.actions()) {
                apply(owner, m, a, facts, adj, removed, removeReasons);
            }
            return null;
        });
        if (owner.userId() != null && !removed.isEmpty()) {
            tx.executeWithoutResult(s -> {
                for (int i = 0; i < removed.size(); i++) {
                    CartModel.Line l = removed.get(i);
                    events.publishEvent(new CartItemRemoved(
                            UUID.randomUUID().toString(),
                            String.valueOf(owner.userId()),
                            clock.instant(),
                            owner.userId(),
                            l.lineKey,
                            l.offerId,
                            removeReasons.get(i)));
                }
            });
        }
        return views.build(owner.userId(), result.model(), cmd.requestSeq(), result.adjustments());
    }

    private void apply(
            CartOwner owner,
            CartModel m,
            CartAction action,
            CartCatalog.Facts facts,
            List<CartAdjustment> adj,
            List<CartModel.Line> removed,
            List<String> removeReasons) {
        switch (action) {
            case CartAction.Select s -> keys(m, s.lineKeys()).forEach(l -> l.selected = true);
            case CartAction.Unselect s -> keys(m, s.lineKeys()).forEach(l -> l.selected = false);
            case CartAction.SelectShop s ->
                m.lines.stream().filter(l -> l.sellerId == s.sellerId()).forEach(l -> l.selected = s.selected());
            case CartAction.SelectAll s -> m.lines.forEach(l -> l.selected = s.selected());
            case CartAction.ChangeQty c -> {
                requireQuantity(c.quantity());
                CartModel.Line l = line(m, c.lineKey());
                l.quantity = c.quantity();
                cap(owner, m, l, facts, adj);
            }
            case CartAction.ChangeSku c -> changeSku(owner, m, c, facts, adj);
            case CartAction.ChangeServices c -> {
                line(m, c.lineKey());
                if (c.serviceOfferIds() != null && !c.serviceOfferIds().isEmpty()) {
                    throw new BizException(
                            TradeError.TRADE_CART_ACTION_UNSUPPORTED, "Add-on services aren't available yet.");
                }
            }
            case CartAction.ChangeLineAttrs c -> {
                line(m, c.lineKey());
                if (c.extAttrs() != null && !c.extAttrs().isEmpty()) {
                    adj.add(new CartAdjustment(
                            c.lineKey(), "ATTR_DROPPED", "Item options aren't available yet and were removed."));
                }
            }
            case CartAction.Remove r -> {
                for (CartModel.Line l : keys(m, r.lineKeys())) {
                    m.lines.remove(l);
                    removed.add(l);
                    removeReasons.add("BUYER");
                }
            }
            case CartAction.ClearInvalid c -> {
                for (CartModel.Line l : List.copyOf(m.lines)) {
                    if (facts.invalidReason(l.offerId) != null) {
                        m.lines.remove(l);
                        removed.add(l);
                        removeReasons.add("CLEARED");
                    }
                }
            }
            case CartAction.SetField f -> setField(m, f);
        }
    }

    private void changeSku(
            CartOwner owner, CartModel m, CartAction.ChangeSku c, CartCatalog.Facts facts, List<CartAdjustment> adj) {
        CartModel.Line l = line(m, c.lineKey());
        if (l.offerId == c.newOfferId()) {
            return;
        }
        OfferSnapshotView from = facts.offers().get(l.offerId);
        OfferSnapshotView to = facts.offers().get(c.newOfferId());
        if (to == null || from == null || to.familyId() != from.familyId() || to.sellerId() != from.sellerId()) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT, "Choose another option of the same item.");
        }
        String notAllowed = addVerdict(to, facts, to.offerId());
        if (notAllowed != null) {
            throw new BizException(TradeError.TRADE_CART_NOT_ALLOWED, notAllowed);
        }
        Optional<CartModel.Line> target = m.find(to.offerId(), l.planId, l.serviceKey, l.attrKey);
        if (target.isPresent()) {
            CartModel.Line t = target.get();
            t.quantity = t.quantity.plus(l.quantity);
            m.lines.remove(l);
            adj.add(new CartAdjustment(
                    t.lineKey, "MERGED", "This option is already in your cart; quantities were combined."));
            cap(owner, m, t, facts, adj);
            return;
        }
        l.offerId = to.offerId();
        l.productId = to.productId();
        l.addPrice = facts.prices().get(to.offerId()).unitPrice();
        if (owner.userId() == null) {
            l.lineKey = CartModel.guestKey(l);
        }
        cap(owner, m, l, facts, adj);
    }

    private void setField(CartModel m, CartAction.SetField f) {
        String path = f.path();
        whitelist.validate(path, f.value()).ifPresent(reason -> {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT, reason);
        });
        String value = f.value() == null ? "" : f.value();
        if (path.startsWith("cartAttrs.")) {
            String code = path.substring("cartAttrs.".length());
            if (value.isEmpty()) {
                m.cartAttrs.remove(code);
            } else {
                m.cartAttrs.put(code, value);
            }
            return;
        }
        if (path.startsWith("sellerAttrs.")) {
            String rest = path.substring("sellerAttrs.".length());
            int dot = rest.indexOf('.');
            String seller = rest.substring(0, dot);
            String code = rest.substring(dot + 1);
            Map<String, String> attrs = m.sellerAttrs.computeIfAbsent(seller, k -> new LinkedHashMap<>());
            if (value.isEmpty()) {
                attrs.remove(code);
                if (attrs.isEmpty()) {
                    m.sellerAttrs.remove(seller);
                }
            } else {
                attrs.put(code, value);
            }
            return;
        }
        throw new BizException(CommonError.COMMON_INVALID_ARGUMENT, "This field can't be changed.");
    }

    /** 按可售量与限购上限截断数量并记 QTY_CAPPED_STOCK / QTY_CAPPED_LIMIT；上限为 0 时保留数量，行显示为失效（缺货 / 限购已满）。 */
    private void cap(
            CartOwner owner, CartModel m, CartModel.Line l, CartCatalog.Facts facts, List<CartAdjustment> adj) {
        Quantity stockCap = facts.stockCap(l.offerId);
        PurchaseLimitService.LineVerdict v =
                catalog.limits(owner.userId(), List.of(l), facts).get(l.lineKey);
        Quantity limitCap = v == null ? null : v.maxPurchasable();
        // 同 offer 的其他行占用的单笔额度
        if (limitCap != null) {
            for (CartModel.Line other : m.lines) {
                if (other != l && other.offerId == l.offerId) {
                    limitCap = limitCap.minus(other.quantity);
                }
            }
        }
        boolean stockBinding = stockCap != null && (limitCap == null || stockCap.compareTo(limitCap) <= 0);
        Quantity max = stockBinding ? stockCap : limitCap;
        if (max == null || !max.isPositive() || l.quantity.compareTo(max) <= 0) {
            return;
        }
        l.quantity = max;
        adj.add(
                stockBinding
                        ? new CartAdjustment(
                                l.lineKey,
                                "QTY_CAPPED_STOCK",
                                "Only %s available. We've updated the quantity.".formatted(max))
                        : new CartAdjustment(
                                l.lineKey,
                                "QTY_CAPPED_LIMIT",
                                "Limit %s for this item. We've updated the quantity.".formatted(max)));
    }

    // ---------------------------------------------------------------- 换规格候选

    @Override
    public SpecOptionsView specOptions(CartOwner owner, String lineKey) {
        validate(owner);
        CartModel m = load(owner);
        CartModel.Line l = line(m, lineKey);
        List<OfferSnapshotView> current = offers.batchGetOfferSnapshot(List.of(l.offerId));
        if (current.isEmpty()) {
            return new SpecOptionsView(lineKey, 0, List.of());
        }
        OfferSnapshotView cur = current.getFirst();
        ProductBuyerApi.ProductDetailView detail = products.getProductDetail(cur.productId());
        List<Long> offerIds = new ArrayList<>();
        Map<Long, List<com.yuanyuan.trade.api.SaleAttr>> attrs = new LinkedHashMap<>();
        List<Long> productIds = new ArrayList<>();
        productIds.add(cur.productId());
        if (detail != null && detail.siblings() != null) {
            detail.siblings().stream()
                    .map(VariantOption::productId)
                    .filter(id -> id != cur.productId())
                    .forEach(productIds::add);
        }
        for (Long productId : productIds) {
            for (OfferSnapshotView o : offers.listOnShelfOffersByProduct(productId)) {
                if (o.sellerId() == cur.sellerId() && !o.giftOnly()) {
                    offerIds.add(o.offerId());
                    attrs.put(o.offerId(), OfferDisplay.saleAttrs(o));
                }
            }
        }
        CartCatalog.Facts facts = catalog.load(offerIds);
        List<SpecOptionView> options = new ArrayList<>();
        for (Long offerId : offerIds) {
            PriceQueryApi.EffectivePriceView p = facts.prices().get(offerId);
            String reason = facts.invalidReason(offerId);
            Quantity stockCap = facts.stockCap(offerId);
            options.add(new SpecOptionView(
                    offerId,
                    attrs.get(offerId),
                    p == null ? null : p.unitPrice(),
                    !PriceWarnings.OUT_OF_STOCK.equals(reason),
                    stockCap,
                    reason == null,
                    reason == null ? null : CartViews.reasonText(reason)));
        }
        options.sort(Comparator.comparing(SpecOptionView::offerId));
        return new SpecOptionsView(lineKey, cur.familyId(), options);
    }

    // ---------------------------------------------------------------- 游客合并

    @Override
    public CartResult mergeGuest(long userId, String guestCartToken) {
        if (guestCartToken == null || guestCartToken.isBlank()) {
            return list(new CartOwner(userId, null));
        }
        CartModel guest = stores.loadGuest(guestCartToken);
        CartOwner owner = new CartOwner(userId, null);
        if (guest.lines.isEmpty()) {
            stores.deleteGuest(guestCartToken);
            return list(owner);
        }
        Set<Long> offerIds = new HashSet<>();
        guest.lines.forEach(l -> offerIds.add(l.offerId));
        Mutation result = mutate(owner, (m, adj) -> {
            m.lines.forEach(l -> offerIds.add(l.offerId));
            CartCatalog.Facts facts = catalog.load(offerIds);
            // 按加购时间从新到旧并入；超出行数上限的保留最新
            List<CartModel.Line> incoming = new ArrayList<>(guest.lines);
            incoming.sort(
                    Comparator.comparing((CartModel.Line g) -> g.createdAt == null ? clock.instant() : g.createdAt)
                            .reversed());
            for (CartModel.Line g : incoming) {
                Optional<CartModel.Line> same = m.find(g.offerId, g.planId, g.serviceKey, g.attrKey);
                if (same.isPresent()) {
                    same.get().quantity = same.get().quantity.plus(g.quantity);
                    adj.add(new CartAdjustment(
                            same.get().lineKey, "MERGED", "Items from your guest cart were combined."));
                    cap(owner, m, same.get(), facts, adj);
                    continue;
                }
                if (m.lines.size() >= USER_MAX_LINES) {
                    adj.add(new CartAdjustment(
                            CartModel.guestKey(g), "LINES_OVER_LIMIT", "Your cart is full; some items weren't added."));
                    continue;
                }
                CartModel.Line l = g.copy();
                l.cartItemId = 0;
                l.lineKey = "new:" + UUID.randomUUID();
                m.lines.add(l);
                cap(owner, m, l, facts, adj);
            }
            // 购物车级参数以登录购物车为准
            guest.cartAttrs.forEach(m.cartAttrs::putIfAbsent);
            guest.sellerAttrs.forEach(m.sellerAttrs::putIfAbsent);
            return null;
        });
        stores.deleteGuest(guestCartToken);
        return views.build(userId, result.model(), 0, result.adjustments());
    }

    // ---------------------------------------------------------------- 写回

    private record Mutation(CartModel model, List<CartAdjustment> adjustments, CartModel.Line line) {}

    @FunctionalInterface
    private interface Mutator {
        CartModel.Line apply(CartModel model, List<CartAdjustment> adjustments);
    }

    private Mutation mutate(CartOwner owner, Mutator mutator) {
        if (owner.userId() != null) {
            return tx.execute(s -> {
                CartModel before = stores.loadUser(owner.userId());
                CartModel after = before.copy();
                List<CartAdjustment> adj = new ArrayList<>();
                CartModel.Line line = mutator.apply(after, adj);
                Map<String, CartModel.Line> temp = new LinkedHashMap<>();
                after.lines.stream().filter(l -> l.cartItemId == 0).forEach(l -> temp.put(l.lineKey, l));
                stores.saveUser(owner.userId(), before, after);
                return new Mutation(after, rekey(adj, temp), line);
            });
        }
        for (int attempt = 0; attempt < 5; attempt++) {
            CartModel before = stores.loadGuest(owner.guestCartToken());
            CartModel after = before.copy();
            List<CartAdjustment> adj = new ArrayList<>();
            CartModel.Line line = mutator.apply(after, adj);
            if (stores.saveGuest(owner.guestCartToken(), before, after)) {
                return new Mutation(after, adj, line);
            }
        }
        throw new BizException(CommonError.COMMON_CONFLICT, "Your cart was updated elsewhere. Please try again.");
    }

    /** 新行落库后行键从临时键改为 cart_item_id：调整记录同步改写。 */
    private static List<CartAdjustment> rekey(List<CartAdjustment> adj, Map<String, CartModel.Line> temp) {
        List<CartAdjustment> out = new ArrayList<>();
        for (CartAdjustment a : adj) {
            CartModel.Line l = a.lineKey() == null ? null : temp.get(a.lineKey());
            out.add(l == null ? a : new CartAdjustment(l.lineKey, a.code(), a.message()));
        }
        return out;
    }

    private CartModel load(CartOwner owner) {
        return owner.userId() != null ? stores.loadUser(owner.userId()) : stores.loadGuest(owner.guestCartToken());
    }

    private static int maxLines(CartOwner owner) {
        return owner.userId() != null ? USER_MAX_LINES : GUEST_MAX_LINES;
    }

    private static void validate(CartOwner owner) {
        if (owner == null
                || (owner.userId() == null
                        && (owner.guestCartToken() == null
                                || owner.guestCartToken().isBlank()))) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT, "A cart owner is required.");
        }
    }

    private static void requireQuantity(Quantity q) {
        if (q == null || !q.isPositive() || !q.isWhole()) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT, "Quantity must be a whole number greater than 0.");
        }
    }

    private static CartModel.Line line(CartModel m, String lineKey) {
        return m.line(lineKey).orElseThrow(() -> new BizException(TradeError.TRADE_CART_LINE_NOT_FOUND));
    }

    private static List<CartModel.Line> keys(CartModel m, List<String> lineKeys) {
        List<CartModel.Line> out = new ArrayList<>();
        for (String k : lineKeys == null ? List.<String>of() : lineKeys) {
            out.add(line(m, k));
        }
        return out;
    }
}
