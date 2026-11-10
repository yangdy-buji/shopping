package com.yuanyuan.config.api;

import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import java.time.Instant;
import java.util.List;

/**
 * 定时任务大盘与手动执行（管理后台 #16，变更 iteration-5 #240–#242）。任务 bean 只在 worker 角色存在，web 经本接口的两张表读状态、
 * 登记手动执行；worker（shop-app）负责登记任务清单、回写运行结果、认领并执行手动请求。
 */
public interface JobOpsApi {

    /** 大盘：当前存在的任务，超期（距最近成功超过 3 个周期）的排前面。 */
    List<JobStatusView> listJobs();

    /** 手动执行与失败的调度，最新在前；job 为空 = 全部。 */
    PageResult<JobRunView> listRuns(String job, PageQuery page);

    /**
     * 登记一次手动执行（PENDING，worker 10 秒内认领）。调用方在同一事务写审计。
     *
     * @return 运行记录 id
     * @throws com.yuanyuan.common.BizException CONFIG_JOB_NOT_FOUND、CONFIG_JOB_MANUAL_FORBIDDEN、CONFIG_JOB_RUN_CONFLICT
     */
    long requestRun(String job, long operatorId, String reason);

    // ---------------------------------------------------------------- worker 侧

    /** worker 启动时登记任务清单；清单之外的任务置为不存在（历史数据保留）。 */
    void register(List<JobRegistration> jobs);

    /** 一次运行结束（独立事务；调度失败另记 job_run，手动执行由 {@link #finishRun} 记）。 */
    void recordFinished(JobFinished finished);

    /** 最早的若干条 PENDING。 */
    List<PendingJobRun> pendingRuns(int limit);

    /** 条件更新认领（PENDING → RUNNING）；false = 已被其他 worker 认领或已过期。 */
    boolean claimRun(long runId);

    /** @param status SUCCEEDED / FAILED / SKIPPED */
    void finishRun(long runId, String status, String error);

    /** 把长时间没有 worker 认领的 PENDING 置 EXPIRED、worker 崩溃遗留的 RUNNING 置 FAILED。 */
    int expireStaleRuns();

    /** 删除 before 之前结束的运行记录（每批有上限）。 */
    int purgeRuns(Instant before);

    /**
     * @param lastResult SUCCEEDED / FAILED，从未运行为空
     * @param lastError 异常类名
     * @param overdue 距最近成功（从未成功则从开始跟踪）超过 3 个周期
     * @param processedToday 今日处理条数；任务没有上报过为空（不是 0，变更 iteration-5 #531）
     * @param lastProcessed 最近一轮处理条数
     * @param itemsFailedToday 今日逐条失败数
     */
    record JobStatusView(
            String job,
            String schedule,
            long periodSeconds,
            boolean manualAllowed,
            Instant lastStartedAt,
            Instant lastFinishedAt,
            Long lastDurationMs,
            String lastResult,
            String lastError,
            Instant lastSuccessAt,
            int consecutiveFailures,
            int successToday,
            int failureToday,
            long maxDurationTodayMs,
            boolean overdue,
            Long processedToday,
            Long lastProcessed,
            long itemsFailedToday) {}

    record JobRunView(
            long id,
            String job,
            String triggerType,
            String status,
            Long requestedBy,
            String reason,
            Instant requestedAt,
            Instant startedAt,
            Instant finishedAt,
            Long durationMs,
            String error) {}

    record JobRegistration(String job, String schedule, long periodSeconds, boolean manualAllowed) {}

    /** @param manual 手动执行（不另记失败的调度） */
    record JobFinished(
            String job,
            Instant startedAt,
            Instant finishedAt,
            boolean succeeded,
            String error,
            boolean manual,
            Long processed,
            long itemsFailed) {
        public JobFinished(
                String job, Instant startedAt, Instant finishedAt, boolean succeeded, String error, boolean manual) {
            this(job, startedAt, finishedAt, succeeded, error, manual, null, 0);
        }
    }

    record PendingJobRun(long id, String job) {}
}
