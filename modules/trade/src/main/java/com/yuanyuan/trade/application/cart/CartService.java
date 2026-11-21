package com.yuanyuan.trade.application.cart;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.events.trade.CartItemAdded;
import com.yuanyuan.events.trade.CartItemRemoved;
import com.yuanyuan.product.api.OfferInternalApi;
import com.yuanyuan.product.api.OfferInternalApi.OfferSnapshotView;
import com.yuanyuan.product.api.OfferServiceView;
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
import com.yuanyuan.trade.domain.ServiceSelection;
import com.yuanyuan.trade.domain.TradeKeys;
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
 *
 * <p>链路位置：<b>购物车（本类）</b> → 结算会话（CheckoutService.createSession 复制勾选行）→ 计价管线 → 下单 → 支付；
 * 下单成功后由 OrderCreated 事件按 cart_item_id 删除本次结算的行（不是支付后删，06-交易“提交订单”第 8 步）。
 *
 * <p>处理模型：{@code mutate} 读出 {@link CartModel}（内存模型）→ 复制一份 → 操作在副本上按顺序执行 → {@link CartStores} 按差异写回。
 * 任一操作抛异常则整批不写回。数量在每次变化后由 {@code cap} 按可售量与限购截断（截断而不是报错，记 adjustments 告知买家）。
 * 行状态（失效原因）、合计与优惠由 {@link CartViews} 用 CART 模式计价得出，与 PriceCalcApi.cart 同一引擎（不算运费与税）。
 *
 * <p>并发：游客购物车用 Redis Lua 比较 version 写回；登录购物车在本地事务内读改写，写回的第一条语句按读到的 cart_meta.version
 * 条件递增（影响 0 行即被并发修改，整个事务回滚）。两者冲突时都重读重试，最多 5 次，仍冲突返回 COMMON_CONFLICT（iteration-4 #284）。
 * 前端另靠 version 丢弃过期响应。
 *
 * <p>事件：CartItemAdded / CartItemRemoved 在购物车写回事务之后另开短事务发布（Spring Modulith 事件发布登记），供营销 / 通知等外围使用；
 * 加购事件以 Redis SETNX trade:cart:added:{userId}:{offerId}（5 分钟）去重。
 */
@Service
class CartService implements CartApi {

    static final int USER_MAX_LINES = 120;
    static final int GUEST_MAX_LINES = 50;
    /** 购物车写回冲突时的最多尝试次数（登录与游客相同）。 */
    static final int MAX_ATTEMPTS = 5;
    /** 等待别的请求完成游客购物车合并的上限与轮询间隔。 */
    static final Duration MERGE_WAIT = Duration.ofSeconds(3);

    static final Duration MERGE_POLL = Duration.ofMillis(50);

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

    private final com.yuanyuan.config.api.ExtDefinitionQueryApi extDefinitions;
    private final com.yuanyuan.spi.runtime.ext.ExtensionExecutor extensions;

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
            Clock clock,
            com.yuanyuan.config.api.ExtDefinitionQueryApi extDefinitions,
            com.yuanyuan.spi.runtime.ext.ExtensionExecutor extensions) {
        this.extDefinitions = extDefinitions;
        this.extensions = extensions;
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

    /**
     * 加购：先按商品快照、有效价与库存做不可加购判定（{@link #addVerdict}），再在购物车中合并或新建行。
     * 合并键为 offer + 方案 + 服务 + 行参数（一期服务与行参数未启用，恒为空）；合并后同样按可售量与限购截断。
     * 新行插到最前（购物车按加购时间倒序展示）；登录购物车的新行先用临时键 "new:UUID"，落库后改为 cart_item_id。
     */
    @Override
    public CartResult add(CartOwner owner, AddCartItemCommand cmd) {
        validate(owner);
        requireQuantity(cmd.quantity());
        CartCatalog.Facts facts = catalog.load(List.of(cmd.offerId()));
        OfferSnapshotView o = facts.offers().get(cmd.offerId());
        MessageText notAllowed = addVerdict(o, facts, cmd.offerId());
        if (notAllowed != null) {
            throw new BizException(TradeError.TRADE_CART_NOT_ALLOWED, notAllowed);
        }
        // 同一商品可按不同服务组合分行（买家端“一台加安装、一台不加”）；合并键含服务组合
        List<Long> services = ServiceSelection.normalize(
                o.services() == null ? List.of() : o.services(),
                cmd.optionalServiceOfferIds() == null ? List.of() : cmd.optionalServiceOfferIds());
        String serviceKey = TradeKeys.serviceKey(services);
        List<CartAdjustment> adjustments = new ArrayList<>();
        Mutation result = mutate(owner, (m, adj) -> {
            long plan = cmd.planId() == null ? 0 : cmd.planId();
            // 买家选择的扩展属性（CartAddCheckExt）：校验取值，attr_key 参与行身份
            Map<String, String> attrs =
                    com.yuanyuan.trade.domain.LineAttrs.requireValid(extDefinitions.all(), o, cmd.extAttrs());
            String attrKey = TradeKeys.attrKey(attrs);
            Optional<CartModel.Line> existing = m.find(cmd.offerId(), plan, serviceKey, attrKey);
            CartModel.Line line;
            if (existing.isPresent()) {
                line = existing.get();
                line.quantity = line.quantity.plus(cmd.quantity());
                adj.add(CartAdjustment.keyed(line.lineKey, "MERGED", MessageText.of("cart.adjustment.MERGED")));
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
                line.serviceOfferIds = services;
                line.serviceKey = serviceKey;
                line.extAttrs = attrs;
                line.attrKey = attrKey;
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

    /**
     * 加购判定：不存在、下架、不可售、gift_only、预售、能力位不可加购、无有效价、缺货 → 不可加购（返回面向买家的原因的 key，
     * TRADE_CART_NOT_ALLOWED 的变体，提示文案 I18N 第二阶段 · 交易 iteration-4 #290）。
     */
    MessageText addVerdict(OfferSnapshotView o, CartCatalog.Facts facts, long offerId) {
        if (o == null) {
            return MessageText.variant(TradeError.TRADE_CART_NOT_ALLOWED, "unavailable");
        }
        // CartAddCheckExt：能力位等扩展校验先于状态判定（专题“模型扩展与打标”§9.3）
        List<MessageText> rejected = extensions.all(
                com.yuanyuan.trade.domain.ext.CartAddCheckExt.class,
                com.yuanyuan.trade.domain.LineAttrs.context(o, Map.of()),
                c -> c.check(o));
        if (!rejected.isEmpty()) {
            return rejected.getFirst();
        }
        String reason = facts.invalidReason(offerId);
        if (reason == null) {
            return null;
        }
        return switch (reason) {
            case PriceWarnings.GIFT_ONLY -> MessageText.variant(TradeError.TRADE_CART_NOT_ALLOWED, "giftOnly");
            case PriceWarnings.SALE_MODE_UNSUPPORTED ->
                MessageText.variant(TradeError.TRADE_CART_NOT_ALLOWED, "preOrder");
            case PriceWarnings.OUT_OF_STOCK -> MessageText.variant(TradeError.TRADE_CART_NOT_ALLOWED, "outOfStock");
            default -> MessageText.variant(TradeError.TRADE_CART_NOT_ALLOWED, "unavailable");
        };
    }

    /** 发 CartItemAdded：同一用户同一 offer 5 分钟内只发一次（防止反复加减数量刷事件）；只对登录用户发。 */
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
                facts.prices().get(line.offerId).unitPrice(),
                BizCoded.NONE)));
    }

    // ---------------------------------------------------------------- 操作列表

    /**
     * 执行一批类型化操作（专题 09 §6）：勾选、改数量、换规格、删除、清理失效、购物车级字段等，同批在一个写回内完成。
     * 版本语义：不比较 expectVersion，总是基于最新数据执行（购物车操作本身是幂等或可叠加的，前端按返回版本丢弃旧响应）。
     * 被删除的行（买家删除 / 清理失效）发 CartItemRemoved。
     */
    @Override
    public CartResult applyActions(CartOwner owner, CartActionsCommand cmd) {
        validate(owner);
        if (cmd.actions() == null || cmd.actions().isEmpty()) {
            return views.build(owner.userId(), load(owner), cmd.requestSeq(), List.of());
        }
        List<CartModel.Line> removed = new ArrayList<>();
        List<String> removeReasons = new ArrayList<>();
        Mutation result = mutate(owner, (m, adj) -> {
            // 游客购物车写回冲突时 mutate 会重放本 lambda，先清空上一次尝试的累积结果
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
                            removeReasons.get(i),
                            BizCoded.NONE));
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
            case CartAction.ChangeServices c -> changeServices(owner, m, c, facts, adj);
            case CartAction.ChangeLineAttrs c -> {
                changeLineAttrs(owner, m, c, facts, adj);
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

    /**
     * 换规格：只限同产品族、同卖家；目标规格须可加购。目标规格已在购物车（同方案 / 服务 / 参数）则合并数量并删除当前行（MERGED）；
     * 否则原地替换 offer 并按新规格刷新加购价（降价提示以换规格时的价格为基准）。游客行键由内容派生，需要重算。
     */
    private void changeSku(
            CartOwner owner, CartModel m, CartAction.ChangeSku c, CartCatalog.Facts facts, List<CartAdjustment> adj) {
        CartModel.Line l = line(m, c.lineKey());
        if (l.offerId == c.newOfferId()) {
            return;
        }
        OfferSnapshotView from = facts.offers().get(l.offerId);
        OfferSnapshotView to = facts.offers().get(c.newOfferId());
        if (to == null || from == null || to.familyId() != from.familyId() || to.sellerId() != from.sellerId()) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "trade.sameItemOption"));
        }
        MessageText notAllowed = addVerdict(to, facts, to.offerId());
        if (notAllowed != null) {
            throw new BizException(TradeError.TRADE_CART_NOT_ALLOWED, notAllowed);
        }
        // 保留新规格同样支持的买家属性，不支持的移除并提示（专题“模型扩展与打标”§7）
        Map<String, String> kept =
                com.yuanyuan.trade.domain.LineAttrs.retainSupported(extDefinitions.all(), to, l.extAttrs);
        if (kept.size() != l.extAttrs.size()) {
            adj.add(CartAdjustment.keyed(l.lineKey, "ATTR_DROPPED", MessageText.of("cart.adjustment.ATTR_DROPPED")));
        }
        l.extAttrs = kept;
        l.attrKey = TradeKeys.attrKey(kept);
        Optional<CartModel.Line> target = m.find(to.offerId(), l.planId, l.serviceKey, l.attrKey);
        if (target.isPresent()) {
            CartModel.Line t = target.get();
            t.quantity = t.quantity.plus(l.quantity);
            m.lines.remove(l);
            adj.add(CartAdjustment.keyed(t.lineKey, "MERGED", MessageText.of("cart.adjustment.MERGED.option")));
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

    /** ChangeLineAttrs：修改后与已有行的 attr_key 相同则合并。 */
    private void changeLineAttrs(
            CartOwner owner,
            CartModel m,
            CartAction.ChangeLineAttrs c,
            CartCatalog.Facts facts,
            List<CartAdjustment> adj) {
        CartModel.Line l = line(m, c.lineKey());
        OfferSnapshotView o = facts.offers().get(l.offerId);
        if (o == null) {
            throw new BizException(
                    TradeError.TRADE_CART_NOT_ALLOWED,
                    MessageText.variant(TradeError.TRADE_CART_NOT_ALLOWED, "unavailable"));
        }
        Map<String, String> attrs =
                com.yuanyuan.trade.domain.LineAttrs.requireValid(extDefinitions.all(), o, c.extAttrs());
        String key = TradeKeys.attrKey(attrs);
        Optional<CartModel.Line> same =
                m.find(l.offerId, l.planId, l.serviceKey, key).filter(x -> x != l);
        if (same.isPresent()) {
            same.get().quantity = same.get().quantity.plus(l.quantity);
            m.lines.remove(l);
            adj.add(CartAdjustment.keyed(same.get().lineKey, "MERGED", MessageText.of("cart.adjustment.MERGED")));
            cap(owner, m, same.get(), facts, adj);
            return;
        }
        l.extAttrs = attrs;
        l.attrKey = key;
        if (owner.userId() == null) {
            l.lineKey = CartModel.guestKey(l);
        }
    }

    /**
     * 购物车级字段：cartAttrs.{code}（整单留言等）与 sellerAttrs.{sellerId}.{code}（按卖家的配送备注），路径须在白名单内，空值表示删除。
     * 创建结算会话时 cartAttrs 带入订单级属性，sellerAttrs 带入该卖家的分组参数（CheckoutService.withSellerAttrs）。
     */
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
        throw new BizException(
                CommonError.COMMON_INVALID_ARGUMENT,
                MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "trade.fieldNotChangeable"));
    }

    /** 按可售量与限购上限截断数量并记 QTY_CAPPED_STOCK / QTY_CAPPED_LIMIT；上限为 0 时保留数量，行显示为失效（缺货 / 限购已满）。 */
    private void cap(
            CartOwner owner, CartModel m, CartModel.Line l, CartCatalog.Facts facts, List<CartAdjustment> adj) {
        Quantity stockCap = facts.stockCap(l.offerId);
        PurchaseLimitService.LineVerdict v =
                catalog.limits(owner.userId(), List.of(l), facts).get(l.lineKey);
        Quantity limitCap = v == null ? null : v.maxPurchasable();
        // 限购按 offer 计：同 offer 的其他行（不同方案 / 参数）已占用的数量要从本行可买额度中扣除
        if (limitCap != null) {
            for (CartModel.Line other : m.lines) {
                if (other != l && other.offerId == l.offerId) {
                    limitCap = limitCap.minus(other.quantity);
                }
            }
        }
        // 取两者中更紧的上限，并据此决定提示文案是“库存只剩 N”还是“限购 N”
        boolean stockBinding = stockCap != null && (limitCap == null || stockCap.compareTo(limitCap) <= 0);
        Quantity max = stockBinding ? stockCap : limitCap;
        if (max == null || !max.isPositive() || l.quantity.compareTo(max) <= 0) {
            return;
        }
        l.quantity = max;
        adj.add(
                stockBinding
                        ? CartAdjustment.keyed(
                                l.lineKey,
                                "QTY_CAPPED_STOCK",
                                MessageText.of("cart.adjustment.QTY_CAPPED_STOCK", String.valueOf(max)))
                        : CartAdjustment.keyed(
                                l.lineKey,
                                "QTY_CAPPED_LIMIT",
                                MessageText.of("cart.adjustment.QTY_CAPPED_LIMIT", String.valueOf(max))));
    }

    /**
     * 规格选择器的可售标记：各产品在售非赠品 offer 中任一通过 {@link #addVerdict}（与加购同一判定）即为可售（变更 iteration-5 #738）。
     */
    @Override
    public Map<Long, Boolean> sellableProducts(List<Long> productIds) {
        Map<Long, List<Long>> offersByProduct = new LinkedHashMap<>();
        List<Long> offerIds = new ArrayList<>();
        for (Long productId : productIds.stream().distinct().toList()) {
            List<Long> ids = offers.listOnShelfOffersByProduct(productId).stream()
                    .filter(o -> !o.giftOnly())
                    .map(OfferSnapshotView::offerId)
                    .toList();
            offersByProduct.put(productId, ids);
            offerIds.addAll(ids);
        }
        CartCatalog.Facts facts = offerIds.isEmpty() ? null : catalog.load(offerIds);
        Map<Long, Boolean> out = new LinkedHashMap<>();
        offersByProduct.forEach((productId, ids) -> out.put(
                productId, ids.stream().anyMatch(id -> addVerdict(facts.offers().get(id), facts, id) == null)));
        return out;
    }

    // ---------------------------------------------------------------- 换规格候选

    /**
     * 换规格候选：当前产品与其同族兄弟产品（变体）下、同一卖家的在售非赠品 offer，附有效价、是否有货、可买上限与不可选原因。
     * 候选范围与 {@code changeSku} 的校验一致（同族、同卖家），按 offerId 排序保证稳定。
     */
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

    /**
     * 登录后合并游客购物车（惰性：首次访问购物车或结算时，变更 iteration-2 #89）。同键行合并数量并截断，其余按加购时间从新到旧并入，
     * 超出登录购物车行数上限的丢弃并提示；购物车级参数以登录购物车为准。合并写回成功后删除游客购物车。
     * 写回与删除不是原子的：两步之间进程中断会在下次访问时再合并一次（数量叠加后仍受截断约束）。
     *
     * <p>登录后页面与页头计数会同时带着游客令牌请求，按令牌加合并锁：抢到锁的合并，其余等合并完成后直接读登录购物车，
     * 否则游客购物车会被并入多次（数量翻倍）或并发写回冲突（变更 iteration-5 #695）。
     */
    @Override
    public CartResult mergeGuest(long userId, String guestCartToken) {
        CartOwner owner = new CartOwner(userId, null);
        if (guestCartToken == null || guestCartToken.isBlank()) {
            return list(owner);
        }
        String lock = stores.tryLockGuestMerge(guestCartToken);
        if (lock == null) {
            awaitGuestMerge(guestCartToken);
            return list(owner);
        }
        try {
            return mergeGuestLocked(userId, guestCartToken);
        } finally {
            stores.unlockGuestMerge(guestCartToken, lock);
        }
    }

    /** 等别的请求合并完（锁释放）；超时则不合并，直接返回（锁过期后下次访问再合并）。 */
    private void awaitGuestMerge(String guestCartToken) {
        long deadline = System.nanoTime() + MERGE_WAIT.toNanos();
        while (stores.guestMergeLocked(guestCartToken) && System.nanoTime() < deadline) {
            try {
                Thread.sleep(MERGE_POLL);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    private CartResult mergeGuestLocked(long userId, String guestCartToken) {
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
                    adj.add(CartAdjustment.keyed(
                            same.get().lineKey, "MERGED", MessageText.of("cart.adjustment.MERGED.guest")));
                    cap(owner, m, same.get(), facts, adj);
                    continue;
                }
                if (m.lines.size() >= USER_MAX_LINES) {
                    adj.add(CartAdjustment.keyed(
                            CartModel.guestKey(g),
                            "LINES_OVER_LIMIT",
                            MessageText.of("cart.adjustment.LINES_OVER_LIMIT")));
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

    /**
     * 读 → 改副本 → 写回。登录：每次尝试一个本地事务，写回时按读到的 cart_meta.version 条件递增，被并发修改则回滚重试
     * （重试必须开新事务：REPEATABLE READ 下同一事务重读仍是旧快照）；游客：Redis 比较 version。都最多 5 次，仍冲突返回
     * COMMON_CONFLICT。mutator 可能被执行多次，不能有外部副作用。
     */
    private Mutation mutate(CartOwner owner, Mutator mutator) {
        if (owner.userId() != null) {
            // cart_meta 行先在事务外建好（INSERT IGNORE 自动提交）：事务内的版本条件更新总有行可比，不会因两个首次写入并发插入而互锁
            stores.ensureUserMeta(owner.userId());
            for (int attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
                try {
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
                } catch (CartStores.VersionConflict e) {
                    // 已回滚，重读重试
                }
            }
            throw conflict();
        }
        for (int attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
            CartModel before = stores.loadGuest(owner.guestCartToken());
            CartModel after = before.copy();
            List<CartAdjustment> adj = new ArrayList<>();
            CartModel.Line line = mutator.apply(after, adj);
            if (stores.saveGuest(owner.guestCartToken(), before, after)) {
                return new Mutation(after, adj, line);
            }
        }
        throw conflict();
    }

    private static BizException conflict() {
        return new BizException(
                CommonError.COMMON_CONFLICT,
                MessageText.variant(CommonError.COMMON_CONFLICT, "trade.cartUpdatedElsewhere"));
    }

    /** 新行落库后行键从临时键改为 cart_item_id：调整记录同步改写。 */
    private static List<CartAdjustment> rekey(List<CartAdjustment> adj, Map<String, CartModel.Line> temp) {
        List<CartAdjustment> out = new ArrayList<>();
        for (CartAdjustment a : adj) {
            CartModel.Line l = a.lineKey() == null ? null : temp.get(a.lineKey());
            out.add(l == null ? a : a.withLineKey(l.lineKey));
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
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "trade.cartOwnerRequired"));
        }
    }

    private static void requireQuantity(Quantity q) {
        if (q == null || !q.isPositive() || !q.isWhole()) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "trade.quantity"));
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

    /** CHANGE_SERVICES：整体替换可选服务（规范化后有被去掉的记 SERVICE_DROPPED）；改完撞上同服务组合的行则合并数量（MERGED）。 */
    private void changeServices(
            CartOwner owner,
            CartModel m,
            CartAction.ChangeServices c,
            CartCatalog.Facts facts,
            List<CartAdjustment> adj) {
        CartModel.Line l = line(m, c.lineKey());
        OfferSnapshotView o = facts.offers().get(l.offerId);
        List<OfferServiceView> bound = o == null || o.services() == null ? List.of() : o.services();
        List<Long> wanted = c.serviceOfferIds() == null ? List.of() : c.serviceOfferIds();
        List<Long> next = ServiceSelection.normalize(bound, wanted);
        if (next.size() != wanted.size()) {
            adj.add(CartAdjustment.keyed(
                    c.lineKey(), "SERVICE_DROPPED", MessageText.of("cart.adjustment.SERVICE_DROPPED")));
        }
        String key = TradeKeys.serviceKey(next);
        Optional<CartModel.Line> same = m.lines.stream()
                .filter(x -> x != l
                        && x.offerId == l.offerId
                        && x.planId == l.planId
                        && key.equals(x.serviceKey)
                        && java.util.Objects.equals(x.attrKey, l.attrKey))
                .findFirst();
        if (same.isPresent()) {
            same.get().quantity = same.get().quantity.plus(l.quantity);
            m.lines.remove(l);
            adj.add(CartAdjustment.keyed(same.get().lineKey, "MERGED", MessageText.of("cart.adjustment.MERGED")));
            cap(owner, m, same.get(), facts, adj);
            return;
        }
        l.serviceOfferIds = next;
        l.serviceKey = key;
    }
}
