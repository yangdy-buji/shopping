package com.yuanyuan.chat.application;

import com.yuanyuan.common.job.JobHeartbeat;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 会话总结（设计 22-B2B 贸易站 §7.5）：条件更新认领，有新消息才重做，重跑安全。 */
@Component
@Profile("worker")
class ChatSummaryJob {

    static final String NAME = "chat.summary";

    private final ChatSummarizer summarizer;
    private final JobHeartbeat heartbeat;

    ChatSummaryJob(ChatSummarizer summarizer, JobHeartbeat heartbeat) {
        this.summarizer = summarizer;
        this.heartbeat = heartbeat;
    }

    @Scheduled(fixedDelayString = "PT15S", initialDelayString = "PT45S")
    @SchedulerLock(name = NAME, lockAtMostFor = "PT15M")
    public void run() {
        summarizer.runOnce();
        heartbeat.success(NAME);
    }
}
