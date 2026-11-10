package com.yuanyuan.common.job;

import java.time.Instant;
import java.util.Optional;

/**
 * 有截止字段的定时任务对大盘的统一接口（管理后台 #16，变更 iteration-5 #532）：最大超期按领域查自己的截止字段，按单号重放调用与任务相同的逐单方法。
 * 实现放在各领域模块（不限 worker 角色：大盘与重放在 web 角色），web-admin 收集全部实现，不需要依赖各模块。
 */
public interface JobDeadlineSupport {

    /** 与 @SchedulerLock 同名。 */
    String job();

    /** 到期还没处理的项里最早的截止时间；没有积压为空。走截止字段的索引。 */
    Optional<Instant> oldestDue(Instant now);

    default boolean supportsReplay() {
        return true;
    }

    /**
     * 重放一单：与任务相同的读时判定 + 条件更新，幂等，没到期不会提前执行。
     *
     * @param bizNo 单号，类型由任务决定
     */
    ReplayOutcome replay(String bizNo);

    enum ReplayOutcome {
        /** 这次执行了。 */
        EXECUTED,
        /** 未到期或被暂停：没有动作。 */
        NOT_DUE,
        /** 已经处理过。 */
        ALREADY_DONE,
        NOT_FOUND
    }
}
