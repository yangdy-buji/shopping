package com.yuanyuan.settlement.application;

import com.yuanyuan.common.job.JobHeartbeat;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 核对转账中的结算单；打开自动转账后也负责转出（iteration-5 #1068）。 */
@Component
@Profile("worker")
class SellerPayoutJob {

    static final String NAME = "settlement.seller-payout";

    private final SellerBillPayoutService payouts;
    private final JobHeartbeat heartbeat;

    SellerPayoutJob(SellerBillPayoutService payouts, JobHeartbeat heartbeat) {
        this.payouts = payouts;
        this.heartbeat = heartbeat;
    }

    @Scheduled(cron = "0 13/30 * * * *", zone = "${shop.site.business-zone}")
    @SchedulerLock(name = NAME, lockAtMostFor = "PT20M")
    public void run() {
        payouts.run();
        heartbeat.success(NAME);
    }
}
