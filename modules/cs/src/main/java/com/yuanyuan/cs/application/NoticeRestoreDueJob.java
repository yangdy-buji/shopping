package com.yuanyuan.cs.application;

import com.yuanyuan.common.job.JobHeartbeat;
import com.yuanyuan.cs.infrastructure.NoticeMapper;
import java.time.Clock;
import java.util.List;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 反通知等待期届满提醒（设计 §6：按 report_notice.idx_restore_due 每日扫描，到期提醒法务确认恢复或维持，不自动恢复；专题“超时与定时任务”）。
 * 截止以 restore_due_at 为准，逐单条件更新 restore_reminded_at（只提醒一次）；工作台待办 NOTICE_RESTORE_DUE 读时判定，不依赖本任务。
 */
@Component
@Profile("worker")
class NoticeRestoreDueJob {

    static final String NAME = "cs.notice-restore-due";
    static final int BATCH = 200;

    private static final Logger log = LoggerFactory.getLogger(NoticeRestoreDueJob.class);

    private final NoticeMapper notices;
    private final NoticeService service;
    private final JobHeartbeat heartbeat;
    private final TransactionTemplate tx;
    private final Clock clock;

    NoticeRestoreDueJob(
            NoticeMapper notices,
            NoticeService service,
            JobHeartbeat heartbeat,
            PlatformTransactionManager txm,
            Clock clock) {
        this.notices = notices;
        this.service = service;
        this.heartbeat = heartbeat;
        this.tx = new TransactionTemplate(txm);
        this.clock = clock;
    }

    @Scheduled(cron = "0 23 7 * * *", zone = "${shop.site.business-zone}")
    @SchedulerLock(name = NAME, lockAtMostFor = "PT30M")
    public void run() {
        sweep();
        heartbeat.success(NAME);
    }

    int sweep() {
        int n = 0;
        List<String> due;
        do {
            due = notices.restoreDue(CsSupport.ldt(clock.instant()), BATCH);
            int round = 0;
            for (String caseNo : due) {
                if (Boolean.TRUE.equals(tx.execute(st -> service.remindRestoreDue(caseNo)))) {
                    round++;
                }
            }
            n += round;
            if (round == 0) {
                break;
            }
        } while (due.size() == BATCH);
        if (n > 0) {
            log.info("cs notice restore-due reminders: {}", n);
        }
        return n;
    }
}
