package com.yuanyuan.trade.application.order;

import com.yuanyuan.common.job.JobHeartbeat;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 支付单与退款单业务身份回填（平台 SPI 计划 A4，变更 platform-spi #19；worker）：启动后 2 分钟跑一轮，之后每小时一轮。
 * 用周期执行而不是只在启动时跑一次：迁移后、新版本全部就绪前，旧版本实例仍可能写入空值行；补齐后每轮只是一次带索引的空查询。
 * 调度锁防多个 worker 同时跑；逻辑在 {@link PaymentBizCodeBackfill}（只写空值行，幂等，可手动执行）。
 */
@Component
@Profile("worker")
class PaymentBizCodeBackfillJob {

    static final String NAME = "trade.payment-biz-code-backfill";

    private final PaymentBizCodeBackfill backfill;
    private final JobHeartbeat heartbeat;

    PaymentBizCodeBackfillJob(PaymentBizCodeBackfill backfill, JobHeartbeat heartbeat) {
        this.backfill = backfill;
        this.heartbeat = heartbeat;
    }

    @Scheduled(
            initialDelayString = "${shop.trade.payment-biz-code-backfill.initial-delay:PT2M}",
            fixedDelayString = "${shop.trade.payment-biz-code-backfill.interval:PT1H}")
    @SchedulerLock(name = NAME, lockAtMostFor = "PT30M")
    public void run() {
        backfill.run();
        heartbeat.success(NAME);
    }
}
