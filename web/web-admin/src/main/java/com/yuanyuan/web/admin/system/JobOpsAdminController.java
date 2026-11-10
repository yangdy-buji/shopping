package com.yuanyuan.web.admin.system;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.i18n.MessageText;
import com.yuanyuan.common.job.JobDeadlineSupport;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.config.api.ConfigError;
import com.yuanyuan.config.api.JobOpsApi;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.Permissions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * “系统设置 / 定时任务”（管理后台 #16，变更 iteration-5 #240–#242；权限 system:job）：大盘、运行记录、手动执行。
 * 手动执行只登记一行由 worker 认领（任务 bean 只在 worker 角色），登记与审计同一事务。
 */
@Tag(name = "admin-system-jobs")
@RestController
@RequestMapping("/api/admin/v1/system/jobs")
@RequirePermission(Permissions.SYSTEM_JOB)
class JobOpsAdminController {

    static final String ACTION = "system:job:run";

    private final JobOpsApi jobs;
    private final AuditApi audit;
    private final TransactionTemplate tx;

    private final Clock clock;
    private final Map<String, JobDeadlineSupport> deadlines = new LinkedHashMap<>();

    JobOpsAdminController(
            JobOpsApi jobs, AuditApi audit, TransactionTemplate tx, Clock clock, List<JobDeadlineSupport> deadlines) {
        this.jobs = jobs;
        this.audit = audit;
        this.tx = tx;
        this.clock = clock;
        deadlines.forEach(d -> this.deadlines.put(d.job(), d));
    }

    /**
     * @param overdue 距最近成功超过 3 个周期（与心跳告警同口径）
     * @param processedToday 今日处理量；任务没有上报为空（页面显示“未上报”，不是 0）
     * @param maxOverdueSeconds 最大超期：到期未处理项里最早截止时间距今的秒数；0 = 没有积压；空 = 该任务没有截止字段或查询失败
     * @param replayable 支持按单号重放
     */
    record JobStatusItem(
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
            long itemsFailedToday,
            Long maxOverdueSeconds,
            boolean replayable) {
        static JobStatusItem of(JobOpsApi.JobStatusView v, Long maxOverdueSeconds, boolean replayable) {
            return new JobStatusItem(
                    v.job(),
                    v.schedule(),
                    v.periodSeconds(),
                    v.manualAllowed(),
                    v.lastStartedAt(),
                    v.lastFinishedAt(),
                    v.lastDurationMs(),
                    v.lastResult(),
                    v.lastError(),
                    v.lastSuccessAt(),
                    v.consecutiveFailures(),
                    v.successToday(),
                    v.failureToday(),
                    v.maxDurationTodayMs(),
                    v.overdue(),
                    v.processedToday(),
                    v.lastProcessed(),
                    v.itemsFailedToday(),
                    maxOverdueSeconds,
                    replayable);
        }
    }

    /** @param status PENDING / RUNNING / SUCCEEDED / FAILED / SKIPPED / EXPIRED */
    record JobRunItem(
            String id,
            String job,
            String triggerType,
            String status,
            String requestedBy,
            String reason,
            Instant requestedAt,
            Instant startedAt,
            Instant finishedAt,
            Long durationMs,
            String error) {
        static JobRunItem of(JobOpsApi.JobRunView v) {
            return new JobRunItem(
                    String.valueOf(v.id()),
                    v.job(),
                    v.triggerType(),
                    v.status(),
                    v.requestedBy() == null ? null : String.valueOf(v.requestedBy()),
                    v.reason(),
                    v.requestedAt(),
                    v.startedAt(),
                    v.finishedAt(),
                    v.durationMs(),
                    v.error());
        }
    }

    record JobRunRequest(String reason) {}

    record JobRunAccepted(String runId) {}

    @Operation(operationId = "systemListJobs", summary = "定时任务大盘（超期与失败的排前面）")
    @GetMapping
    List<JobStatusItem> list() {
        Instant now = clock.instant();
        return jobs.listJobs().stream()
                .map(v -> {
                    JobDeadlineSupport d = deadlines.get(v.job());
                    return JobStatusItem.of(v, maxOverdue(d, now), d != null && d.supportsReplay());
                })
                .toList();
    }

    private static Long maxOverdue(JobDeadlineSupport d, Instant now) {
        if (d == null) {
            return null;
        }
        try {
            return d.oldestDue(now)
                    .map(at -> Math.max(0, Duration.between(at, now).toSeconds()))
                    .orElse(0L);
        } catch (RuntimeException e) {
            return null; // 大盘不能因为一个探测失败打不开
        }
    }

    /** @param bizNo 单号（类型见任务说明：父单号、子单号、售后单号、发货单号） */
    record JobReplayRequest(String bizNo, String reason) {}

    /** @param outcome EXECUTED / NOT_DUE / ALREADY_DONE / NOT_FOUND */
    record JobReplayResult(String outcome) {}

    @Operation(operationId = "systemReplayJob", summary = "按单号重放超时处理（与任务同一逐单方法，读时判定，幂等；理由必填，记审计）")
    @PostMapping("/{job}/replay")
    JobReplayResult replay(@PathVariable String job, @RequestBody JobReplayRequest req, HttpServletRequest http) {
        long op = Auth.admin(http).accountId();
        JobDeadlineSupport d = deadlines.get(job);
        if (d == null || !d.supportsReplay()) {
            throw new BizException(ConfigError.CONFIG_JOB_REPLAY_UNSUPPORTED);
        }
        String no = req == null || req.bizNo() == null ? "" : req.bizNo().strip();
        String reason = req == null || req.reason() == null ? "" : req.reason().strip();
        if (no.isEmpty() || no.length() > 64 || reason.isEmpty() || reason.length() > 255) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "system.jobReplayInput"));
        }
        // 逐单方法自带事务（渠道调用要在事务外）；结果出来再记审计，失败也记
        String outcome = "ERROR";
        try {
            outcome = d.replay(no).name();
            return new JobReplayResult(outcome);
        } finally {
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("bizNo", no);
            detail.put("outcome", outcome);
            audit.record(new AuditApi.AuditRecordCommand(
                    null,
                    "ADMIN",
                    op,
                    MerchantApi.SELF_SELLER_ID,
                    "system:job:replay",
                    "JOB",
                    job,
                    detail,
                    reason,
                    http.getRemoteAddr()));
        }
    }

    @Operation(operationId = "systemListJobRuns", summary = "运行记录（手动执行与失败的调度）")
    @GetMapping("/runs")
    PageResult<JobRunItem> runs(
            @RequestParam(required = false) String job,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        PageResult<JobOpsApi.JobRunView> p = jobs.listRuns(job, new PageQuery(page, size));
        return new PageResult<>(p.items().stream().map(JobRunItem::of).toList(), p.total(), p.page(), p.size());
    }

    @Operation(operationId = "systemRunJob", summary = "手动执行（白名单内的任务；worker 10 秒内认领，与调度同锁；记审计）")
    @PostMapping("/{job}/run")
    @ResponseStatus(HttpStatus.ACCEPTED)
    JobRunAccepted run(
            @PathVariable String job, @RequestBody(required = false) JobRunRequest req, HttpServletRequest http) {
        long op = Auth.admin(http).accountId();
        String reason = req == null || req.reason() == null || req.reason().isBlank()
                ? null
                : req.reason().strip();
        long runId = tx.execute(s -> {
            long id = jobs.requestRun(job, op, reason);
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("runId", String.valueOf(id));
            audit.record(new AuditApi.AuditRecordCommand(
                    null,
                    "ADMIN",
                    op,
                    MerchantApi.SELF_SELLER_ID,
                    ACTION,
                    "JOB",
                    job,
                    detail,
                    reason,
                    http.getRemoteAddr()));
            return id;
        });
        return new JobRunAccepted(String.valueOf(runId));
    }
}
