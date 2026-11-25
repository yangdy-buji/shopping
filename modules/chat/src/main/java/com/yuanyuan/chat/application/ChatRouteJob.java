package com.yuanyuan.chat.application;

import com.yuanyuan.common.job.JobHeartbeat;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 会话路由（设计 22-B2B 贸易站 §6.2）：每 10 秒处理等待超时、坐席离线未回、闲置关闭，另看护待处理与 AI 预算。锁行后复核，重跑安全。 */
@Component
@Profile("worker")
class ChatRouteJob {

    static final String NAME = "chat.route";

    private final ChatRoute route;
    private final ChatWatch watch;
    private final JobHeartbeat heartbeat;

    ChatRouteJob(ChatRoute route, ChatWatch watch, JobHeartbeat heartbeat) {
        this.route = route;
        this.watch = watch;
        this.heartbeat = heartbeat;
    }

    @Scheduled(fixedDelayString = "PT10S", initialDelayString = "PT30S")
    @SchedulerLock(name = NAME, lockAtMostFor = "PT5M")
    public void run() {
        route.runOnce();
        watch.runOnce();
        heartbeat.success(NAME);
    }
}
