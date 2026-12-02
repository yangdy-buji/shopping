package com.yuanyuan.trade.application.cart;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.trade.infrastructure.CartItemMapper;
import com.yuanyuan.trade.infrastructure.CartItemRow;
import com.yuanyuan.trade.infrastructure.TradeJson;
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
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

/**
 * 购物车存储：登录购物车（cart_item + cart_meta，与调用方同一本地事务）与游客购物车（Redis cart:guest:{token}，30 天，Lua 比较 version 后写回）。
 *
 * <p>行键：登录行用 cart_item_id（新行写回前为临时键）；游客行没有 id，行键由 offer + 方案 + 服务 + 参数派生（CartModel.guestKey），
 * 所以游客行内容变化（换规格）后行键也会变。游客令牌放在 HttpOnly Cookie SHOP_CART（变更 iteration-2 #89）。
 */
@Component
public class CartStores {

    static final String GUEST_PREFIX = "cart:guest:";
    static final Duration GUEST_TTL = Duration.ofDays(30);
    /** 游客购物车合并锁：登录后首批请求（页面、页头计数）并发带着游客令牌，只能有一个去合并。 */
    static final String MERGE_LOCK_PREFIX = "cart:guest-merge:";
    /** 持锁进程中断时锁自动过期，下次访问照常合并。 */
    static final Duration MERGE_LOCK_TTL = Duration.ofSeconds(10);

    private static final DefaultRedisScript<Long> MERGE_UNLOCK = new DefaultRedisScript<>("""
            if redis.call('GET', KEYS[1]) == ARGV[1] then return redis.call('DEL', KEYS[1]) end
            return 0""", Long.class);

    /** KEYS[1] 购物车键；ARGV[1] 期望 version；ARGV[2] 新值；ARGV[3] TTL 秒。当前 version 不等返回 0。 */
    private static final DefaultRedisScript<Long> GUEST_CAS = new DefaultRedisScript<>("""
            local cur = redis.call('GET', KEYS[1])
            local v = 0
            if cur then v = tonumber(cjson.decode(cur)['version']) end
            if v ~= tonumber(ARGV[1]) then return 0 end
            redis.call('SET', KEYS[1], ARGV[2], 'EX', tonumber(ARGV[3]))
            return 1""", Long.class);

    private final CartItemMapper items;
    private final TradeSqlMapper sql;
    private final StringRedisTemplate redis;
    private final IdGenerator ids;
    private final Clock clock;

    CartStores(CartItemMapper items, TradeSqlMapper sql, StringRedisTemplate redis, IdGenerator ids, Clock clock) {
        this.items = items;
        this.sql = sql;
        this.redis = redis;
        this.ids = ids;
        this.clock = clock;
    }

    // ---------------------------------------------------------------- 登录购物车

    /** 登录购物车写回时发现已被并发修改（版本条件更新影响 0 行）；抛出使事务回滚，由 CartService 重读重试。 */
    static final class VersionConflict extends RuntimeException {
        VersionConflict() {
            super("cart version changed", null, false, false);
        }
    }

    /** 确保 cart_meta 行存在（INSERT IGNORE，调用方在写购物车的事务之外调用）。 */
    public void ensureUserMeta(long userId) {
        sql.ensureCartMeta(userId, now());
    }

    public CartModel loadUser(long userId) {
        CartModel m = new CartModel();
        Long v = sql.cartVersion(userId);
        m.version = v == null ? 0 : v;
        for (CartItemRow r : items.selectList(new QueryWrapper<CartItemRow>()
                .eq("user_id", userId)
                .orderByDesc("created_at")
                .orderByDesc("id"))) {
            m.lines.add(fromRow(r));
        }
        m.cartAttrs = new LinkedHashMap<>(TradeJson.readStringMap(sql.cartExtAttrs(userId)));
        Map<String, Map<String, String>> seller = TradeJson.readNestedMap(sql.cartSellerAttrs(userId));
        seller.forEach((k, val) -> m.sellerAttrs.put(k, new LinkedHashMap<>(val)));
        return m;
    }

    /**
     * 按差异写回（先删、再改、后增），version + 1；调用方负责事务。返回新 version，新行回填 cartItemId / lineKey。
     * 第一条语句按 before.version 条件递增 cart_meta.version（同时锁住该行，同一用户的购物车写串行化）：影响 0 行说明读到的快照
     * 已过期，抛 {@link VersionConflict} 让调用方回滚重试，不覆盖别人的修改（iteration-4 #284）。cart_meta 行须已存在（{@link #ensureUserMeta}）。
     */
    public long saveUser(long userId, CartModel before, CartModel after) {
        LocalDateTime now = now();
        if (sql.casCartVersion(userId, before.version, now) == 0) {
            throw new VersionConflict();
        }
        Map<Long, CartModel.Line> old = new HashMap<>();
        before.lines.stream().filter(l -> l.cartItemId != 0).forEach(l -> old.put(l.cartItemId, l));
        Map<Long, CartModel.Line> kept = new HashMap<>();
        after.lines.stream().filter(l -> l.cartItemId != 0).forEach(l -> kept.put(l.cartItemId, l));
        List<Long> removed =
                old.keySet().stream().filter(id -> !kept.containsKey(id)).toList();
        if (!removed.isEmpty()) {
            items.delete(new QueryWrapper<CartItemRow>().eq("user_id", userId).in("id", removed));
        }
        for (CartModel.Line l : kept.values()) {
            CartModel.Line o = old.get(l.cartItemId);
            if (o == null || changed(o, l)) {
                CartItemRow r = toRow(userId, l, now);
                items.updateById(r);
            }
        }
        for (CartModel.Line l : after.lines) {
            if (l.cartItemId == 0) {
                l.cartItemId = ids.nextId();
                l.lineKey = String.valueOf(l.cartItemId);
                if (l.createdAt == null) {
                    l.createdAt = clock.instant();
                }
                items.insert(toRow(userId, l, now));
            }
        }
        if (!Objects.equals(before.cartAttrs, after.cartAttrs)
                || !Objects.equals(before.sellerAttrs, after.sellerAttrs)) {
            sql.updateCartAttrs(userId, TradeJson.write(after.cartAttrs), TradeJson.write(after.sellerAttrs), now);
        }
        Long v = sql.cartVersion(userId);
        after.version = v == null ? 0 : v;
        return after.version;
    }

    /** 按 cart_item_id 删除（OrderCreated 消费：只删本次结算选中的行）。返回被删除的行。 */
    public List<CartModel.Line> deleteUserLines(long userId, List<Long> cartItemIds) {
        if (cartItemIds == null || cartItemIds.isEmpty()) {
            return List.of();
        }
        List<CartItemRow> rows = items.selectList(
                new QueryWrapper<CartItemRow>().eq("user_id", userId).in("id", cartItemIds));
        if (rows.isEmpty()) {
            return List.of();
        }
        // 先递增版本（锁 cart_meta 行）再删行，与 saveUser 同一加锁顺序（cart_meta → cart_item），并让进行中的购物车写回按版本冲突重试
        sql.bumpCartVersion(userId, now());
        items.delete(new QueryWrapper<CartItemRow>().eq("user_id", userId).in("id", cartItemIds));
        return rows.stream().map(CartStores::fromRow).toList();
    }

    private static boolean changed(CartModel.Line a, CartModel.Line b) {
        return a.offerId != b.offerId
                || a.productId != b.productId
                || a.sellerId != b.sellerId
                || a.quantity.compareTo(b.quantity) != 0
                || a.selected != b.selected
                || !Objects.equals(a.serviceKey, b.serviceKey)
                || !Objects.equals(a.attrKey, b.attrKey)
                || !Objects.equals(a.addPrice, b.addPrice);
    }

    private static CartModel.Line fromRow(CartItemRow r) {
        CartModel.Line l = new CartModel.Line();
        l.cartItemId = r.id;
        l.lineKey = String.valueOf(r.id);
        l.offerId = r.offerId;
        l.productId = r.productId;
        l.sellerId = r.sellerId;
        l.planId = r.planId == null ? 0 : r.planId;
        l.serviceOfferIds = TradeJson.readLongs(r.serviceOfferIds);
        l.serviceKey = r.serviceKey == null ? "" : r.serviceKey;
        l.extAttrs = TradeJson.readStringMap(r.extAttrs);
        l.attrKey = r.attrKey == null ? "" : r.attrKey;
        l.quantity = new Quantity(r.quantity);
        l.selected = Boolean.TRUE.equals(r.selected);
        l.addPrice = Money.of(r.addPrice, SiteContext.currency());
        l.createdAt = r.createdAt == null ? null : r.createdAt.toInstant(ZoneOffset.UTC);
        return l;
    }

    private static CartItemRow toRow(long userId, CartModel.Line l, LocalDateTime now) {
        CartItemRow r = new CartItemRow();
        r.id = l.cartItemId;
        r.userId = userId;
        r.sellerId = l.sellerId;
        r.productId = l.productId;
        r.offerId = l.offerId;
        r.planId = l.planId;
        r.quantity = l.quantity.value();
        r.selected = l.selected;
        r.serviceOfferIds = l.serviceOfferIds.isEmpty() ? null : TradeJson.write(l.serviceOfferIds);
        r.serviceKey = l.serviceKey;
        r.extAttrs = l.extAttrs.isEmpty() ? null : TradeJson.write(l.extAttrs);
        r.attrKey = l.attrKey;
        r.addPrice = l.addPrice.amount();
        r.currency = l.addPrice.currency().getCurrencyCode();
        r.createdAt = l.createdAt == null ? now : LocalDateTime.ofInstant(l.createdAt, ZoneOffset.UTC);
        r.updatedAt = now;
        return r;
    }

    // ---------------------------------------------------------------- 游客购物车

    /** 游客购物车的 Redis 值。 */
    public record GuestLine(
            long offerId,
            long productId,
            long sellerId,
            long planId,
            List<Long> serviceOfferIds,
            Map<String, String> extAttrs,
            String quantity,
            boolean selected,
            String addPrice,
            Instant addedAt) {}

    public record GuestValue(
            long version,
            List<GuestLine> lines,
            Map<String, String> cartAttrs,
            Map<String, Map<String, String>> sellerAttrs) {}

    public CartModel loadGuest(String token) {
        CartModel m = new CartModel();
        GuestValue v = TradeJson.read(redis.opsForValue().get(GUEST_PREFIX + token), GuestValue.class);
        if (v == null) {
            return m;
        }
        m.version = v.version();
        for (GuestLine g : v.lines()) {
            CartModel.Line l = new CartModel.Line();
            l.offerId = g.offerId();
            l.productId = g.productId();
            l.sellerId = g.sellerId();
            l.planId = g.planId();
            l.serviceOfferIds = g.serviceOfferIds() == null ? List.of() : g.serviceOfferIds();
            l.serviceKey = com.yuanyuan.trade.domain.TradeKeys.serviceKey(l.serviceOfferIds);
            l.extAttrs = g.extAttrs() == null ? Map.of() : g.extAttrs();
            l.attrKey = com.yuanyuan.trade.domain.TradeKeys.attrKey(l.extAttrs);
            l.quantity = Quantity.of(g.quantity());
            l.selected = g.selected();
            l.addPrice = Money.of(new BigDecimal(g.addPrice()), SiteContext.currency());
            l.createdAt = g.addedAt();
            l.lineKey = CartModel.guestKey(l);
            m.lines.add(l);
        }
        if (v.cartAttrs() != null) {
            m.cartAttrs = new LinkedHashMap<>(v.cartAttrs());
        }
        if (v.sellerAttrs() != null) {
            v.sellerAttrs().forEach((k, val) -> m.sellerAttrs.put(k, new LinkedHashMap<>(val)));
        }
        return m;
    }

    /** 比较 version 后写回；并发修改时返回 false（调用方重读重试）。 */
    public boolean saveGuest(String token, CartModel before, CartModel after) {
        List<GuestLine> lines = new ArrayList<>();
        for (CartModel.Line l : after.lines) {
            l.lineKey = CartModel.guestKey(l);
            lines.add(new GuestLine(
                    l.offerId,
                    l.productId,
                    l.sellerId,
                    l.planId,
                    l.serviceOfferIds,
                    l.extAttrs,
                    l.quantity.toString(),
                    l.selected,
                    l.addPrice.toPlainString(),
                    l.createdAt == null ? clock.instant() : l.createdAt));
        }
        long next = before.version + 1;
        String json = TradeJson.write(new GuestValue(next, lines, after.cartAttrs, after.sellerAttrs));
        Long ok = redis.execute(
                GUEST_CAS,
                List.of(GUEST_PREFIX + token),
                String.valueOf(before.version),
                json,
                String.valueOf(GUEST_TTL.toSeconds()));
        if (ok != null && ok == 1L) {
            after.version = next;
            return true;
        }
        return false;
    }

    public void deleteGuest(String token) {
        redis.delete(GUEST_PREFIX + token);
    }

    /** 抢游客购物车合并锁（SET NX + 过期）：成功返回锁值，已被别的请求持有返回 null。 */
    public String tryLockGuestMerge(String token) {
        String value = UUID.randomUUID().toString();
        Boolean ok = redis.opsForValue().setIfAbsent(MERGE_LOCK_PREFIX + token, value, MERGE_LOCK_TTL);
        return Boolean.TRUE.equals(ok) ? value : null;
    }

    public boolean guestMergeLocked(String token) {
        return Boolean.TRUE.equals(redis.hasKey(MERGE_LOCK_PREFIX + token));
    }

    /** 只释放自己持有的锁（锁过期后被别人抢到时不误删）。 */
    public void unlockGuestMerge(String token, String value) {
        redis.execute(MERGE_UNLOCK, List.of(MERGE_LOCK_PREFIX + token), value);
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }
}
