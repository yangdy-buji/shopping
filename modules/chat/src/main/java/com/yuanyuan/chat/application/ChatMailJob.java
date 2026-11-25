package com.yuanyuan.chat.application;

import com.yuanyuan.common.job.JobHeartbeat;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 聊天邮件：留言待处理（员工）、坐席回复而买家已离线（采购商）。与路由任务分开，发信慢不耽误路由。 */
@Component
@Profile("worker")
class ChatMailJob {

    static final String NAME = "chat.mail";

    private final ChatMails mails;
    private final JobHeartbeat heartbeat;

    ChatMailJob(ChatMails mails, JobHeartbeat heartbeat) {
        this.mails = mails;
        this.heartbeat = heartbeat;
    }

    @Scheduled(fixedDelayString = "PT20S", initialDelayString = "PT40S")
    @SchedulerLock(name = NAME, lockAtMostFor = "PT10M")
    public void run() {
        mails.sendPending();
        mails.sendOffline();
        heartbeat.success(NAME);
    }
}
