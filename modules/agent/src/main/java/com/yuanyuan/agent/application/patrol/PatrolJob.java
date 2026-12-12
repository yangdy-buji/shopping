package com.yuanyuan.agent.application.patrol;

import com.yuanyuan.agent.api.PatrolApi;
import com.yuanyuan.common.job.JobHeartbeat;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 每日主动巡检（平台 SPI 计划 AI1 第二批步骤 5，platform-spi #584）：worker，每天站点业务日时区 06:40（经营日报 07:00 之前），见 {@link PatrolService}。
 * 开关 {@code agent.patrol} 关闭时什么都不做；同一规则同一对象 7 天内不重复写收件箱，重跑与手动执行幂等。
 */
@Component
@Profile("worker")
class PatrolJob {

    static final String NAME = "agent.patrol";
    static final String CRON = "0 40 6 * * *";
    static final String ZONE = "${shop.site.business-zone}";

    private final PatrolApi patrol;
    private final JobHeartbeat heartbeat;

    PatrolJob(PatrolApi patrol, JobHeartbeat heartbeat) {
        this.patrol = patrol;
        this.heartbeat = heartbeat;
    }

    @Scheduled(cron = CRON, zone = ZONE)
    @SchedulerLock(name = NAME, lockAtMostFor = "PT30M")
    public void run() {
        patrol.runNow();
        heartbeat.success(NAME);
    }
}
