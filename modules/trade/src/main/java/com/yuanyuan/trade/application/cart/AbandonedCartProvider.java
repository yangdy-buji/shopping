package com.yuanyuan.trade.application.cart;

import com.yuanyuan.notification.api.AbandonedCartSource;
import com.yuanyuan.trade.api.CartApi;
import com.yuanyuan.trade.infrastructure.TradeSqlMapper;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * 弃购邮件的只读来源（通知与统计 §2.1；变更 iteration-5 #158）。“购物车最近更新时间”取 cart_meta.updated_at（任何行变更都会更新，含删行）。
 * 复核口径：
 * <ul>
 *   <li>此后无新订单：更新时间前 {@link #ORDER_GRACE} 起算。部分结算时下单在前、OrderCreated 删行（更新 cart_meta）在后，
 *       严格按“更新之后”会把刚下过单的买家算成弃购；</li>
 *   <li>只列仍可购买的行（CartViews 判定的有效行，与购物车页同一口径）；全部失效视为没有可提醒的内容。</li>
 * </ul>
 */
@Component
class AbandonedCartProvider implements AbandonedCartSource {

    static final Duration ORDER_GRACE = Duration.ofHours(1);

    private final TradeSqlMapper sql;
    private final CartApi carts;

    AbandonedCartProvider(TradeSqlMapper sql, CartApi carts) {
        this.sql = sql;
        this.carts = carts;
    }

    @Override
    public List<Candidate> candidates(Instant from, Instant to, long afterUserId, int limit) {
        return sql.cartsUpdatedBetween(utc(from), utc(to), afterUserId, limit).stream()
                .map(r -> new Candidate(r.userId, r.updatedAt.toInstant(ZoneOffset.UTC)))
                .toList();
    }

    @Override
    public Optional<Digest> digest(long userId, Instant lastUpdatedAt, int maxItems) {
        LocalDateTime last = utc(lastUpdatedAt);
        if (!last.equals(sql.cartUpdatedAt(userId))) {
            return Optional.empty();
        }
        if (sql.countParentOrdersSince(userId, last.minus(ORDER_GRACE)) > 0) {
            return Optional.empty();
        }
        List<String> titles = carts.list(new CartApi.CartOwner(userId, null)).groups().stream()
                .flatMap(g -> g.lines().stream())
                .map(CartApi.CartLineView::title)
                .toList();
        if (titles.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(new Digest(
                titles.subList(0, Math.min(maxItems, titles.size())), Math.max(0, titles.size() - maxItems)));
    }

    private static LocalDateTime utc(Instant t) {
        return LocalDateTime.ofInstant(t, ZoneOffset.UTC);
    }
}
