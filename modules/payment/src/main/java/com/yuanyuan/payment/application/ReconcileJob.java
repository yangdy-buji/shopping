package com.yuanyuan.payment.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.config.FeatureFlags;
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
 * 功能开关按渠道（默认关闭，变更 #368、iteration-5 #108）：stripe 看 {@link #FLAG}，paypal 看 payment.reconcile.paypal；
 * 模拟服务只有样例或局部数据，dev / staging 打开会产生无意义的差异；全部关闭时只写心跳。
 */
@Component
@Profile("worker")
class ReconcileJob {

    private static final Logger log = LoggerFactory.getLogger(ReconcileJob.class);
    static final String NAME = "payment.reconcile";
    static final String FLAG = "payment.reconcile";

    /** 渠道各自的开关（迭代 5 切片 5E，变更 iteration-5 #108）：stripe 沿用 payment.reconcile，其他渠道为 payment.reconcile.{provider}。 */
    static String flagOf(String provider) {
        return CheckoutPaymentService.STRIPE.equals(provider) ? FLAG : FLAG + "." + provider;
    }

    private final ReconcileService reconcile;
    private final PaySupport s;
    private final JobHeartbeat heartbeat;
    private final FeatureFlags flags;

    ReconcileJob(ReconcileService reconcile, PaySupport s, JobHeartbeat heartbeat, FeatureFlags flags) {
        this.reconcile = reconcile;
        this.s = s;
        this.heartbeat = heartbeat;
        this.flags = flags;
    }

    @Scheduled(cron = "0 0 3 * * *", zone = "UTC")
    @SchedulerLock(name = NAME, lockAtMostFor = "PT2H")
    public void run() {
        LocalDate day = LocalDate.ofInstant(s.now(), ZoneOffset.UTC).minusDays(1);
        boolean ok = true;
        for (String provider : new java.util.TreeSet<>(ReconcileService.PROVIDERS)) {
            if (!flags.isOn(flagOf(provider))) {
                log.info("payment.reconcile {} skipped: feature flag {} is off", provider, flagOf(provider));
                continue;
            }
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
