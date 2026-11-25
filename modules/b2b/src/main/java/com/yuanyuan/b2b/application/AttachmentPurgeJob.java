package com.yuanyuan.b2b.application;

import com.yuanyuan.common.job.JobHeartbeat;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 每小时清理没被询盘引用的附件（设计 22-B2B 贸易站 §5.2），并重试匿名化后没删成的附件对象。 */
@Component("b2bAttachmentPurgeJob")
@Profile("worker")
class AttachmentPurgeJob {

    static final String NAME = "b2b.attachment-purge";

    private final AttachmentService service;
    private final ContactAnonymizer anonymizer;
    private final JobHeartbeat heartbeat;

    AttachmentPurgeJob(AttachmentService service, ContactAnonymizer anonymizer, JobHeartbeat heartbeat) {
        this.service = service;
        this.anonymizer = anonymizer;
        this.heartbeat = heartbeat;
    }

    @Scheduled(cron = "0 17 * * * *")
    @SchedulerLock(name = NAME, lockAtMostFor = "PT15M")
    public void run() {
        RuntimeException failed = null;
        try {
            service.purge();
        } catch (RuntimeException e) {
            failed = e;
        }
        // 前一步出错也要做，各管各的；都出错时两个都留下
        try {
            anonymizer.purgePending();
        } catch (RuntimeException e) {
            if (failed == null) {
                failed = e;
            } else {
                failed.addSuppressed(e);
            }
        }
        if (failed != null) {
            throw failed;
        }
        heartbeat.success(NAME);
    }
}
