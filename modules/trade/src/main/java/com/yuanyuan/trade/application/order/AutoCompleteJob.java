package com.yuanyuan.trade.application.order;

import com.yuanyuan.common.job.JobHeartbeat;
import com.yuanyuan.common.job.JobRound;
import java.util.List;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 订单自动完成（交易“订单完成判定”执行步骤 1–3；专题“超时与定时任务”）：每 10 分钟扫 trade_order.idx_auto_complete
 * （status = SHIPPED、auto_complete_held = 0、auto_complete_at ≤ 现在），按截止时间升序逐单条件更新并发 OrderCompleted（单单事务）。
 */
@Component
@Profile("worker")
class AutoCompleteJob {

    static final String NAME = "trade.auto-complete";
    private static final Logger log = LoggerFactory.getLogger(AutoCompleteJob.class);

    private final OrderCompletionService completion;
    private final TransactionTemplate tx;
    private final JobHeartbeat heartbeat;

    AutoCompleteJob(OrderCompletionService completion, TransactionTemplate tx, JobHeartbeat heartbeat) {
        this.completion = completion;
        this.tx = tx;
        this.heartbeat = heartbeat;
    }

    @Scheduled(cron = "0 */10 * * * *")
    @SchedulerLock(name = NAME, lockAtMostFor = "PT9M")
    public void run() {
        scan();
        heartbeat.success(NAME);
    }

    /** 一轮扫描；返回完成的子单数。 */
    int scan() {
        int done = 0;
        for (int round = 0; round < 50; round++) {
            List<String> due = completion.due(200);
            if (due.isEmpty()) {
                break;
            }
            int progressed = 0;
            for (String orderNo : due) {
                JobRound.item();
                try {
                    if (Boolean.TRUE.equals(tx.execute(s -> completion.completeIfDue(orderNo)))) {
                        done++;
                        progressed++;
                    }
                } catch (RuntimeException e) {
                    JobRound.itemFailed();
                    log.warn("auto complete failed, will retry next round: order={}", orderNo, e);
                }
            }
            if (progressed == 0 || due.size() < 200) {
                break;
            }
        }
        return done;
    }
}
