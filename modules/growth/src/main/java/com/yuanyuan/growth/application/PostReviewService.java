package com.yuanyuan.growth.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.growth.api.GrowthError;
import com.yuanyuan.growth.api.PostAdminApi.CheckIssue;
import com.yuanyuan.growth.api.PostAdminApi.CheckReport;
import com.yuanyuan.growth.api.PostAdminApi.ReviewCommand;
import com.yuanyuan.growth.api.PostAdminApi.ScheduleCommand;
import com.yuanyuan.growth.api.PostAdminApi.SubmitCommand;
import com.yuanyuan.growth.api.PostStatus;
import com.yuanyuan.growth.domain.ScheduleSpreader;
import com.yuanyuan.growth.infrastructure.GrowthRepository;
import com.yuanyuan.growth.infrastructure.GrowthRepository.AccountRow;
import com.yuanyuan.growth.infrastructure.GrowthRepository.PostRow;
import com.yuanyuan.growth.infrastructure.GrowthRepository.VariantRow;
import com.yuanyuan.growth.infrastructure.PublishQueueWriter;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 审核与排期（平台 SPI 计划 G2 步骤 4、6、7）：提交审核（自动检查全部通过）、审核通过（重新检查后写发布队列）、驳回、改排期。
 *
 * <p><b>发布队列只在这里写</b>（{@link PublishQueueWriter}，ArchUnit 限定调用方）：审核通过时先把帖子置 APPROVED 并记审核人，再为每个变体写任务，
 * 写入条件在 SQL 里核对帖子已审核通过；改排期只对已审核通过的帖子（否则 GRW_NOT_APPROVED）。动作网关（N2）合并后，「提交审核」改为
 * {@code ActionGatewayApi.submit(post.publish)}、收件箱批准调用 {@link #approve}（{@code PostPublishAction.execute} 委托到这里）。
 */
@Service
class PostReviewService {

    private static final Logger log = LoggerFactory.getLogger(PostReviewService.class);

    private final GrowthRepository repo;
    private final PublishQueueWriter queue;
    private final PostChecks checks;
    private final GrowthSettings settings;
    private final IdGenerator ids;
    private final TransactionTemplate tx;
    private final java.time.Clock clock;

    PostReviewService(
            GrowthRepository repo,
            PublishQueueWriter queue,
            PostChecks checks,
            GrowthSettings settings,
            IdGenerator ids,
            TransactionTemplate tx,
            java.time.Clock clock) {
        this.repo = repo;
        this.queue = queue;
        this.checks = checks;
        this.settings = settings;
        this.ids = ids;
        this.tx = tx;
        this.clock = clock;
    }

    CheckReport check(long postId) {
        PostRow p = find(postId);
        List<CheckIssue> issues = runAndSave(p);
        return new CheckReport(issues.isEmpty(), issues, clock.instant());
    }

    void submit(SubmitCommand cmd) {
        settings.requireEnabled();
        PostRow p = find(cmd.postId());
        requireVersion(p, cmd.expectedVersion());
        if (PostStatus.valueOf(p.status()) != PostStatus.DRAFT) {
            throw new BizException(GrowthError.GRW_POST_STATE);
        }
        PostChecks.throwIfAny(runAndSave(p));
        LocalDateTime now = now();
        int n = repo.markSubmitted(
                p.id(), cmd.expectedVersion(), PostViews.utc(cmd.scheduledAt()), cmd.operatorId(), now);
        if (n == 0) {
            throw conflict(p.id(), cmd.expectedVersion());
        }
        log.info("帖子 {} 提交审核（操作人 {}）", p.id(), cmd.operatorId());
    }

    /** 审核通过 = 执行（人工审核即执行；N2 合并后由收件箱批准调用）。 */
    void approve(ReviewCommand cmd) {
        settings.requireEnabled();
        PostRow p = find(cmd.postId());
        requireVersion(p, cmd.expectedVersion());
        if (PostStatus.valueOf(p.status()) != PostStatus.IN_REVIEW) {
            throw new BizException(GrowthError.GRW_POST_STATE);
        }
        PostChecks.throwIfAny(runAndSave(p));
        tx.executeWithoutResult(s -> {
            PostRow locked =
                    repo.findPostForUpdate(p.id()).orElseThrow(() -> new BizException(GrowthError.GRW_POST_NOT_FOUND));
            LocalDateTime now = now();
            if (repo.markApproved(locked.id(), cmd.expectedVersion(), cmd.operatorId(), note(cmd.note()), now) == 0) {
                throw conflict(locked.id(), cmd.expectedVersion());
            }
            enqueueAll(locked, locked.scheduledAt(), true, now);
        });
        log.info("帖子 {} 审核通过并进入发布队列（审核人 {}）", p.id(), cmd.operatorId());
    }

    void reject(ReviewCommand cmd) {
        settings.requireEnabled();
        String note = note(cmd.note());
        if (note == null) {
            throw new BizException(GrowthError.GRW_INVALID);
        }
        if (repo.markRejected(cmd.postId(), cmd.expectedVersion(), note, now()) == 0) {
            find(cmd.postId());
            throw conflict(cmd.postId(), cmd.expectedVersion());
        }
        log.info("帖子 {} 被驳回（审核人 {}）", cmd.postId(), cmd.operatorId());
    }

    /** 改排期：只对已审核通过的帖子；统一时间重新错峰（变体自己的时间不再生效）。 */
    void schedule(ScheduleCommand cmd) {
        settings.requireEnabled();
        tx.executeWithoutResult(s -> {
            PostRow p = repo.findPostForUpdate(cmd.postId())
                    .orElseThrow(() -> new BizException(GrowthError.GRW_POST_NOT_FOUND));
            if (!PostStatus.valueOf(p.status()).approved()) {
                throw new BizException(GrowthError.GRW_NOT_APPROVED);
            }
            requireVersion(p, cmd.expectedVersion());
            LocalDateTime now = now();
            enqueueAll(p, PostViews.utc(cmd.scheduledAt()), false, now);
            repo.bumpApproved(p.id(), p.version(), now);
        });
    }

    /**
     * 为每个变体写（或改）发布任务：希望时间 = 变体自己的时间（{@code useVariantTimes}）或统一时间，早于现在按现在；同一商品在各平台按最小间隔错开
     * （含其他帖子已排的同商品任务）；新账号预热期内只人工发。写入器影响 0 行即帖子不是已审核通过（GRW_NOT_APPROVED）。
     */
    private void enqueueAll(PostRow p, LocalDateTime base, boolean useVariantTimes, LocalDateTime now) {
        List<VariantRow> variants = repo.variantsOf(p.id());
        Instant nowI = now.toInstant(ZoneOffset.UTC);
        Instant baseI = base == null || base.isBefore(now) ? nowI : base.toInstant(ZoneOffset.UTC);
        List<ScheduleSpreader.Request> reqs = new ArrayList<>();
        for (VariantRow v : variants) {
            Instant desired = useVariantTimes
                            && v.scheduledAt() != null
                            && v.scheduledAt().isAfter(now)
                    ? v.scheduledAt().toInstant(ZoneOffset.UTC)
                    : baseI;
            reqs.add(new ScheduleSpreader.Request(v.id(), desired));
        }
        List<Instant> occupied = new ArrayList<>();
        if (!GrowthJson.longs(p.productIdsJson()).isEmpty()) {
            repo.pendingDueTimesForProducts(p.productIdsJson(), p.id())
                    .forEach(t -> occupied.add(t.toInstant(ZoneOffset.UTC)));
        }
        Map<Long, Instant> due = ScheduleSpreader.spread(reqs, occupied, settings.scheduleMinGap());
        Map<Long, AccountRow> accounts = new HashMap<>();
        Instant first = null;
        for (VariantRow v : variants) {
            Instant at = due.get(v.id());
            AccountRow a = v.accountId() == null
                    ? null
                    : accounts.computeIfAbsent(
                            v.accountId(), id -> repo.findAccount(id).orElse(null));
            String mode = a != null
                            && a.warmupUntil() != null
                            && a.warmupUntil().toInstant(ZoneOffset.UTC).isAfter(at)
                    ? "MANUAL"
                    : "AUTO";
            LocalDateTime atUtc = LocalDateTime.ofInstant(at, ZoneOffset.UTC);
            if (queue.enqueue(ids.nextId(), v.id(), atUtc, mode, now) == 0) {
                throw new BizException(GrowthError.GRW_NOT_APPROVED);
            }
            repo.setVariantPublish(v.id(), mode, "QUEUED", now);
            first = first == null || at.isBefore(first) ? at : first;
        }
        repo.markScheduled(p.id(), first == null ? null : LocalDateTime.ofInstant(first, ZoneOffset.UTC), now);
    }

    private List<CheckIssue> runAndSave(PostRow p) {
        List<VariantRow> variants = repo.variantsOf(p.id());
        Map<Long, AccountRow> cache = new HashMap<>();
        List<CheckIssue> issues = checks.run(
                p,
                variants,
                id -> cache.computeIfAbsent(id, k -> repo.findAccount(k).orElse(null)));
        repo.saveCheck(p.id(), GrowthJson.write(issues), now());
        return issues;
    }

    private PostRow find(long postId) {
        return repo.findPost(postId).orElseThrow(() -> new BizException(GrowthError.GRW_POST_NOT_FOUND));
    }

    private static void requireVersion(PostRow p, int expected) {
        if (p.version() != expected) {
            throw new BizException(GrowthError.GRW_VERSION_CONFLICT);
        }
    }

    private BizException conflict(long postId, int expectedVersion) {
        PostRow now = find(postId);
        return now.version() != expectedVersion
                ? new BizException(GrowthError.GRW_VERSION_CONFLICT)
                : new BizException(GrowthError.GRW_POST_STATE);
    }

    private static String note(String s) {
        if (s == null || s.isBlank()) {
            return null;
        }
        String t = s.strip();
        if (t.length() > 500) {
            throw new BizException(GrowthError.GRW_INVALID);
        }
        return t;
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }
}
