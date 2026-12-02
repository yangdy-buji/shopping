package com.yuanyuan.user.application;

import com.yuanyuan.common.job.JobHeartbeat;
import com.yuanyuan.user.api.StockAlertStatus;
import com.yuanyuan.user.domain.BuyerAssetRules;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 买家资产定时任务（worker；变更 iteration-5 #203、#207、#210）：
 * <ul>
 *   <li>user.stock-alert-dispatch（每分钟）：推进到货通知批次；</li>
 *   <li>user.buyer-asset-retention（每日）：最近浏览 90 天以前与每人超过 200 条的部分（法律保留的账号跳过）、过期订阅转 EXPIRED、
 *       订阅满 1 年的结束行（到期判定读时已生效）、不再使用的分批游标。分批删除。</li>
 * </ul>
 */
@Component
@Profile("worker")
class BuyerAssetJobs {

    static final String DISPATCH = "user.stock-alert-dispatch";
    static final String RETENTION = "user.buyer-asset-retention";
    static final Duration ALERT_RETENTION = Duration.ofDays(365);
    static final Duration WAVE_RETENTION = Duration.ofDays(90);
    private static final int MAX_TRIM_BUYERS = 500;

    private final StockAlertDispatcher dispatcher;
    private final JdbcClient jdbc;
    private final JobHeartbeat heartbeat;
    private final Clock clock;

    BuyerAssetJobs(StockAlertDispatcher dispatcher, JdbcClient jdbc, JobHeartbeat heartbeat, Clock clock) {
        this.dispatcher = dispatcher;
        this.jdbc = jdbc;
        this.heartbeat = heartbeat;
        this.clock = clock;
    }

    @Scheduled(cron = "0 * * * * *")
    @SchedulerLock(name = DISPATCH, lockAtMostFor = "PT5M")
    public void dispatch() {
        dispatcher.advanceAll();
        heartbeat.success(DISPATCH);
    }

    @Scheduled(cron = "0 47 4 * * *", zone = "${shop.site.business-zone}")
    @SchedulerLock(name = RETENTION, lockAtMostFor = "PT30M")
    public void purge() {
        purgeAsOf(clock.instant());
        heartbeat.success(RETENTION);
    }

    int purgeAsOf(Instant now) {
        int total = 0;
        total += batch("""
                DELETE FROM browse_history
                 WHERE viewed_at < :cutoff
                   AND NOT EXISTS (SELECT 1 FROM legal_hold h WHERE h.scope_type = 'USER'
                                   AND h.scope_id = CAST(browse_history.buyer_id AS CHAR) AND h.released_at IS NULL)
                 LIMIT 1000""", now.minus(BuyerAssetRules.VIEW_RETENTION));
        total += trimOverLimit();
        total += batch("""
                UPDATE stock_alert SET status = 'EXPIRED', version = version + 1
                 WHERE status = 'WAITING' AND expires_at < :cutoff LIMIT 1000""", now);
        total += batch("""
                DELETE FROM stock_alert
                 WHERE subscribed_at < :cutoff AND status <> '%s'
                   AND NOT EXISTS (SELECT 1 FROM legal_hold h WHERE h.scope_type = 'USER'
                                   AND h.scope_id = CAST(stock_alert.buyer_id AS CHAR) AND h.released_at IS NULL)
                 LIMIT 1000""".formatted(StockAlertStatus.WAITING.name()), now.minus(ALERT_RETENTION));
        total += batch(
                "DELETE FROM stock_alert_wave WHERE pending = 0 AND updated_at < :cutoff LIMIT 1000",
                now.minus(WAVE_RETENTION));
        return total;
    }

    private int trimOverLimit() {
        List<Long> buyers = jdbc.sql("""
                        SELECT b.buyer_id FROM browse_history b
                         WHERE NOT EXISTS (SELECT 1 FROM legal_hold h WHERE h.scope_type = 'USER'
                                           AND h.scope_id = CAST(b.buyer_id AS CHAR) AND h.released_at IS NULL)
                         GROUP BY b.buyer_id HAVING COUNT(*) > :max LIMIT :n""")
                .param("max", BuyerAssetRules.MAX_VIEWS)
                .param("n", MAX_TRIM_BUYERS)
                .query(Long.class)
                .list();
        int total = 0;
        for (long buyerId : buyers) {
            total += BuyerAssetService.trimViews(jdbc, buyerId);
        }
        return total;
    }

    private int batch(String sql, Instant cutoff) {
        int total = 0;
        int n;
        do {
            n = jdbc.sql(sql)
                    .param("cutoff", LocalDateTime.ofInstant(cutoff, ZoneOffset.UTC))
                    .update();
            total += n;
        } while (n > 0);
        return total;
    }
}
