package com.yuanyuan.selection.application;

import com.yuanyuan.common.job.JobHeartbeat;
import com.yuanyuan.selection.infrastructure.DecisionRepository;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 一键上架的自动推进 {@code selection.listing-flow}（worker；平台 SPI 计划 X3）：每 5 分钟扫到期的实例——等待中的步骤（发品审核、价格审批、
 * 库存同步）轮询一次，可重试的失败按 5 分钟 × 2^次数重试（最多 {@code selection.listing.max-auto-retries} 次，之后等人在详情页重试）。
 * 总开关 {@code selection.enabled} 关闭时跳过；一键上架开关关闭不影响已开始的流程。可手动执行（JobCatalog.MANUAL_ALLOWED）。
 */
@Component
@Profile("worker")
class ListingFlowRetryJob {

    static final String NAME = "selection.listing-flow";
    static final int BATCH = 50;

    private static final Logger log = LoggerFactory.getLogger(ListingFlowRetryJob.class);

    private final DecisionRepository repo;
    private final ListingFlow flow;
    private final SelectionSettings selection;
    private final JobHeartbeat heartbeat;
    private final Clock clock;

    ListingFlowRetryJob(
            DecisionRepository repo,
            ListingFlow flow,
            SelectionSettings selection,
            JobHeartbeat heartbeat,
            Clock clock) {
        this.repo = repo;
        this.flow = flow;
        this.selection = selection;
        this.heartbeat = heartbeat;
        this.clock = clock;
    }

    @Scheduled(cron = "0 */5 * * * *")
    @SchedulerLock(name = NAME, lockAtMostFor = "PT30M")
    public void run() {
        if (selection.enabled()) {
            runDue();
        }
        heartbeat.success(NAME);
    }

    /** 推进到期的实例，返回处理个数。 */
    int runDue() {
        int n = 0;
        for (long decisionId : repo.dueListings(LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC), BATCH)) {
            try {
                flow.resume(decisionId, false);
                n++;
            } catch (RuntimeException e) {
                log.warn(
                        "listing flow resume failed decision={} error={}",
                        decisionId,
                        e.getClass().getSimpleName());
            }
        }
        return n;
    }
}
