package com.yuanyuan.search.application;

import com.yuanyuan.common.job.JobHeartbeat;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 搜索运营定时任务（worker，切片 U2；登记到专题“超时与定时任务”）。失败不上报心跳，由心跳告警发现。 */
@Component
@Profile("worker")
class SearchOpsJobs {

    private static final Logger log = LoggerFactory.getLogger(SearchOpsJobs.class);
    static final String SUGGEST_SYNC = "search.suggest-sync";
    static final String HOT_TERMS = "search.hot-terms";
    static final String SITEMAP_GENERATE = "search.sitemap-generate";
    static final String SITEMAP_RECONCILE = "search.sitemap-reconcile";
    static final String MERCHANT_FEED_GENERATE = "search.merchant-feed-generate";
    static final String MERCHANT_FEED_RECONCILE = "search.merchant-feed-reconcile";

    private final SuggestTermSync suggest;
    private final HotTermSynthesizer hot;
    private final SitemapService sitemap;
    private final MerchantFeedService merchantFeed;
    private final JobHeartbeat heartbeat;

    SearchOpsJobs(
            SuggestTermSync suggest,
            HotTermSynthesizer hot,
            SitemapService sitemap,
            MerchantFeedService merchantFeed,
            JobHeartbeat heartbeat) {
        this.suggest = suggest;
        this.hot = hot;
        this.sitemap = sitemap;
        this.merchantFeed = merchantFeed;
        this.heartbeat = heartbeat;
    }

    /** 每 5 分钟把干预词、热搜词、类目名同步到 suggest_term。 */
    @Scheduled(cron = "0 */5 * * * *")
    @SchedulerLock(name = SUGGEST_SYNC, lockAtMostFor = "PT4M")
    public void syncSuggest() {
        run(SUGGEST_SYNC, suggest::syncAll);
    }

    /** 每天 03:40（站点业务日时区）按近 7 天统计合成热搜词，并清理过期统计。 */
    @Scheduled(cron = "0 40 3 * * *", zone = "${shop.site.business-zone}")
    @SchedulerLock(name = HOT_TERMS, lockAtMostFor = "PT30M")
    public void hotTerms() {
        run(HOT_TERMS, () -> {
            hot.synthesize();
            int purged = hot.purgeStats();
            log.info("search hot terms synthesized, {} old stat rows purged", purged);
        });
    }

    /** 每 15 分钟生成 sitemap（内容没变的文件不重写）。 */
    @Scheduled(cron = "0 7/15 * * * *")
    @SchedulerLock(name = SITEMAP_GENERATE, lockAtMostFor = "PT10M")
    public void generateSitemap() {
        run(SITEMAP_GENERATE, sitemap::generate);
    }

    /** 每天 03:10（站点业务日时区）全量校正 sitemap_entry：补漏、移除、清理保留期满的停产款。 */
    @Scheduled(cron = "0 10 3 * * *", zone = "${shop.site.business-zone}")
    @SchedulerLock(name = SITEMAP_RECONCILE, lockAtMostFor = "PT30M")
    public void reconcileSitemap() {
        run(SITEMAP_RECONCILE, sitemap::reconcile);
    }

    /**
     * 生成 Google Merchant Center 商品 feed（K4）：默认每小时第 37 分（{@code shop.search.merchant-feed.cron}），
     * 每条回查商品、价格、库存，内容没变不重写；开关关闭时跳过。
     */
    @Scheduled(cron = "${shop.search.merchant-feed.cron:0 37 * * * *}")
    @SchedulerLock(name = MERCHANT_FEED_GENERATE, lockAtMostFor = "PT30M")
    public void generateMerchantFeed() {
        run(MERCHANT_FEED_GENERATE, merchantFeed::generate);
    }

    /** 每天 03:25（站点业务日时区）校正 merchant_feed_item：补漏在售 offer、删除离线超过 30 天的条目；开关关闭时跳过。 */
    @Scheduled(cron = "0 25 3 * * *", zone = "${shop.site.business-zone}")
    @SchedulerLock(name = MERCHANT_FEED_RECONCILE, lockAtMostFor = "PT30M")
    public void reconcileMerchantFeed() {
        run(MERCHANT_FEED_RECONCILE, () -> {
            if (merchantFeed.enabled()) {
                merchantFeed.reconcile();
            }
        });
    }

    private void run(String job, Runnable work) {
        try {
            work.run();
            heartbeat.success(job);
        } catch (RuntimeException e) {
            log.warn("{} failed: {}", job, e.toString());
        }
    }
}
