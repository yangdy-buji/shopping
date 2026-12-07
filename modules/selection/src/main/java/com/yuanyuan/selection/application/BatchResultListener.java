package com.yuanyuan.selection.application;

import com.yuanyuan.common.event.ListenerExecutors;
import com.yuanyuan.events.agent.AiBatchCompleted;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * 订阅 {@code events.agent.AiBatchCompleted}（平台 SPI 计划 X2 步骤 1；设计变更 platform-spi #618）：只认 {@code purpose = selection.cluster}，
 * 继续等这个批次的那一天的流水线（第 3 步起要调 AI 与货源，不能在事务里，所以不用 {@code @ApplicationModuleListener} 自带的事务；
 * 幂等靠运行行的条件认领：同一批次第二次到达时运行已不在 WAITING_BATCH，直接返回）。事件丢了也不要紧：任务每小时轮询在等的运行。
 */
@Component
class BatchResultListener {

    private static final Logger log = LoggerFactory.getLogger(BatchResultListener.class);

    private final PipelineRunner runner;

    BatchResultListener(PipelineRunner runner) {
        this.runner = runner;
    }

    @Async(ListenerExecutors.SLOW)
    @TransactionalEventListener
    void on(AiBatchCompleted e) {
        if (!TopicClusterer.PURPOSE.equals(e.purpose())) {
            return;
        }
        long batchId;
        try {
            batchId = Long.parseLong(e.bizNo());
        } catch (NumberFormatException ex) {
            return;
        }
        runner.resumeBatch(batchId)
                .ifPresent(o -> log.info("selection cluster batch {} completed; pipeline {}", batchId, o.status()));
    }
}
