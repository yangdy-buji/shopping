package com.yuanyuan.config.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.PageQuery;
import com.yuanyuan.common.PageResult;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.config.api.ConfigError;
import com.yuanyuan.config.api.JobOpsApi;
import com.yuanyuan.config.infrastructure.JobRunMapper;
import com.yuanyuan.config.infrastructure.JobRunRow;
import com.yuanyuan.config.infrastructure.JobStatusMapper;
import com.yuanyuan.config.infrastructure.JobStatusRow;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/** {@link JobOpsApi} 实现（变更 iteration-5 #240–#242）。 */
@Service
class JobOpsService implements JobOpsApi {

    static final String MANUAL = "MANUAL";
    static final String SCHEDULED = "SCHEDULED";
    static final String PENDING = "PENDING";
    static final String RUNNING = "RUNNING";
    static final String SUCCEEDED = "SUCCEEDED";
    static final String FAILED = "FAILED";
    /** PENDING 超过这个时长仍无 worker 认领：置 EXPIRED，不再执行（运营以为没跑、过后突然跑更糟）。 */
    static final Duration PENDING_TTL = Duration.ofMinutes(10);
    /** 大于所有任务的 lockAtMostFor：RUNNING 超过它 = worker 崩溃。 */
    static final Duration RUNNING_TTL = Duration.ofHours(6);

    private static final ZoneId BUSINESS_ZONE = SiteContext.businessZone();
    private static final int TEXT_MAX = 255;

    private final JobStatusMapper statuses;
    private final JobRunMapper runs;
    private final Clock clock;
    private final TransactionTemplate txNew;

    JobOpsService(JobStatusMapper statuses, JobRunMapper runs, Clock clock, PlatformTransactionManager tm) {
        this.statuses = statuses;
        this.runs = runs;
        this.clock = clock;
        this.txNew = new TransactionTemplate(tm);
        this.txNew.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Override
    @Transactional(readOnly = true)
    public List<JobStatusView> listJobs() {
        Instant now = clock.instant();
        return statuses.selectList(new QueryWrapper<JobStatusRow>().eq("active", 1)).stream()
                .map(r -> view(r, now))
                .sorted(Comparator.comparing(JobStatusView::overdue)
                        .reversed()
                        .thenComparing(v -> v.consecutiveFailures() == 0)
                        .thenComparing(JobStatusView::job))
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public PageResult<JobRunView> listRuns(String job, PageQuery page) {
        String filter = job == null || job.isBlank() ? null : job.strip();
        return PageResult.of(
                runs.page(filter, page.size(), page.offset()).stream()
                        .map(JobOpsService::view)
                        .toList(),
                runs.count(filter),
                page);
    }

    @Override
    @Transactional
    public long requestRun(String job, long operatorId, String reason) {
        JobStatusRow row = statuses.lock(job);
        if (row == null || !Boolean.TRUE.equals(row.active)) {
            throw new BizException(ConfigError.CONFIG_JOB_NOT_FOUND);
        }
        if (!Boolean.TRUE.equals(row.manualAllowed)) {
            throw new BizException(ConfigError.CONFIG_JOB_MANUAL_FORBIDDEN);
        }
        Long inFlight =
                runs.selectCount(new QueryWrapper<JobRunRow>().eq("job", job).in("status", PENDING, RUNNING));
        if (inFlight != null && inFlight > 0) {
            throw new BizException(ConfigError.CONFIG_JOB_RUN_CONFLICT);
        }
        JobRunRow run = new JobRunRow();
        run.job = job;
        run.triggerType = MANUAL;
        run.status = PENDING;
        run.requestedBy = operatorId;
        run.reason = reason == null || reason.isBlank() ? null : truncate(reason.strip());
        run.requestedAt = utc(clock.instant());
        runs.insert(run);
        return run.id;
    }

    @Override
    public void register(List<JobRegistration> jobs) {
        LocalDateTime now = utc(clock.instant());
        txNew.executeWithoutResult(s -> {
            for (JobRegistration j : jobs) {
                statuses.upsertRegistration(j.job(), j.schedule(), j.periodSeconds(), j.manualAllowed(), now);
            }
            Set<String> names = jobs.stream().map(JobRegistration::job).collect(Collectors.toSet());
            if (!names.isEmpty()) {
                statuses.retireOthers(names, now);
            }
        });
    }

    @Override
    public void recordFinished(JobFinished f) {
        long duration =
                Math.max(0, Duration.between(f.startedAt(), f.finishedAt()).toMillis());
        LocalDate day = f.finishedAt().atZone(BUSINESS_ZONE).toLocalDate();
        String error = truncate(f.error());
        txNew.executeWithoutResult(s -> {
            statuses.recordFinished(
                    f.job(),
                    utc(f.startedAt()),
                    utc(f.finishedAt()),
                    duration,
                    f.succeeded() ? SUCCEEDED : FAILED,
                    f.succeeded() ? null : error,
                    f.succeeded(),
                    f.succeeded() ? 1 : 0,
                    f.succeeded() ? 0 : 1,
                    day,
                    f.processed(),
                    f.itemsFailed());
            if (!f.succeeded() && !f.manual()) {
                JobRunRow run = new JobRunRow();
                run.job = f.job();
                run.triggerType = SCHEDULED;
                run.status = FAILED;
                run.requestedAt = utc(f.startedAt());
                run.startedAt = utc(f.startedAt());
                run.finishedAt = utc(f.finishedAt());
                run.durationMs = duration;
                run.error = error;
                runs.insert(run);
            }
        });
    }

    @Override
    public List<PendingJobRun> pendingRuns(int limit) {
        return runs
                .selectList(new QueryWrapper<JobRunRow>()
                        .eq("status", PENDING)
                        .orderByAsc("requested_at")
                        .last("LIMIT " + Math.max(1, limit)))
                .stream()
                .map(r -> new PendingJobRun(r.id, r.job))
                .toList();
    }

    @Override
    public boolean claimRun(long runId) {
        return runs.claim(runId, utc(clock.instant())) == 1;
    }

    @Override
    public void finishRun(long runId, String status, String error) {
        runs.finish(runId, status, truncate(error), utc(clock.instant()));
    }

    @Override
    public int expireStaleRuns() {
        Instant now = clock.instant();
        return runs.expirePending(utc(now.minus(PENDING_TTL)), utc(now))
                + runs.failLostRunning(utc(now.minus(RUNNING_TTL)), utc(now));
    }

    @Override
    public int purgeRuns(Instant before) {
        return runs.purge(utc(before));
    }

    static JobStatusView view(JobStatusRow r, Instant now) {
        boolean today = sameDay(r, now);
        return new JobStatusView(
                r.job,
                r.schedule,
                r.periodSeconds == null ? 0 : r.periodSeconds,
                Boolean.TRUE.equals(r.manualAllowed),
                instant(r.lastStartedAt),
                instant(r.lastFinishedAt),
                r.lastDurationMs,
                r.lastResult,
                r.lastError,
                instant(r.lastSuccessAt),
                r.consecutiveFailures == null ? 0 : r.consecutiveFailures,
                today ? r.successToday : 0,
                today ? r.failureToday : 0,
                today ? r.maxDurationTodayMs : 0,
                overdue(r, now),
                today ? r.processedToday : (r.processedToday == null ? null : Long.valueOf(0L)),
                r.lastProcessed,
                today && r.itemsFailedToday != null ? r.itemsFailedToday : 0L);
    }

    /** 与心跳告警同口径：距最近成功（从未成功则从开始跟踪）超过 3 个周期；周期未知（0）不判定。 */
    static boolean overdue(JobStatusRow r, Instant now) {
        if (r.periodSeconds == null || r.periodSeconds <= 0) {
            return false;
        }
        LocalDateTime since = r.lastSuccessAt != null ? r.lastSuccessAt : r.registeredAt;
        return since != null && Duration.between(instant(since), now).getSeconds() > 3 * r.periodSeconds;
    }

    private static boolean sameDay(JobStatusRow r, Instant now) {
        return r.statDay != null && r.statDay.equals(now.atZone(BUSINESS_ZONE).toLocalDate());
    }

    private static JobRunView view(JobRunRow r) {
        return new JobRunView(
                r.id,
                r.job,
                r.triggerType,
                r.status,
                r.requestedBy,
                r.reason,
                instant(r.requestedAt),
                instant(r.startedAt),
                instant(r.finishedAt),
                r.durationMs,
                r.error);
    }

    private static LocalDateTime utc(Instant i) {
        return LocalDateTime.ofInstant(i, ZoneOffset.UTC);
    }

    private static Instant instant(LocalDateTime t) {
        return t == null ? null : t.toInstant(ZoneOffset.UTC);
    }

    private static String truncate(String s) {
        return s == null || s.length() <= TEXT_MAX ? s : s.substring(0, TEXT_MAX);
    }
}
