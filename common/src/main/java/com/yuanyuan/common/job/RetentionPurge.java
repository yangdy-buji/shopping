package com.yuanyuan.common.job;

import com.yuanyuan.common.config.SysConfig;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.function.BiFunction;

/**
 * 只增不删的技术表按保留天数分批删除（变更 iteration-5 #842）：保留天数与每批条数是运行参数（sys_config），每批一条语句一个事务，
 * 删到不足一批或用完时间预算为止（剩下的下次继续）。
 *
 * <p>保留天数不低于 {@link #MIN_RETENTION_DAYS}：去重表（consumed_event、channel_event）要覆盖渠道与事件的重投窗口
 * （渠道 webhook 最多重投 3 天、补拉回看 2 小时、事件补投到放弃约一天多），参数改错也不能把仍在重投窗口内的去重记录删掉。
 */
public final class RetentionPurge {

    /** 保留天数下限。 */
    public static final int MIN_RETENTION_DAYS = 7;
    /** 每批条数下限。 */
    public static final int MIN_BATCH = 100;
    /** 每批条数上限。 */
    public static final int MAX_BATCH = 50_000;

    private RetentionPurge() {}

    /** 读保留天数：缺省或解析失败用 defaultDays，低于下限按下限。 */
    public static int retentionDays(SysConfig config, String key, int defaultDays) {
        int days;
        try {
            days = config.getInt(key, defaultDays);
        } catch (NumberFormatException e) {
            days = defaultDays;
        }
        return Math.max(MIN_RETENTION_DAYS, days);
    }

    /** 读每批条数：缺省或解析失败用 defaultBatch，限制在 [{@link #MIN_BATCH}, {@link #MAX_BATCH}]。 */
    public static int batchSize(SysConfig config, String key, int defaultBatch) {
        int n;
        try {
            n = config.getInt(key, defaultBatch);
        } catch (NumberFormatException e) {
            n = defaultBatch;
        }
        return Math.min(MAX_BATCH, Math.max(MIN_BATCH, n));
    }

    /** 截止时间（UTC，库里 DATETIME(3) 一律 UTC）：当前时间减保留天数。 */
    public static LocalDateTime cutoff(Clock clock, int days) {
        return LocalDateTime.ofInstant(clock.instant().minus(Duration.ofDays(days)), ZoneOffset.UTC);
    }

    /**
     * 分批删除：每批调 deleteBatch(cutoff, batch)，返回本批删除条数；不足一批或用完时间预算即停。
     *
     * @return 本次删除的总条数
     */
    public static long run(
            Clock clock,
            Duration budget,
            LocalDateTime cutoff,
            int batch,
            BiFunction<LocalDateTime, Integer, Integer> deleteBatch) {
        Instant deadline = clock.instant().plus(budget);
        long total = 0;
        while (clock.instant().isBefore(deadline)) {
            int deleted = deleteBatch.apply(cutoff, batch);
            total += deleted;
            if (deleted < batch) {
                break;
            }
        }
        return total;
    }
}
