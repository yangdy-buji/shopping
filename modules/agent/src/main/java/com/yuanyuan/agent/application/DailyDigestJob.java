package com.yuanyuan.agent.application;

import com.yuanyuan.common.job.JobHeartbeat;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 每日经营摘要邮件（平台 SPI 计划 N3 步骤 4）：worker，洛杉矶业务日每天 07:00 汇总前一业务日，见 {@link DailyDigestService}。
 * 开关 {@code agent.daily-digest} 关闭时什么都不做。发送按 {@code digest:<业务日>:<员工 id>} 幂等，重跑与手动执行不重复发信。
 */
@Component
@Profile("worker")
class DailyDigestJob {

    static final String NAME = "agent.daily-digest";
    static final String CRON = "0 0 7 * * *";
    static final String ZONE = "${shop.site.business-zone}";

    private final DailyDigestService digest;
    private final JobHeartbeat heartbeat;

    DailyDigestJob(DailyDigestService digest, JobHeartbeat heartbeat) {
        this.digest = digest;
        this.heartbeat = heartbeat;
    }

    @Scheduled(cron = CRON, zone = ZONE)
    @SchedulerLock(name = NAME, lockAtMostFor = "PT30M")
    public void run() {
        digest.runForPreviousDay();
        heartbeat.success(NAME);
    }
}
