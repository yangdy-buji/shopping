package com.yuanyuan.trade.application.cart;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.config.api.ExtAudience;
import com.yuanyuan.events.trade.CartItemAdded;
import com.yuanyuan.events.trade.CartItemRemoved;
import com.yuanyuan.product.api.OfferInternalApi;
import com.yuanyuan.product.api.OfferInternalApi.OfferSnapshotView;
import com.yuanyuan.trade.api.CartAction;
import com.yuanyuan.trade.api.CartApi;
import com.yuanyuan.trade.api.TradeError;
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
 * <p>处理模型：{@code CartWriter.mutate} 读出 {@link CartModel}（内存模型）→ 复制一份 → 操作在副本上按顺序执行 → {@link CartStores} 按差异写回。
 * 任一操作抛异常则整批不写回。数量在每次变化后由 {@code CartLineEditor.cap} 按可售量与限购截断（截断而不是报错，记 adjustments 告知买家）。
 * 行状态（失效原因）、合计与优惠由 {@link CartViews} 用 CART 模式计价得出，与 PriceCalcApi.cart 同一引擎（不算运费与税）。
 *
 * <p>并发：游客购物车用 Redis Lua 比较 version 写回；登录购物车在本地事务内读改写，写回的第一条语句按读到的 cart_meta.version
 * 条件递增（影响 0 行即被并发修改，整个事务回滚）。两者冲突时都重读重试，最多 5 次，仍冲突返回 COMMON_CONFLICT（iteration-4 #284）。
 * 前端另靠 version 丢弃过期响应。
 *
 * <p>事件：CartItemAdded / CartItemRemoved 在购物车写回事务之后另开短事务发布（Spring Modulith 事件发布登记），供营销 / 通知等外围使用；
 * 加购事件以 Redis SETNX trade:cart:added:{userId}:{offerId}（5 分钟）去重。
 *
 * <p>代码结构（iteration-5 #884）：本类是 {@link com.yuanyuan.trade.api.CartApi} 入口（读、加购、操作列表、可售标记、游客合并）；加购判定在
 * {@link CartAddPolicy}，操作执行与截断在 {@link CartLineEditor}，写回与重试在 {@link CartWriter}，换规格候选在 {@link CartSpecOptions}。
 */
@Service
class CartService implements CartApi {

    static final int USER_MAX_LINES = 120;
    static final int GUEST_MAX_LINES = 50;
    /** 等待别的请求完成游客购物车合并的上限与轮询间隔。 */
    static final Duration MERGE_WAIT = Duration.ofSeconds(3);

    static final Duration MERGE_POLL = Duration.ofMillis(50);

    private static final Duration ADDED_EVENT_WINDOW = Duration.ofMinutes(5);

    private final CartStores stores;
    private final CartCatalog catalog;
    private final CartViews views;
    private final OfferInternalApi offers;
    private final ApplicationEventPublisher events;
    private final StringRedisTemplate redis;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final com.yuanyuan.config.api.ExtDefinitionQueryApi extDefinitions;
    private final CartAddPolicy addPolicy;
    private final CartLineEditor editor;
    private final CartWriter writer;
    private final CartSpecOptions specOptionsQuery;

    CartService(
            CartStores stores,
            CartCatalog catalog,
            CartViews views,
            OfferInternalApi offers,
            ApplicationEventPublisher events,
            StringRedisTemplate redis,
            TransactionTemplate tx,
            Clock clock,
            com.yuanyuan.config.api.ExtDefinitionQueryApi extDefinitions,
            CartAddPolicy addPolicy,
            CartLineEditor editor,
            CartWriter writer,
            CartSpecOptions specOptionsQuery) {
        this.stores = stores;
        this.catalog = catalog;
        this.views = views;
        this.offers = offers;
        this.events = events;
        this.redis = redis;
        this.tx = tx;
        this.clock = clock;
        this.extDefinitions = extDefinitions;
        this.addPolicy = addPolicy;
        this.editor = editor;
        this.writer = writer;
        this.specOptionsQuery = specOptionsQuery;
    }

    @Override
    public CartResult list(CartOwner owner) {
        CartChecks.validate(owner);
        CartModel m = writer.load(owner);
        return views.build(owner.userId(), m, 0, List.of());
    }

    @Override
    public int count(CartOwner owner) {
        CartChecks.validate(owner);
        // 角标是件数（数量合计，设计“买家端”页头“购物车（件数角标）”），不是行数：同一商品买 2 个记 2（验收 2026-12-17）
        Quantity total = Quantity.ZERO;
        for (CartModel.Line l : writer.load(owner).lines) {
            if (l.quantity != null) {
                total = total.plus(l.quantity);
            }
        }
        return total.value().setScale(0, java.math.RoundingMode.CEILING).intValueExact();
    }

    /**
     * 加购：先按商品快照、有效价与库存做不可加购判定（{@link #addVerdict}），再在购物车中合并或新建行。
     * 合并键为 offer + 方案 + 服务 + 行参数（一期服务与行参数未启用，恒为空）；合并后同样按可售量与限购截断。
     * 新行插到最前（购物车按加购时间倒序展示）；登录购物车的新行先用临时键 "new:UUID"，落库后改为 cart_item_id。
     */
    @Override
    public CartResult add(CartOwner owner, AddCartItemCommand cmd) {
        CartChecks.validate(owner);
        CartChecks.requireQuantity(cmd.quantity());
        CartCatalog.Facts facts = catalog.load(List.of(cmd.offerId()), owner.userId());
        OfferSnapshotView o = facts.offers().get(cmd.offerId());
        MessageText notAllowed = addPolicy.addVerdict(o, facts, cmd.offerId());
        if (notAllowed != null) {
            throw new BizException(TradeError.TRADE_CART_NOT_ALLOWED, notAllowed);
        }
        // 同一商品可按不同服务组合分行（买家端“一台加安装、一台不加”）；合并键含服务组合
        List<Long> services = ServiceSelection.normalize(
                o.services() == null ? List.of() : o.services(),
                cmd.optionalServiceOfferIds() == null ? List.of() : cmd.optionalServiceOfferIds());
        String serviceKey = TradeKeys.serviceKey(services);
        List<CartAdjustment> adjustments = new ArrayList<>();
        CartWriter.Mutation result = writer.mutate(owner, (m, adj) -> {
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
                if (m.lines.size() >= CartChecks.maxLines(owner)) {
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
            editor.cap(owner, m, line, facts, adj);
            return line;
        });
        adjustments.addAll(result.adjustments());
        if (owner.userId() != null) {
            publishAdded(owner.userId(), result.line(), facts);
        }
        return views.build(owner.userId(), result.model(), 0, adjustments);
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
                BizCoded.NONE,
                ExtAudience.isTest(facts.offers().get(line.offerId).tags()))));
    }

    /**
     * 执行一批类型化操作（专题 09 §6）：勾选、改数量、换规格、删除、清理失效、购物车级字段等，同批在一个写回内完成。
     * 版本语义：不比较 expectVersion，总是基于最新数据执行（购物车操作本身是幂等或可叠加的，前端按返回版本丢弃旧响应）。
     * 被删除的行（买家删除 / 清理失效）发 CartItemRemoved。
     */
    @Override
    public CartResult applyActions(CartOwner owner, CartActionsCommand cmd) {
        CartChecks.validate(owner);
        if (cmd.actions() == null || cmd.actions().isEmpty()) {
            return views.build(owner.userId(), writer.load(owner), cmd.requestSeq(), List.of());
        }
        List<CartModel.Line> removed = new ArrayList<>();
        List<String> removeReasons = new ArrayList<>();
        CartWriter.Mutation result = writer.mutate(owner, (m, adj) -> {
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
            CartCatalog.Facts facts = catalog.load(offerIds, owner.userId());
            for (CartAction a : cmd.actions()) {
                editor.apply(owner, m, a, facts, adj, removed, removeReasons);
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

    /**
     * 规格选择器的可售标记：各产品在售非赠品 offer 中任一通过 {@link #addVerdict}（与加购同一判定）即为可售（变更 iteration-5 #738）。
     */
    @Override
    public Map<Long, Boolean> sellableProducts(List<Long> productIds, Long userId) {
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
        CartCatalog.Facts facts = offerIds.isEmpty() ? null : catalog.load(offerIds, userId);
        Map<Long, Boolean> out = new LinkedHashMap<>();
        offersByProduct.forEach((productId, ids) -> out.put(
                productId,
                ids.stream().anyMatch(id -> addPolicy.addVerdict(facts.offers().get(id), facts, id) == null)));
        return out;
    }

    /**
     * 换规格候选：当前产品与其同族兄弟产品（变体）下、同一卖家的在售非赠品 offer，附有效价、是否有货、可买上限与不可选原因。
     * 候选范围与 {@code changeSku} 的校验一致（同族、同卖家），按 offerId 排序保证稳定。
     */
    @Override
    public SpecOptionsView specOptions(CartOwner owner, String lineKey) {
        return specOptionsQuery.specOptions(owner, lineKey);
    }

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
        CartWriter.Mutation result = writer.mutate(owner, (m, adj) -> {
            m.lines.forEach(l -> offerIds.add(l.offerId));
            CartCatalog.Facts facts = catalog.load(offerIds, owner.userId());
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
                    editor.cap(owner, m, same.get(), facts, adj);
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
                editor.cap(owner, m, l, facts, adj);
            }
            // 购物车级参数以登录购物车为准
            guest.cartAttrs.forEach(m.cartAttrs::putIfAbsent);
            guest.sellerAttrs.forEach(m.sellerAttrs::putIfAbsent);
            return null;
        });
        stores.deleteGuest(guestCartToken);
        return views.build(userId, result.model(), 0, result.adjustments());
    }
}
