package com.yuanyuan.notification.application;

import com.yuanyuan.common.job.JobHeartbeat;
import com.yuanyuan.common.job.JobRound;
import com.yuanyuan.notification.api.NotificationSendApi.SendNowCommand;
import com.yuanyuan.notification.api.NotificationSendApi.SendOptions;
import java.util.List;
import java.util.Optional;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 同步发送重投（变更 iteration-5 #453）：每分钟取到期的 {@link SyncRetryPayloads}，经 {@link NotificationSendService#deliverDurable} 重发，
 * 退避、次数上限、幂等都复用发送日志（条件更新，并发只有一方发）。过期仍未发出的置 FAILED 并计指标，载荷删除。
 * 单条失败不影响其他条，日志只有模板与原因类型，不含地址与正文。
 */
@Component
@Profile("worker")
class SyncSendRetryJob {

    private static final Logger log = LoggerFactory.getLogger(SyncSendRetryJob.class);

    static final String NAME = "notification.sync-send-retry";
    static final int BATCH = 200;

    private final SyncRetryPayloads payloads;
    private final NotificationSendService sender;
    private final JobHeartbeat heartbeat;

    SyncSendRetryJob(SyncRetryPayloads payloads, NotificationSendService sender, JobHeartbeat heartbeat) {
        this.payloads = payloads;
        this.sender = sender;
        this.heartbeat = heartbeat;
    }

    @Scheduled(cron = "30 * * * * *")
    @SchedulerLock(name = NAME, lockAtMostFor = "PT10M")
    public void run() {
        expire();
        retryDue();
        heartbeat.success(NAME);
    }

    void expire() {
        for (SyncRetryPayloads.Stored s : payloads.expired(BATCH)) {
            JobRound.item();
            sender.giveUpExpired(s);
            payloads.clear(s);
            log.error("sync notification retry expired: template={}", s.templateCode());
        }
    }

    void retryDue() {
        List<SyncRetryPayloads.Stored> due = payloads.due(BATCH);
        for (SyncRetryPayloads.Stored s : due) {
            JobRound.item();
            try {
                payloads.lease(s);
                SendNowCommand cmd = payloads.open(s);
                Optional<SendOptions> options = payloads.options(s);
                if (options.isPresent()) {
                    sender.deliverDurable(cmd, options.get());
                } else {
                    sender.deliverDurable(cmd);
                }
            } catch (RuntimeException e) {
                JobRound.itemFailed();
                // 消息类型也可能带地址（JavaMail），只记异常类名
                log.warn(
                        "sync notification retry failed: template={} cause={}",
                        s.templateCode(),
                        e.getClass().getSimpleName());
            }
        }
    }
}
