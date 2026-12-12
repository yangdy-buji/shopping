package com.yuanyuan.agent.application.triggers;

import com.yuanyuan.common.job.JobHeartbeat;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 每周促销方案（AI1 第三批，platform-spi #594）：worker，每周一站点业务日时区 07:30，见 {@link MoneyTriggers#planPromotion}。开关关闭时什么都不做。 */
@Component
@Profile("worker")
class PromotionPlanJob {

    static final String NAME = "agent.promotion-plan";

    private final MoneyTriggers triggers;
    private final JobHeartbeat heartbeat;

    PromotionPlanJob(MoneyTriggers triggers, JobHeartbeat heartbeat) {
        this.triggers = triggers;
        this.heartbeat = heartbeat;
    }

    @Scheduled(cron = "0 30 7 * * MON", zone = "${shop.site.business-zone}")
    @SchedulerLock(name = NAME, lockAtMostFor = "PT30M")
    public void run() {
        triggers.planPromotion();
        heartbeat.success(NAME);
    }
}
