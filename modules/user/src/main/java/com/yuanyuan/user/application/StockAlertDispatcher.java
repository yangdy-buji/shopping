package com.yuanyuan.user.application;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.job.JobRound;
import com.yuanyuan.events.inventory.StockChanged;
import com.yuanyuan.events.user.StockAlertTriggered;
import com.yuanyuan.notification.api.NotificationPreferenceApi;
import com.yuanyuan.notification.api.PreferenceKey;
import com.yuanyuan.user.api.StockAlertProductSource;
import com.yuanyuan.user.api.StockAlertStatus;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 到货通知的触发（用户、商家与权限：StockChanged(inStock = true) 后按订阅顺序分批通知，避免超卖预期；变更 iteration-5 #203、#204）。
 * <ul>
 *   <li>每个有人等待的 offer 一行 stock_alert_wave，按事件时间防乱序（事件重投或迟到不会把已售罄的 offer 当成有货）；</li>
 *   <li>有货：监听器立即发第一批，{@link BuyerAssetJobs} 每分钟推进后续批次；无货：停止，没发到的继续等下一次到货，排队顺序不变；</li>
 *   <li>产品下架或封禁时先不发（有货但买不了），行留着，重新上架后任务继续；</li>
 *   <li>每行 WAITING → NOTIFIED 条件更新与发布 StockAlertTriggered 同一事务，抢不到（已被另一轮处理、买家刚取消）就不发；</li>
 *   <li>买家在邮件里退订了到货通知：这一行转 CANCELLED，不发。发送关口（SendPolicy）另有兜底。</li>
 * </ul>
 */
@Component
class StockAlertDispatcher {

    private static final Logger log = LoggerFactory.getLogger(StockAlertDispatcher.class);
    static final String BATCH_SIZE_KEY = "user.stock-alert.batch-size";
    static final int DEFAULT_BATCH_SIZE = 50;
    private static final int MAX_OFFERS_PER_RUN = 500;

    private final JdbcClient jdbc;
    private final StockAlertProductSource products;
    private final NotificationPreferenceApi preferences;
    private final ApplicationEventPublisher events;
    private final SysConfig config;
    private final TransactionTemplate tx;
    private final Clock clock;

    StockAlertDispatcher(
            JdbcClient jdbc,
            StockAlertProductSource products,
            NotificationPreferenceApi preferences,
            ApplicationEventPublisher events,
            SysConfig config,
            TransactionTemplate tx,
            Clock clock) {
        this.jdbc = jdbc;
        this.products = products;
        this.preferences = preferences;
        this.events = events;
        this.config = config;
        this.tx = tx;
        this.clock = clock;
    }

    @ApplicationModuleListener
    void on(StockChanged e) {
        applyWave(e);
        if (e.inStock()) {
            advanceOffer(e.offerId());
        }
    }

    /** 只为有人等待的 offer 建行；已有行按事件时间更新（只接受不早于上次的事件）。 */
    private void applyWave(StockChanged e) {
        LocalDateTime at = ldt(e.occurredAt());
        Integer waiting = jdbc.sql("""
                        SELECT COUNT(*) FROM stock_alert WHERE offer_id = :o AND status = :w AND expires_at > :now LIMIT 1""")
                .param("o", e.offerId())
                .param("w", StockAlertStatus.WAITING.name())
                .param("now", ldt(clock.instant()))
                .query(Integer.class)
                .single();
        boolean anyWaiting = waiting != null && waiting > 0;
        if (anyWaiting) {
            jdbc.sql("""
                            INSERT IGNORE INTO stock_alert_wave (offer_id, product_id, in_stock, pending, last_event_at, updated_at)
                            VALUES (:o, :p, :s, :s, :at, :now)""")
                    .param("o", e.offerId())
                    .param("p", e.productId())
                    .param("s", e.inStock() ? 1 : 0)
                    .param("at", at)
                    .param("now", ldt(clock.instant()))
                    .update();
        }
        jdbc.sql("""
                        UPDATE stock_alert_wave SET in_stock = :s, pending = :pending, last_event_at = :at, updated_at = :now
                         WHERE offer_id = :o AND last_event_at <= :at""")
                .param("s", e.inStock() ? 1 : 0)
                .param("pending", e.inStock() && anyWaiting ? 1 : 0)
                .param("at", at)
                .param("now", ldt(clock.instant()))
                .param("o", e.offerId())
                .update();
    }

    /** 推进所有进行中的 offer 一批；单个 offer 失败不影响其他 offer（下一轮重试）。返回发布的通知数。 */
    int advanceAll() {
        List<Long> offers =
                jdbc.sql("""
                        SELECT offer_id FROM stock_alert_wave WHERE in_stock = 1 AND pending = 1 LIMIT :n""").param("n", MAX_OFFERS_PER_RUN).query(Long.class).list();
        int total = 0;
        for (long offerId : offers) {
            JobRound.item();
            try {
                Integer n = tx.execute(s -> advanceOffer(offerId));
                total += n == null ? 0 : n;
            } catch (RuntimeException ex) {
                JobRound.itemFailed();
                log.warn("stock alert wave failed: offerId={}", offerId, ex);
            }
        }
        return total;
    }

    /** 调用方已在事务内（监听器事务或任务的 TransactionTemplate）。 */
    int advanceOffer(long offerId) {
        Long productId =
                jdbc.sql("""
                        SELECT product_id FROM stock_alert_wave WHERE offer_id = :o AND in_stock = 1 AND pending = 1""").param("o", offerId).query(Long.class).optional().orElse(null);
        if (productId == null) {
            return 0;
        }
        Optional<StockAlertProductSource.AlertProduct> product = products.find(offerId, productId);
        Instant now = clock.instant();
        if (product.isEmpty() || !product.get().onSale()) {
            // 下架期间不发、不消耗订阅；订阅都过期后游标收口，停产的 offer 不会一直占着每轮的扫描名额
            closeIfNobodyWaits(offerId, now);
            return 0;
        }
        List<WaitingRow> rows = jdbc.sql("""
                        SELECT id, buyer_id, product_id, channel, version FROM stock_alert
                         WHERE offer_id = :o AND status = :w AND expires_at > :now
                         ORDER BY subscribed_at, id LIMIT :n""")
                .param("o", offerId)
                .param("w", StockAlertStatus.WAITING.name())
                .param("now", ldt(now))
                .param("n", Math.max(1, config.getInt(BATCH_SIZE_KEY, DEFAULT_BATCH_SIZE)))
                .query((rs, i) -> new WaitingRow(
                        rs.getLong("id"),
                        rs.getLong("buyer_id"),
                        rs.getLong("product_id"),
                        rs.getString("channel"),
                        rs.getInt("version")))
                .list();
        if (rows.isEmpty()) {
            jdbc.sql("UPDATE stock_alert_wave SET pending = 0, updated_at = :now WHERE offer_id = :o")
                    .param("now", ldt(now))
                    .param("o", offerId)
                    .update();
            return 0;
        }
        int published = 0;
        for (WaitingRow r : rows) {
            boolean emailOn = preferences.isOptedIn(r.buyerId, PreferenceKey.BACK_IN_STOCK_EMAIL);
            StockAlertStatus next = emailOn ? StockAlertStatus.NOTIFIED : StockAlertStatus.CANCELLED;
            int updated = jdbc.sql("""
                            UPDATE stock_alert SET status = :next, notified_at = :notified, version = version + 1
                             WHERE id = :id AND status = :w AND version = :v""")
                    .param("next", next.name())
                    .param("notified", emailOn ? ldt(now) : null)
                    .param("id", r.id)
                    .param("w", StockAlertStatus.WAITING.name())
                    .param("v", r.version)
                    .update();
            if (updated == 1 && emailOn) {
                events.publishEvent(new StockAlertTriggered(
                        DomainEvent.newEventId(),
                        String.valueOf(r.id),
                        now,
                        r.id,
                        r.version + 1,
                        r.buyerId,
                        offerId,
                        r.productId,
                        r.channel,
                        product.get().title(),
                        product.get().url(),
                        BizCoded.NONE));
                published++;
            }
        }
        return published;
    }

    private void closeIfNobodyWaits(long offerId, Instant now) {
        jdbc.sql("""
                        UPDATE stock_alert_wave SET pending = 0, updated_at = :now
                         WHERE offer_id = :o AND NOT EXISTS (SELECT 1 FROM stock_alert a WHERE a.offer_id = :o
                               AND a.status = :w AND a.expires_at > :now)""")
                .param("now", ldt(now))
                .param("o", offerId)
                .param("w", StockAlertStatus.WAITING.name())
                .update();
    }

    private static LocalDateTime ldt(Instant i) {
        return LocalDateTime.ofInstant(i, ZoneOffset.UTC);
    }

    private record WaitingRow(long id, long buyerId, long productId, String channel, int version) {}
}
