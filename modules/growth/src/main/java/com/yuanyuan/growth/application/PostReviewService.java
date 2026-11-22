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
import com.yuanyuan.growth.infrastructure.LinkageRepository;
import com.yuanyuan.growth.infrastructure.PublishQueueWriter;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 审核与排期（平台 SPI 计划 G2 步骤 4、6、7）：提交审核（自动检查全部通过）、审核通过（重新检查后写发布队列）、驳回、改排期。
 *
 * <p><b>发布队列只在这里写</b>（{@link PublishQueueWriter}，ArchUnit 限定调用方）：审核通过时先把帖子置 APPROVED 并记审核人，再为每个变体写任务，
 * 写入条件在 SQL 里核对帖子已审核通过；改排期只对已审核通过的帖子（否则 GRW_NOT_APPROVED）。AGW 起「提交审核」后经动作网关提交
 * {@code post.publish}（{@link PostGatewayFlow}），收件箱批准 = 审核通过：{@code PostPublishAction.execute} 调 {@link #approveCurrent}；重新排期
 * （{@code post.resume}）与发布失败的重试（{@code post.variant.retry}）同样由动作调 {@link #resumeCurrent}、{@link #retryVariant}。
 */
@Service
public class PostReviewService {

    private static final Logger log = LoggerFactory.getLogger(PostReviewService.class);

    private final GrowthRepository repo;
    private final PublishQueueWriter queue;
    private final LinkageRepository linkage;
    private final PostChecks checks;
    private final GrowthSettings settings;
    private final IdGenerator ids;
    private final TransactionTemplate tx;
    private final java.time.Clock clock;

    PostReviewService(
            GrowthRepository repo,
            PublishQueueWriter queue,
            LinkageRepository linkage,
            PostChecks checks,
            GrowthSettings settings,
            IdGenerator ids,
            TransactionTemplate tx,
            java.time.Clock clock) {
        this.repo = repo;
        this.queue = queue;
        this.linkage = linkage;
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

    /**
     * 收件箱里驳回了这一轮的 {@code post.publish}（AI1，platform-spi #565；AGW 遗留 #544 ①）：帖子仍在审核中且是这一轮提交时退回草稿并记驳回说明，
     * 与帖子页「驳回」同一条件更新；帖子已不在这一轮（帖子页已驳回、已重新提交或已处理）时什么都不做。不看开关（收尾已有的中间状态）。
     *
     * @return 是否退回
     */
    boolean rejectFromInbox(long postId, long submittedAtMs, String note) {
        Optional<PostRow> p = repo.findPost(postId);
        if (p.isEmpty()
                || PostStatus.valueOf(p.get().status()) != PostStatus.IN_REVIEW
                || p.get().submittedAt() == null
                || millis(p.get().submittedAt()) != submittedAtMs) {
            return false;
        }
        boolean done = repo.markRejected(postId, p.get().version(), note(note), now()) == 1;
        if (done) {
            log.info("帖子 {} 在收件箱被驳回，退回草稿", postId);
        }
        return done;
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
            // 先增版本再写任务：任务记的是写入时帖子的版本，执行器按它核对（G4 修正：原先先写后增，改排期后的任务会被当成「审核后改过」取消）
            repo.bumpApproved(p.id(), p.version(), now);
            enqueueAll(p, PostViews.utc(cmd.scheduledAt()), false, now);
        });
    }

    /**
     * 重新排期被暂停的帖子（G4：商品下架或无货暂停，恢复可售后由运营一键重新排期）：重跑自动检查（商品在售与库存、价格、素材授权都可能已变），
     * 通过则 PAUSED → APPROVED（审核人保留，内容未改不需要重审），为尚未发出的变体重新写发布任务（错峰同改排期）。
     */
    void resume(ScheduleCommand cmd) {
        settings.requireEnabled();
        PostRow p = find(cmd.postId());
        requireVersion(p, cmd.expectedVersion());
        if (PostStatus.valueOf(p.status()) != PostStatus.PAUSED) {
            throw new BizException(GrowthError.GRW_POST_STATE);
        }
        PostChecks.throwIfAny(runAndSave(p));
        tx.executeWithoutResult(s -> {
            PostRow locked =
                    repo.findPostForUpdate(p.id()).orElseThrow(() -> new BizException(GrowthError.GRW_POST_NOT_FOUND));
            requireVersion(locked, cmd.expectedVersion());
            LocalDateTime now = now();
            if (linkage.markResumed(locked.id(), now) == 0) {
                throw new BizException(GrowthError.GRW_POST_STATE);
            }
            enqueueAll(locked, PostViews.utc(cmd.scheduledAt()), false, now);
        });
        log.info("暂停的帖子 {} 重新排期（操作人 {}）", p.id(), cmd.operatorId());
    }

    // ---------------------------------------------------------------- 动作网关（AGW）调用

    /** 帖子在审核中且是这一轮提交（{@code submittedAtMs} 与帖子的提交时间一致）；不过抛 GRW_ 错误。 */
    public PostRow requireInReview(long postId, long submittedAtMs) {
        settings.requireEnabled();
        PostRow p = find(postId);
        if (PostStatus.valueOf(p.status()) != PostStatus.IN_REVIEW
                || p.submittedAt() == null
                || millis(p.submittedAt()) != submittedAtMs) {
            throw new BizException(GrowthError.GRW_POST_STATE);
        }
        return p;
    }

    /** 帖子已暂停且是这一次暂停（{@code pausedAtMs} 与暂停时间一致）。 */
    public PostRow requirePaused(long postId, long pausedAtMs) {
        settings.requireEnabled();
        PostRow p = find(postId);
        boolean same = linkage.pauseInfo(postId)
                .map(i -> i.pausedAt() != null && millis(i.pausedAt()) == pausedAtMs)
                .orElse(false);
        if (PostStatus.valueOf(p.status()) != PostStatus.PAUSED || !same) {
            throw new BizException(GrowthError.GRW_POST_STATE);
        }
        return p;
    }

    /** 发布失败的变体可以重试：变体 FAILED，帖子已审核通过（排期中、已发布或失败）。 */
    public VariantRow requireRetryable(long postId, long variantId) {
        settings.requireEnabled();
        PostRow p = find(postId);
        VariantRow v = repo.variantsOf(postId).stream()
                .filter(x -> x.id() == variantId)
                .findFirst()
                .orElseThrow(() -> new BizException(GrowthError.GRW_VARIANT_NOT_FOUND));
        if (!"FAILED".equals(v.publishStatus()) || p.approvedBy() == null || !RETRYABLE_POST.contains(p.status())) {
            throw new BizException(GrowthError.GRW_POST_STATE);
        }
        return v;
    }

    static final List<String> RETRYABLE_POST = List.of("SCHEDULED", "PUBLISHED", "FAILED");

    /** 收件箱批准 {@code post.publish}：按帖子当前版本审核通过（审核意见取帖子上记的），审核人 = 批准人。 */
    public void approveCurrent(long postId, long operatorId) {
        PostRow p = find(postId);
        approve(new ReviewCommand(postId, p.version(), p.reviewNote(), operatorId));
    }

    /** 收件箱批准 {@code post.resume}：按帖子当前版本重新排期。 */
    public void resumeCurrent(long postId, Instant scheduledAt, long operatorId) {
        PostRow p = find(postId);
        resume(new ScheduleCommand(postId, p.version(), scheduledAt, operatorId));
    }

    /** 审核人在业务页面写的审核意见（随后由收件箱批准，{@link #approveCurrent} 带上）。 */
    void saveReviewNote(long postId, String reviewNote) {
        repo.saveReviewNote(postId, note(reviewNote), now());
    }

    /**
     * 重试一个发布失败的变体（{@code post.variant.retry}）：重跑自动检查，帖子回到排期中，只为这个变体重新写任务（立即到期；失败的任务行重置为 PENDING）。
     */
    public void retryVariant(long postId, long variantId, long operatorId) {
        VariantRow v = requireRetryable(postId, variantId);
        PostChecks.throwIfAny(runAndSave(find(postId)));
        tx.executeWithoutResult(s -> {
            PostRow p =
                    repo.findPostForUpdate(postId).orElseThrow(() -> new BizException(GrowthError.GRW_POST_NOT_FOUND));
            LocalDateTime now = now();
            if (!"SCHEDULED".equals(p.status()) && repo.markRescheduledForRetry(postId, now) == 0) {
                throw new BizException(GrowthError.GRW_POST_STATE);
            }
            if (queue.enqueue(ids.nextId(), v.id(), now, "AUTO", now) == 0) {
                throw new BizException(GrowthError.GRW_NOT_APPROVED);
            }
            repo.setVariantPublish(v.id(), "AUTO", "QUEUED", now);
        });
        log.info("帖子 {} 的变体 {} 重新进入发布队列（操作人 {}）", postId, variantId, operatorId);
    }

    public static long millis(LocalDateTime t) {
        return t.toInstant(ZoneOffset.UTC).toEpochMilli();
    }

    /**
     * 为每个变体写（或改）发布任务：希望时间 = 变体自己的时间（{@code useVariantTimes}）或统一时间，早于现在按现在；同一商品在各平台按最小间隔错开
     * （含其他帖子已排的同商品任务）；新账号预热期内只人工发。写入器影响 0 行即帖子不是已审核通过（GRW_NOT_APPROVED）。
     */
    private void enqueueAll(PostRow p, LocalDateTime base, boolean useVariantTimes, LocalDateTime now) {
        // 已发出的变体不再排（部分平台已发、其余被暂停或改期的帖子）
        List<VariantRow> variants = repo.variantsOf(p.id()).stream()
                .filter(v -> !"PUBLISHED".equals(v.publishStatus()))
                .toList();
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
