package com.yuanyuan.payment.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.job.JobHeartbeat;
import java.time.LocalDate;
import java.time.ZoneOffset;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 渠道日对账任务 payment.reconcile（worker，每天 UTC 03:00，对前一 UTC 日；切片 P A18，变更 iteration-4 #363）。逻辑见 {@link ReconcileService}。
 * 渠道拉取失败时批次记 FAILED、不写心跳（心跳超时告警），次日或后台手动重跑；同一天重跑幂等。
 */
@Component
@Profile("worker")
class ReconcileJob {

    private static final Logger log = LoggerFactory.getLogger(ReconcileJob.class);
    static final String NAME = "payment.reconcile";

    private final ReconcileService reconcile;
    private final PaySupport s;
    private final JobHeartbeat heartbeat;

    ReconcileJob(ReconcileService reconcile, PaySupport s, JobHeartbeat heartbeat) {
        this.reconcile = reconcile;
        this.s = s;
        this.heartbeat = heartbeat;
    }

    @Scheduled(cron = "0 0 3 * * *", zone = "UTC")
    @SchedulerLock(name = NAME, lockAtMostFor = "PT2H")
    public void run() {
        LocalDate day = LocalDate.ofInstant(s.now(), ZoneOffset.UTC).minusDays(1);
        boolean ok = true;
        for (String provider : ReconcileService.PROVIDERS) {
            try {
                reconcile.runReconcile(provider, day);
            } catch (BizException e) {
                ok = false;
                log.error("payment.reconcile {} {} failed: {}", provider, day, e.code());
            }
        }
        if (ok) {
            heartbeat.success(NAME);
        }
    }
}
