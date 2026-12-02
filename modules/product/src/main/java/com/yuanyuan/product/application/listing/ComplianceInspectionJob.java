package com.yuanyuan.product.application.listing;

import com.yuanyuan.common.job.JobHeartbeat;
import com.yuanyuan.product.api.ComplianceRulesApi;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 已上架商品合规巡检（管理后台 #5；登记在专题“超时与定时任务”）。规则发布后想立刻看结果，可在后台定时任务页手动执行。 */
@Component
@Profile("worker")
class ComplianceInspectionJob {

    static final String NAME = "product.compliance-inspection";

    private final ComplianceRulesApi rules;
    private final JobHeartbeat heartbeat;

    ComplianceInspectionJob(ComplianceRulesApi rules, JobHeartbeat heartbeat) {
        this.rules = rules;
        this.heartbeat = heartbeat;
    }

    @Scheduled(cron = "0 37 3 * * *", zone = "${shop.site.business-zone}")
    @SchedulerLock(name = NAME, lockAtMostFor = "PT1H", lockAtLeastFor = "PT5S")
    public void run() {
        rules.scan();
        heartbeat.success(NAME);
    }
}
