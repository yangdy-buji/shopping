package com.yuanyuan.trade.application.order;

import com.yuanyuan.common.job.JobHeartbeat;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 召回通知分批发送（专题“超时与定时任务”：RecallNoticeJob（交易），设计 5 分钟，这里每分钟以缩短大召回的触达时间；变更 iteration-5 #68）：
 * 未完成的召回任务各推进一轮（扫描、关待支付单、发 OrderRecallRefundRequired、到补扫时间进入第 2 轮）。
 */
@Component
@Profile("worker")
class RecallNoticeJob {

    static final String NAME = "trade.recall-notice";

    private final RecallNoticeService notices;
    private final JobHeartbeat heartbeat;

    RecallNoticeJob(RecallNoticeService notices, JobHeartbeat heartbeat) {
        this.notices = notices;
        this.heartbeat = heartbeat;
    }

    @Scheduled(cron = "30 * * * * *")
    @SchedulerLock(name = NAME, lockAtMostFor = "PT5M")
    public void run() {
        notices.runAll();
        heartbeat.success(NAME);
    }
}
