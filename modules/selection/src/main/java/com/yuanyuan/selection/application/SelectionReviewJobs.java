package com.yuanyuan.selection.application;

import com.yuanyuan.common.job.JobHeartbeat;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 复盘的两个定时任务（worker；平台 SPI 计划 X4；登记 JobCatalog.MANUAL_ALLOWED 与专题「超时与定时任务」）：
 *
 * <ul>
 *   <li>{@code selection.review-cards}：每天站点业务日时区 06:15，维护货源缺货起点并生成到期的复盘卡片；
 *   <li>{@code selection.hit-rate}：每天站点业务日时区 06:45，回填 30 天结果、重算 AI 采纳率与命中率月度汇总、来源可信度。
 * </ul>
 *
 * 开关 {@code selection.enabled} 与 {@code selection.review} 任一关闭即跳过（心跳照写）。逻辑在常驻服务里，集成测试在 web 角色直接调用。
 */
@Component
@Profile("worker")
class SelectionReviewJobs {

    static final String CARDS = "selection.review-cards";
    static final String HIT_RATE = "selection.hit-rate";

    private static final Logger log = LoggerFactory.getLogger(SelectionReviewJobs.class);

    private final ReviewCardService cards;
    private final HitRateService hitRates;
    private final ReviewSettings settings;
    private final JobHeartbeat heartbeat;

    SelectionReviewJobs(
            ReviewCardService cards, HitRateService hitRates, ReviewSettings settings, JobHeartbeat heartbeat) {
        this.cards = cards;
        this.hitRates = hitRates;
        this.settings = settings;
        this.heartbeat = heartbeat;
    }

    @Scheduled(cron = "0 15 6 * * *", zone = "${shop.site.business-zone}")
    @SchedulerLock(name = CARDS, lockAtMostFor = "PT2H")
    public void reviewCards() {
        if (settings.enabled()) {
            int n = cards.generateDue();
            log.info("selection review cards generated={}", n);
        }
        heartbeat.success(CARDS);
    }

    @Scheduled(cron = "0 45 6 * * *", zone = "${shop.site.business-zone}")
    @SchedulerLock(name = HIT_RATE, lockAtMostFor = "PT1H")
    public void hitRate() {
        if (settings.enabled()) {
            int n = hitRates.refresh();
            log.info("selection hit-rate outcomes={}", n);
        }
        heartbeat.success(HIT_RATE);
    }
}
