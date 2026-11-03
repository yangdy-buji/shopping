package com.yuanyuan.product.application.review;

import com.yuanyuan.common.job.JobHeartbeat;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 评价定时任务（worker 角色；Spring 调度 + ShedLock；专题“超时与定时任务”：截止以业务表字段为准，扫表 + 读时判定）。
 * 逻辑在 {@link ReviewInvitationService}，测试直接调用。
 */
@Component
@Profile("worker")
class ReviewJobs {

    private static final Logger log = LoggerFactory.getLogger(ReviewJobs.class);

    private final ReviewInvitationService invitations;
    private final JobHeartbeat heartbeat;

    ReviewJobs(ReviewInvitationService invitations, JobHeartbeat heartbeat) {
        this.invitations = invitations;
        this.heartbeat = heartbeat;
    }

    /** 邀评：每 15 分钟。 */
    @Scheduled(cron = "0 */15 * * * *")
    @SchedulerLock(name = "product.review-invite", lockAtMostFor = "PT30M", lockAtLeastFor = "PT5S")
    public void invite() {
        int n = invitations.inviteDue();
        if (n > 0) {
            log.info("review invitations due: {}", n);
        }
        heartbeat.success("product.review-invite");
    }

    /** 资格到期：每小时。 */
    @Scheduled(cron = "0 20 * * * *")
    @SchedulerLock(name = "product.review-expire", lockAtMostFor = "PT2H", lockAtLeastFor = "PT5S")
    public void expire() {
        int n = invitations.expire();
        if (n > 0) {
            log.info("review eligibilities expired: {}", n);
        }
        heartbeat.success("product.review-expire");
    }
}
