package com.yuanyuan.chat.application;

import com.yuanyuan.common.job.JobHeartbeat;
import com.yuanyuan.common.job.JobRound;
import java.time.LocalDateTime;
import java.util.List;
import java.util.function.Predicate;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 聊天留存（设计 22-B2B 贸易站 §6.4）：没有商机、没有登录的会话最后往来 90 天后整条删除；登录过而没有商机的 24 个月后匿名化；
 * 有商机的随商机，由 b2b 的留存任务调 {@code ChatPrivacyApi}，这里跳过。过期的访客凭证删除。匿名化过的会话没有个人数据，长期保留作统计。
 */
@Component
@Profile("worker")
class ChatRetentionJob {

    static final String NAME = "chat.retention";
    private static final int BATCH = 500;
    private static final int MAX_ROUNDS = 20;

    private static final Logger log = LoggerFactory.getLogger(ChatRetentionJob.class);

    private final ChatPrivacy privacy;
    private final ChatSettings settings;
    private final ChatTime time;
    private final JobHeartbeat heartbeat;

    ChatRetentionJob(ChatPrivacy privacy, ChatSettings settings, ChatTime time, JobHeartbeat heartbeat) {
        this.privacy = privacy;
        this.settings = settings;
        this.time = time;
        this.heartbeat = heartbeat;
    }

    @Scheduled(cron = "0 23 4 * * *", zone = "${shop.site.business-zone}")
    @SchedulerLock(name = NAME, lockAtMostFor = "PT30M")
    public void run() {
        purge();
        heartbeat.success(NAME);
    }

    void purge() {
        LocalDateTime now = time.now();
        LocalDateTime anonymous = now.minus(settings.anonymousRetention());
        LocalDateTime retained = now.minusMonths(settings.retentionMonths());
        for (int i = 0; i < MAX_ROUNDS; i++) {
            List<Long> ids = privacy.anonymousBefore(anonymous, BATCH);
            if (each(ids, id -> privacy.deleteAnonymous(id, anonymous)) < BATCH) {
                break;
            }
        }
        for (int i = 0; i < MAX_ROUNDS; i++) {
            List<Long> ids = privacy.contactOnlyBefore(retained, BATCH);
            if (each(ids, id -> privacy.anonymizeExpired(id, retained)) < BATCH) {
                break;
            }
        }
        privacy.deleteExpiredVisitors(now, BATCH * MAX_ROUNDS);
    }

    /** 返回处理成功的条数：没有成功推进就不再取下一批，免得原地打转。 */
    private int each(List<Long> ids, Predicate<Long> work) {
        int done = 0;
        for (Long id : ids) {
            JobRound.item();
            try {
                if (work.test(id)) {
                    done++;
                }
            } catch (RuntimeException e) {
                JobRound.itemFailed();
                log.warn(
                        "chat retention failed, session={} cause={}",
                        id,
                        e.getClass().getSimpleName());
            }
        }
        return done;
    }
}
