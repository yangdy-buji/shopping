package com.yuanyuan.user.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.events.user.ConsentChanged;
import com.yuanyuan.notification.api.NotificationPreferenceApi;
import com.yuanyuan.notification.api.PreferenceKey;
import com.yuanyuan.user.api.BuyerAssetApi;
import com.yuanyuan.user.api.ConsentApi;
import com.yuanyuan.user.api.ConsentPurpose;
import com.yuanyuan.user.api.ConsentStatus;
import com.yuanyuan.user.api.StockAlertStatus;
import com.yuanyuan.user.api.UserError;
import com.yuanyuan.user.domain.BuyerAssetRules;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 买家资产（用户、商家与权限“买家资产模块”；波次 3 切片 U1，变更 iteration-5 #200–#219）。到货通知的触发在 {@link StockAlertDispatcher}。
 *
 * <p>同意联动（{@link #on(ConsentChanged)}，同步、与同意写入同一事务）：
 * <ul>
 *   <li>拒绝或撤回分析类同意 → 清空最近浏览（设计“遵守同意设置”，#206）；</li>
 *   <li>撤回营销邮件同意 → 取消等待中的到货通知（CAN-SPAM：退订后不能再发商业邮件，除非之后又有明确同意，即之后的订阅，#201）。</li>
 * </ul>
 */
@Service
class BuyerAssetService implements BuyerAssetApi {

    private static final String WAITING = StockAlertStatus.WAITING.name();
    private static final String CANCELLED = StockAlertStatus.CANCELLED.name();
    private static final String CHANNEL_EMAIL = "EMAIL";

    private final JdbcClient jdbc;
    private final IdGenerator ids;
    private final ConsentApi consents;
    private final NotificationPreferenceApi preferences;
    private final Clock clock;

    BuyerAssetService(
            JdbcClient jdbc, IdGenerator ids, ConsentApi consents, NotificationPreferenceApi preferences, Clock clock) {
        this.jdbc = jdbc;
        this.ids = ids;
        this.consents = consents;
        this.preferences = preferences;
        this.clock = clock;
    }

    // ---------------------------------------------------------------- 收藏

    @Override
    public void addFavorite(long buyerId, long productId) {
        Integer exists = jdbc.sql("SELECT COUNT(*) FROM favorite WHERE buyer_id = :b AND product_id = :p")
                .param("b", buyerId)
                .param("p", productId)
                .query(Integer.class)
                .single();
        if (exists != null && exists > 0) {
            return;
        }
        if (count("SELECT COUNT(*) FROM favorite WHERE buyer_id = :b", buyerId) >= BuyerAssetRules.MAX_FAVORITES) {
            throw new BizException(UserError.USER_FAVORITE_LIMIT);
        }
        jdbc.sql("INSERT IGNORE INTO favorite (buyer_id, product_id, created_at) VALUES (:b, :p, :now)")
                .param("b", buyerId)
                .param("p", productId)
                .param("now", now())
                .update();
    }

    @Override
    public void removeFavorite(long buyerId, long productId) {
        jdbc.sql("DELETE FROM favorite WHERE buyer_id = :b AND product_id = :p")
                .param("b", buyerId)
                .param("p", productId)
                .update();
    }

    @Override
    public PageResult<FavoriteView> listFavorites(long buyerId, PageQuery page) {
        long total = count("SELECT COUNT(*) FROM favorite WHERE buyer_id = :b", buyerId);
        List<FavoriteView> items = jdbc.sql("""
                        SELECT product_id, created_at FROM favorite WHERE buyer_id = :b
                         ORDER BY created_at DESC, product_id DESC LIMIT :size OFFSET :offset""")
                .param("b", buyerId)
                .param("size", page.size())
                .param("offset", page.offset())
                .query((rs, i) -> new FavoriteView(rs.getLong("product_id"), instant(rs, "created_at")))
                .list();
        return PageResult.of(items, total, page);
    }

    @Override
    public Set<Long> favoritedAmong(long buyerId, Collection<Long> productIds) {
        if (productIds == null || productIds.isEmpty()) {
            return Set.of();
        }
        return new HashSet<>(jdbc.sql("SELECT product_id FROM favorite WHERE buyer_id = :b AND product_id IN (:ids)")
                .param("b", buyerId)
                .param("ids", productIds)
                .query(Long.class)
                .list());
    }

    // ---------------------------------------------------------------- 最近浏览

    @Override
    public boolean recordView(long buyerId, long productId) {
        if (!viewsAllowed(buyerId)) {
            return false;
        }
        upsertView(buyerId, productId, now());
        return true;
    }

    @Override
    public List<ViewedProduct> recentViews(long buyerId, int limit) {
        int n = Math.clamp(limit, 1, BuyerAssetRules.MAX_VIEWS);
        return jdbc.sql("""
                        SELECT product_id, viewed_at FROM browse_history
                         WHERE buyer_id = :b AND viewed_at >= :floor
                         ORDER BY viewed_at DESC, product_id DESC LIMIT :n""")
                .param("b", buyerId)
                .param("floor", ldt(clock.instant().minus(BuyerAssetRules.VIEW_RETENTION)))
                .param("n", n)
                .query((rs, i) -> new ViewedProduct(rs.getLong("product_id"), instant(rs, "viewed_at")))
                .list();
    }

    @Override
    public void clearViews(long buyerId) {
        jdbc.sql("DELETE FROM browse_history WHERE buyer_id = :b")
                .param("b", buyerId)
                .update();
    }

    @Override
    @Transactional
    public int mergeViews(long buyerId, List<ViewedProduct> views) {
        if (!viewsAllowed(buyerId)) {
            return 0;
        }
        List<ViewedProduct> clean = BuyerAssetRules.sanitizeMerge(views, clock.instant());
        for (ViewedProduct v : clean) {
            upsertView(buyerId, v.productId(), ldt(v.viewedAt()));
        }
        trimViews(jdbc, buyerId);
        return clean.size();
    }

    /** 只留最新的 200 条（合并时与定时任务共用）。 */
    static int trimViews(JdbcClient jdbc, long buyerId) {
        List<Long> stale = jdbc.sql("""
                        SELECT product_id FROM browse_history WHERE buyer_id = :b
                         ORDER BY viewed_at DESC, product_id DESC LIMIT 1000 OFFSET :keep""")
                .param("b", buyerId)
                .param("keep", BuyerAssetRules.MAX_VIEWS)
                .query(Long.class)
                .list();
        if (stale.isEmpty()) {
            return 0;
        }
        return jdbc.sql("DELETE FROM browse_history WHERE buyer_id = :b AND product_id IN (:ids)")
                .param("b", buyerId)
                .param("ids", stale)
                .update();
    }

    private void upsertView(long buyerId, long productId, LocalDateTime at) {
        jdbc.sql("""
                        INSERT INTO browse_history (buyer_id, product_id, viewed_at) VALUES (:b, :p, :at)
                        ON DUPLICATE KEY UPDATE viewed_at = GREATEST(viewed_at, VALUES(viewed_at))""").param("b", buyerId).param("p", productId).param("at", at).update();
    }

    private boolean viewsAllowed(long buyerId) {
        ConsentStatus analytics = consents.current(ConsentApi.SUBJECT_USER, String.valueOf(buyerId))
                .get(ConsentPurpose.ANALYTICS);
        return BuyerAssetRules.viewsAllowed(analytics);
    }

    // ---------------------------------------------------------------- 到货通知

    @Override
    @Transactional
    public void subscribeStockAlert(SubscribeStockAlertCommand c) {
        long buyerId = c.buyerId();
        Instant at = clock.instant();
        if (!preferences.isOptedIn(buyerId, PreferenceKey.BACK_IN_STOCK_EMAIL)) {
            // 买家曾退订到货邮件：旧订阅不随这次操作复活，只有这一件重新开始
            cancelAllWaiting(jdbc, buyerId);
            preferences.update(
                    buyerId,
                    PreferenceKey.BACK_IN_STOCK_EMAIL,
                    true,
                    new NotificationPreferenceApi.Evidence(c.ip(), c.userAgent()));
        }
        Map<String, Object> cur = jdbc.sql("""
                        SELECT status, expires_at FROM stock_alert WHERE buyer_id = :b AND offer_id = :o""")
                .param("b", buyerId)
                .param("o", c.offerId())
                .query((rs, i) ->
                        Map.<String, Object>of("status", rs.getString("status"), "expires", instant(rs, "expires_at")))
                .optional()
                .orElse(null);
        if (cur != null
                && BuyerAssetRules.effectiveStatus(
                                StockAlertStatus.valueOf((String) cur.get("status")), (Instant) cur.get("expires"), at)
                        == StockAlertStatus.WAITING) {
            return;
        }
        if (waitingCount(buyerId, at) >= BuyerAssetRules.MAX_WAITING_ALERTS) {
            throw new BizException(UserError.USER_STOCK_ALERT_LIMIT);
        }
        jdbc.sql("""
                        INSERT INTO stock_alert (id, buyer_id, offer_id, product_id, channel, status, subscribed_at, notified_at,
                                                 expires_at, version)
                        VALUES (:id, :b, :o, :p, :channel, :waiting, :now, NULL, :expires, 0)
                        ON DUPLICATE KEY UPDATE product_id = VALUES(product_id), status = VALUES(status),
                               subscribed_at = VALUES(subscribed_at), notified_at = NULL,
                               expires_at = VALUES(expires_at), version = version + 1""")
                .param("id", ids.nextId())
                .param("b", buyerId)
                .param("o", c.offerId())
                .param("p", c.productId())
                .param("channel", CHANNEL_EMAIL)
                .param("waiting", WAITING)
                .param("now", ldt(at))
                .param("expires", ldt(at.plus(BuyerAssetRules.ALERT_TTL)))
                .update();
        // 接口层看到无货之后恰好补货、这一轮已发完：让任务再看一眼这个 offer，订阅不会等到下一次“无货 → 有货”
        jdbc.sql("UPDATE stock_alert_wave SET pending = 1, updated_at = :now WHERE offer_id = :o AND in_stock = 1")
                .param("now", ldt(at))
                .param("o", c.offerId())
                .update();
    }

    @Override
    public void cancelStockAlert(long buyerId, long offerId) {
        jdbc.sql("""
                        UPDATE stock_alert SET status = :cancelled, version = version + 1
                         WHERE buyer_id = :b AND offer_id = :o AND status = :waiting""")
                .param("cancelled", CANCELLED)
                .param("waiting", WAITING)
                .param("b", buyerId)
                .param("o", offerId)
                .update();
    }

    @Override
    public PageResult<StockAlertView> listStockAlerts(long buyerId, PageQuery page) {
        LocalDateTime nowLdt = now();
        long total = jdbc.sql("""
                        SELECT COUNT(*) FROM stock_alert
                         WHERE buyer_id = :b AND (status = 'NOTIFIED' OR (status = 'WAITING' AND expires_at > :now))""")
                .param("b", buyerId)
                .param("now", nowLdt)
                .query(Long.class)
                .single();
        boolean emailOn = preferences.isOptedIn(buyerId, PreferenceKey.BACK_IN_STOCK_EMAIL);
        List<StockAlertView> items = jdbc
                .sql("""
                        SELECT offer_id, product_id, status, channel, subscribed_at, notified_at, expires_at FROM stock_alert
                         WHERE buyer_id = :b AND (status = 'NOTIFIED' OR (status = 'WAITING' AND expires_at > :now))
                         ORDER BY subscribed_at DESC, id DESC LIMIT :size OFFSET :offset""")
                .param("b", buyerId)
                .param("now", nowLdt)
                .param("size", page.size())
                .param("offset", page.offset())
                .query((rs, i) -> alertView(rs))
                .list()
                .stream()
                // 在邮件里退订了到货通知：这些订阅不会再发，如实显示
                .map(v -> !emailOn && v.status() == StockAlertStatus.WAITING
                        ? new StockAlertView(
                                v.offerId(),
                                v.productId(),
                                StockAlertStatus.CANCELLED,
                                v.channel(),
                                v.subscribedAt(),
                                v.notifiedAt(),
                                v.expiresAt())
                        : v)
                .toList();
        return PageResult.of(items, total, page);
    }

    @Override
    public boolean hasWaitingStockAlert(long buyerId, long offerId) {
        if (!preferences.isOptedIn(buyerId, PreferenceKey.BACK_IN_STOCK_EMAIL)) {
            return false;
        }
        Integer n = jdbc.sql("""
                        SELECT COUNT(*) FROM stock_alert
                         WHERE buyer_id = :b AND offer_id = :o AND status = :waiting AND expires_at > :now""")
                .param("b", buyerId)
                .param("o", offerId)
                .param("waiting", WAITING)
                .param("now", now())
                .query(Integer.class)
                .single();
        return n != null && n > 0;
    }

    @Override
    public Map<Long, Long> countWaitingAlerts(Collection<Long> offerIds) {
        if (offerIds == null || offerIds.isEmpty()) {
            return Map.of();
        }
        Map<Long, Long> out = new HashMap<>();
        jdbc.sql("""
                        SELECT offer_id, COUNT(*) AS n FROM stock_alert
                         WHERE offer_id IN (:ids) AND status = :waiting AND expires_at > :now GROUP BY offer_id""")
                .param("ids", offerIds)
                .param("waiting", WAITING)
                .param("now", now())
                .query(rs -> {
                    out.put(rs.getLong("offer_id"), rs.getLong("n"));
                });
        return out;
    }

    @Override
    public AssetExport exportAssets(long buyerId) {
        List<FavoriteView> favorites = jdbc.sql(
                        "SELECT product_id, created_at FROM favorite WHERE buyer_id = :b ORDER BY created_at DESC")
                .param("b", buyerId)
                .query((rs, i) -> new FavoriteView(rs.getLong("product_id"), instant(rs, "created_at")))
                .list();
        List<ViewedProduct> views = jdbc.sql(
                        "SELECT product_id, viewed_at FROM browse_history WHERE buyer_id = :b ORDER BY viewed_at DESC")
                .param("b", buyerId)
                .query((rs, i) -> new ViewedProduct(rs.getLong("product_id"), instant(rs, "viewed_at")))
                .list();
        List<StockAlertView> alerts = new ArrayList<>(jdbc.sql("""
                        SELECT offer_id, product_id, status, channel, subscribed_at, notified_at, expires_at
                          FROM stock_alert WHERE buyer_id = :b ORDER BY subscribed_at DESC""")
                .param("b", buyerId)
                .query((rs, i) -> alertView(rs))
                .list());
        return new AssetExport(favorites, views, alerts);
    }

    // ---------------------------------------------------------------- 同意联动

    @EventListener
    void on(ConsentChanged e) {
        if (!ConsentApi.SUBJECT_USER.equals(e.subjectType()) || e.subjectId() == null) {
            return;
        }
        long buyerId = Long.parseLong(e.subjectId());
        boolean withdrawn = ConsentStatus.WITHDRAWN.name().equals(e.status());
        if (ConsentPurpose.ANALYTICS.name().equals(e.purpose())
                && (withdrawn || ConsentStatus.DENIED.name().equals(e.status()))) {
            clearViews(buyerId);
        } else if (ConsentPurpose.MARKETING_EMAIL.name().equals(e.purpose()) && withdrawn) {
            // DENIED 是“从没同意过”（注册时未勾选），不算退订
            cancelAllWaiting(jdbc, buyerId);
        }
    }

    static void cancelAllWaiting(JdbcClient jdbc, long buyerId) {
        jdbc.sql(
                        "UPDATE stock_alert SET status = :cancelled, version = version + 1 WHERE buyer_id = :b AND status = :w")
                .param("cancelled", CANCELLED)
                .param("w", WAITING)
                .param("b", buyerId)
                .update();
    }

    private long waitingCount(long buyerId, Instant at) {
        return jdbc.sql("SELECT COUNT(*) FROM stock_alert WHERE buyer_id = :b AND status = :w AND expires_at > :now")
                .param("b", buyerId)
                .param("w", WAITING)
                .param("now", ldt(at))
                .query(Long.class)
                .single();
    }

    private long count(String sql, long buyerId) {
        return jdbc.sql(sql).param("b", buyerId).query(Long.class).single();
    }

    private static StockAlertView alertView(ResultSet rs) throws SQLException {
        return new StockAlertView(
                rs.getLong("offer_id"),
                rs.getLong("product_id"),
                StockAlertStatus.valueOf(rs.getString("status")),
                rs.getString("channel"),
                instant(rs, "subscribed_at"),
                instant(rs, "notified_at"),
                instant(rs, "expires_at"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp t = rs.getTimestamp(column);
        return t == null ? null : t.toLocalDateTime().toInstant(ZoneOffset.UTC);
    }

    private LocalDateTime now() {
        return ldt(clock.instant());
    }

    private static LocalDateTime ldt(Instant i) {
        return LocalDateTime.ofInstant(i, ZoneOffset.UTC);
    }
}
