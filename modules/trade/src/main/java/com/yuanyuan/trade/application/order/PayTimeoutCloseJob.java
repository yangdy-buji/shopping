package com.yuanyuan.trade.application.order;

import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.job.JobHeartbeat;
import com.yuanyuan.common.job.JobRound;
import com.yuanyuan.trade.api.CloseReason;
import com.yuanyuan.trade.api.OperatorType;
import com.yuanyuan.trade.infrastructure.TradeSqlMapper;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 付款超时关单（专题“超时与定时任务”：扫表 + 读时判定；一期不用延时消息）：每分钟扫描 pay_deadline 已到（宽限 1 分钟，与支付确认的宽限一致）
 * 且 close_retry_at 已到的待付款父单，逐个调 {@link OrderCloseService#close}（条件更新保证只关一次）。付款时限默认 15 分钟（sys_config
 * trade.pay-timeout，库存紧张 trade.pay-timeout-low-stock 5 分钟），在下单时写入 pay_deadline。
 */
@Component
@Profile("worker")
class PayTimeoutCloseJob {

    static final String NAME = "trade.pay-timeout-close";
    private static final Logger log = LoggerFactory.getLogger(PayTimeoutCloseJob.class);

    private final TradeSqlMapper sql;
    private final OrderCloseService closer;
    private final SysConfig config;
    private final JobHeartbeat heartbeat;
    private final Clock clock;

    PayTimeoutCloseJob(
            TradeSqlMapper sql, OrderCloseService closer, SysConfig config, JobHeartbeat heartbeat, Clock clock) {
        this.sql = sql;
        this.closer = closer;
        this.config = config;
        this.heartbeat = heartbeat;
        this.clock = clock;
    }

    @Scheduled(cron = "0 * * * * *")
    @SchedulerLock(name = NAME, lockAtMostFor = "PT5M")
    public void run() {
        scan();
        heartbeat.success(NAME);
    }

    /** 一轮扫描；返回关闭的父单数。 */
    int scan() {
        Instant now = clock.instant();
        Duration grace = config.getDuration("trade.pay-timeout-grace", Duration.ofMinutes(1));
        int closed = 0;
        for (int round = 0; round < 20; round++) {
            List<String> due = sql.dueUnpaid(
                    LocalDateTime.ofInstant(now.minus(grace), ZoneOffset.UTC),
                    LocalDateTime.ofInstant(now, ZoneOffset.UTC),
                    100);
            if (due.isEmpty()) {
                break;
            }
            int progressed = 0;
            for (String parent : due) {
                JobRound.item();
                try {
                    OrderCloseService.Result r =
                            closer.close(parent, CloseReason.PAY_TIMEOUT, OperatorType.SYSTEM, null);
                    if (r == OrderCloseService.Result.CLOSED) {
                        closed++;
                    }
                    if (r != OrderCloseService.Result.NOT_DUE) {
                        progressed++;
                    }
                } catch (RuntimeException e) {
                    JobRound.itemFailed();
                    log.warn("pay timeout close failed, will retry next round: parent={}", parent, e);
                }
            }
            if (progressed == 0 || due.size() < 100) {
                break;
            }
        }
        return closed;
    }
}
