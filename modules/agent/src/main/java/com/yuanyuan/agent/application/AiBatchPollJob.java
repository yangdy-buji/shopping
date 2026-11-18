package com.yuanyuan.agent.application;

import com.yuanyuan.common.job.JobHeartbeat;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * AI 批量批次轮询（平台 SPI 计划 N1 步骤 6）：每 5 分钟取到期的处理中批次（每轮最多 20 个），查提供方状态；结束的取结果、写各条审计与花费、
 * 发布 {@code AiBatchCompleted}（与批次状态同一事务，条件更新防重复）。不看开关 {@code agent.ai}：已提交的批次已经计费，关掉开关后照样收尾。
 */
@Component
@Profile("worker")
class AiBatchPollJob {

    static final String NAME = "agent.ai-batch-poll";
    static final int BATCH_LIMIT = 20;

    private final AiModelGateway gateway;
    private final JobHeartbeat heartbeat;

    AiBatchPollJob(AiModelGateway gateway, JobHeartbeat heartbeat) {
        this.gateway = gateway;
        this.heartbeat = heartbeat;
    }

    @Scheduled(fixedDelayString = "PT5M", initialDelayString = "PT2M")
    @SchedulerLock(name = NAME, lockAtMostFor = "PT10M")
    public void poll() {
        gateway.pollDue(BATCH_LIMIT);
        heartbeat.success(NAME);
    }
}
