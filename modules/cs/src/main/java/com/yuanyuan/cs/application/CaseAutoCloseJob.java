package com.yuanyuan.cs.application;

import com.yuanyuan.common.job.JobHeartbeat;
import com.yuanyuan.cs.api.CaseStatus;
import com.yuanyuan.cs.infrastructure.CaseMapper;
import com.yuanyuan.cs.infrastructure.CaseRow;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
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
 * 工单自动关闭（设计 §6 的两项扫描；专题“超时与定时任务”）：每小时扫 RESOLVED 满 7 天未重开的工单置 CLOSED、WAIT_REQUESTER 7 天无回复置 CLOSED（NO_RESPONSE）。
 * 截止以 resolved_at（结案时间）与 sla_paused_at（进入等待买家的时间）为准，逐单条件更新；超时升级见 CaseSlaJob。
 */
@Component
@Profile("worker")
class CaseAutoCloseJob {

    static final String NAME = "cs.case-auto-close";
    static final Duration AFTER = Duration.ofDays(7);
    static final int BATCH = 200;

    private static final Logger log = LoggerFactory.getLogger(CaseAutoCloseJob.class);

    private final CaseMapper cases;
    private final RequesterCaseService service;
    private final JobHeartbeat heartbeat;
    private final TransactionTemplate tx;
    private final Clock clock;

    CaseAutoCloseJob(
            CaseMapper cases,
            RequesterCaseService service,
            JobHeartbeat heartbeat,
            PlatformTransactionManager txm,
            Clock clock) {
        this.cases = cases;
        this.service = service;
        this.heartbeat = heartbeat;
        this.tx = new TransactionTemplate(txm);
        this.clock = clock;
    }

    @Scheduled(cron = "0 17 * * * *", zone = "${shop.site.business-zone}")
    @SchedulerLock(name = NAME, lockAtMostFor = "PT30M")
    public void run() {
        sweep();
        heartbeat.success(NAME);
    }

    int sweep() {
        LocalDateTime before = CsSupport.ldt(clock.instant().minus(AFTER));
        int closed = 0;
        for (CaseStatus s : List.of(CaseStatus.RESOLVED, CaseStatus.WAIT_REQUESTER)) {
            List<CaseRow> batch;
            do {
                batch = s == CaseStatus.RESOLVED
                        ? cases.resolvedBefore(before, BATCH)
                        : cases.waitingSince(before, BATCH);
                int n = 0;
                for (CaseRow r : batch) {
                    // 逐条隔离（变更 iteration-5 #828）：一张工单关不掉（并发改动、数据问题）不中断后面的，下一轮再试
                    try {
                        Boolean ok = tx.execute(st -> service.autoClose(r));
                        if (Boolean.TRUE.equals(ok)) {
                            n++;
                        }
                    } catch (RuntimeException e) {
                        log.error(
                                "cs auto-close failed: case={} cause={}",
                                r.caseNo,
                                e.getClass().getSimpleName());
                    }
                }
                closed += n;
                if (n == 0) {
                    break;
                }
            } while (batch.size() == BATCH);
        }
        if (closed > 0) {
            log.info("cs auto-closed {} cases", closed);
        }
        return closed;
    }
}
