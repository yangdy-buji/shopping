package com.yuanyuan.settlement.application;

import com.yuanyuan.common.job.JobHeartbeat;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 商家月度结算单（iteration-5 #1064）：每天凌晨跑一次，正常在每月 1 日出上月的单，之后几天只补漏。 */
@Component
@Profile("worker")
class SellerBillJob {

    static final String NAME = "settlement.seller-bill";

    private static final Logger log = LoggerFactory.getLogger(SellerBillJob.class);

    private final SellerBillService bills;
    private final JobHeartbeat heartbeat;

    SellerBillJob(SellerBillService bills, JobHeartbeat heartbeat) {
        this.bills = bills;
        this.heartbeat = heartbeat;
    }

    @Scheduled(cron = "0 17 3 * * *", zone = "${shop.site.business-zone}")
    @SchedulerLock(name = NAME, lockAtMostFor = "PT30M")
    public void run() {
        int created = bills.createMonthlyBills();
        if (created > 0) {
            log.info("{} seller settlement bills created", created);
        }
        heartbeat.success(NAME);
    }
}
