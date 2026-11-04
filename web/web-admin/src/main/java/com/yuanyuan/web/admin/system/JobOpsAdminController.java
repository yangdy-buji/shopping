package com.yuanyuan.web.admin.system;

import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.RequirePermission;
import com.yuanyuan.config.api.JobOpsApi;
import com.yuanyuan.merchant.api.MerchantApi;
import com.yuanyuan.user.api.AuditApi;
import com.yuanyuan.user.api.Permissions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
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

    JobOpsAdminController(JobOpsApi jobs, AuditApi audit, TransactionTemplate tx) {
        this.jobs = jobs;
        this.audit = audit;
        this.tx = tx;
    }

    /** @param overdue 距最近成功超过 3 个周期（与心跳告警同口径） */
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
            boolean overdue) {
        static JobStatusItem of(JobOpsApi.JobStatusView v) {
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
                    v.overdue());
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
        return jobs.listJobs().stream().map(JobStatusItem::of).toList();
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
