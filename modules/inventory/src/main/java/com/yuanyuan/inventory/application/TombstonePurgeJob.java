package com.yuanyuan.inventory.application;

import com.yuanyuan.common.job.JobHeartbeat;
import com.yuanyuan.inventory.infrastructure.InventoryMiscMapper;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 每天清理过期（7 天）的预占墓碑；是否过期以 expires_at 读时判定，本任务只回收空间。 */
@Component
@Profile("worker")
class TombstonePurgeJob {

    static final String NAME = "inventory.purge-tombstones";

    private final InventoryMiscMapper misc;
    private final JobHeartbeat heartbeat;
    private final Clock clock;

    TombstonePurgeJob(InventoryMiscMapper misc, JobHeartbeat heartbeat, Clock clock) {
        this.misc = misc;
        this.heartbeat = heartbeat;
        this.clock = clock;
    }

    @Scheduled(cron = "0 41 3 * * *", zone = "${shop.site.business-zone}")
    @SchedulerLock(name = NAME, lockAtMostFor = "PT30M")
    public void purge() {
        LocalDateTime now = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        while (misc.purgeTombstones(now) > 0) {
            // 分批删除，避免长事务
        }
        heartbeat.success(NAME);
    }
}
