package com.yuanyuan.merchant.application;

import com.yuanyuan.common.job.JobHeartbeat;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 商家资料定期复核：提醒，逾期暂停（iteration-5 #1069）。 */
@Component
@Profile("worker")
class ProfileReviewJob {

    static final String NAME = "merchant.profile-review";

    private final ProfileReviewService reviews;
    private final JobHeartbeat heartbeat;

    ProfileReviewJob(ProfileReviewService reviews, JobHeartbeat heartbeat) {
        this.reviews = reviews;
        this.heartbeat = heartbeat;
    }

    @Scheduled(cron = "0 21 9 * * *", zone = "${shop.site.business-zone}")
    @SchedulerLock(name = NAME, lockAtMostFor = "PT20M")
    public void run() {
        reviews.run();
        heartbeat.success(NAME);
    }
}
