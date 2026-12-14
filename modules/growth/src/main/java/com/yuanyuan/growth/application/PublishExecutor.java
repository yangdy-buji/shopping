package com.yuanyuan.growth.application;

import com.yuanyuan.agent.api.AssetApi;
import com.yuanyuan.agent.api.AssetApi.AssetView;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.site.SiteIdentity;
import com.yuanyuan.common.storage.ObjectStorage;
import com.yuanyuan.events.growth.PostPublishFailed;
import com.yuanyuan.growth.api.Platform;
import com.yuanyuan.growth.api.PostAdminApi.CheckIssue;
import com.yuanyuan.growth.domain.PlatformRules;
import com.yuanyuan.growth.domain.PublishPolicy;
import com.yuanyuan.growth.infrastructure.GrowthRepository;
import com.yuanyuan.growth.infrastructure.GrowthRepository.AccountRow;
import com.yuanyuan.growth.infrastructure.GrowthRepository.PostRow;
import com.yuanyuan.growth.infrastructure.GrowthRepository.VariantRow;
import com.yuanyuan.growth.infrastructure.PublishRepository;
import com.yuanyuan.growth.infrastructure.PublishRepository.Link;
import com.yuanyuan.growth.infrastructure.PublishRepository.Task;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.publish.MediaItem;
import com.yuanyuan.spi.publish.PlatformProfile;
import com.yuanyuan.spi.publish.PublishOutcome;
import com.yuanyuan.spi.publish.PublishReasons;
import com.yuanyuan.spi.publish.PublishRequest;
import com.yuanyuan.spi.publish.PublishStatus;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 执行发布队列（平台 SPI 计划 G3 步骤 4–5；引流页「发布 SPI 与排期发布」「幂等与重试」「配额与成本护栏」）。
 *
 * <ol>
 *   <li>认领：条件更新为 RUNNING 并写租约（两个线程或实例同时处理同一任务只有一个抢到）；
 *   <li>核对：帖子仍是审核通过时的版本（审核后改过的不发）；开关 growth.publish 与 growth.publish.&lt;平台&gt; 打开（关闭则顺延）；账号启用；
 *       <b>重跑自动检查 {@link PostChecks}</b>（价格、库存、素材授权可能已变，不过即 FAILED）；素材都已转存到公开前缀（转存中顺延，转存失败 FAILED）；
 *   <li>每日上限：锁账号行，按站点业务日数已占用（执行中占位、处理中、已发出、人工已发），上限 = min(账号 daily_cap, 平台配额的一半)，到上限顺延到下一业务日同一时刻；
 *   <li>路由：按身份绑定顺序（主用在前）取该账号已连接、覆盖该平台的提供方；任务已钉住提供方（上次已发出但结果未定）时只用它；
 *   <li>结果：Published → DONE、回写变体外部 id 与链接；Pending → POLLING（之后查状态）；Rejected → FAILED、不重试、发事件 PostPublishFailed；
 *       请求没发出、限流、额度、鉴权、账号未连接 → 换下一家，都不行则退避重试（1 分钟 × 2^n，上限 1 小时，最多 growth.publish.max-attempts 次）；
 *       已发出但失败（5xx）或结果未知（读超时）→ <b>不换家</b>，钉住该提供方退避重试——包的发布按变体 id 幂等（先查后发），换家会重复发帖。
 * </ol>
 *
 * 外部调用都在事务外；回写各自一个事务，条件带本轮租约。日志只记任务、变体 id 与原因码。
 */
@Service
public class PublishExecutor {

    private static final Logger log = LoggerFactory.getLogger(PublishExecutor.class);

    static final Duration LEASE = Duration.ofMinutes(10);
    static final Duration FLAG_OFF_RETRY = Duration.ofMinutes(15);
    static final Duration MEDIA_RETRY = Duration.ofMinutes(5);
    static final int MEDIA_MAX_DEFERS = 24;
    static final Duration POLL_GIVE_UP = Duration.ofHours(24);

    static String eventBizCode() {
        return SiteIdentity.self();
    }

    /** 一次处理的结果（测试与任务日志用）。 */
    public enum Result {
        SKIPPED,
        PUBLISHED,
        POLLING,
        FAILED,
        RETRY,
        DEFERRED,
        CANCELLED
    }

    private final GrowthRepository growth;
    private final PublishRepository repo;
    private final PostChecks checks;
    private final AssetApi assets;
    private final ObjectProvider<ObjectStorage> storage;
    private final PublishProviders providers;
    private final GrowthSettings settings;
    private final TransactionTemplate tx;
    private final ApplicationEventPublisher events;
    private final BioService bio;
    private final Clock clock;

    PublishExecutor(
            GrowthRepository growth,
            PublishRepository repo,
            PostChecks checks,
            AssetApi assets,
            ObjectProvider<ObjectStorage> storage,
            PublishProviders providers,
            GrowthSettings settings,
            TransactionTemplate tx,
            ApplicationEventPublisher events,
            BioService bio,
            Clock clock) {
        this.bio = bio;
        this.growth = growth;
        this.repo = repo;
        this.checks = checks;
        this.assets = assets;
        this.storage = storage;
        this.providers = providers;
        this.settings = settings;
        this.tx = tx;
        this.events = events;
        this.clock = clock;
    }

    /** 处理到期任务（每轮最多 limit 个）；总开关关闭时整轮跳过。人工任务只提醒。 */
    public Map<Result, Integer> runDue(int limit) {
        Map<Result, Integer> out = new java.util.EnumMap<>(Result.class);
        if (!settings.publishEnabled()) {
            return out;
        }
        LocalDateTime now = now();
        for (Long id : repo.manualDue(now, limit)) {
            remindManual(id);
        }
        for (Long id : repo.runnable(now, limit)) {
            Result r = process(id);
            out.merge(r, 1, Integer::sum);
        }
        return out;
    }

    /** 人工任务（新账号预热期）到点：只置「待人工发」，不调任何接口。 */
    void remindManual(long taskId) {
        LocalDateTime now = now();
        tx.executeWithoutResult(s -> {
            if (repo.markManualDue(taskId, now) == 1) {
                repo.find(taskId).ifPresent(t -> repo.variantStatus(t.variantId(), "MANUAL_DUE", null, now));
            }
        });
        log.info("发布任务 {} 到点，等待人工发布", taskId);
    }

    /** 处理一个任务（认领不到返回 SKIPPED）。 */
    public Result process(long taskId) {
        LocalDateTime now = now();
        LocalDateTime lease = now.plus(LEASE);
        if (!repo.claim(taskId, now, lease)) {
            return Result.SKIPPED;
        }
        Task t = repo.find(taskId).orElseThrow();
        try {
            return t.externalPostId() != null && t.providerCode() != null ? poll(t, lease) : publish(t, lease);
        } catch (RuntimeException e) {
            log.warn("发布任务 {} 处理异常（{}），稍后重试", taskId, e.getClass().getSimpleName());
            return retryOrFail(
                    t, lease, t.providerCode(), "INTERNAL:" + e.getClass().getSimpleName(), null);
        }
    }

    // ---------------------------------------------------------------- 发布

    /**
     * 执行一个发布任务：帖子或变体已不存在取消（POST_GONE），帖子版本变了或状态不是 SCHEDULED / PUBLISHED / FAILED 取消（POST_CHANGED）；
     * 平台开关 growth.publish.<平台> 关闭 15 分钟后再试；账号未启用、发布前检查不过、素材出错直接失败，素材未就绪每 5 分钟再试，累计顺延 24 次失败。
     * 候选为账号已绑定（LINKED）的提供方（钉住时只用那一家）；锁账号行按业务日用量核对每日上限（账号上限与平台上限一半取小），到上限顺延到下一业务日同一时刻。
     * 依次调用：结果未定钉住该家重试，参数错误或业务拒绝直接失败，账号未绑定标 NEEDS_REAUTH 换下一家；都没发出时未钉住且只有鉴权类错误为失败，否则保持钉住重试。
     */
    private Result publish(Task t, LocalDateTime lease) {
        Prepared p = prepare(t, lease);
        if (p.early() != null) {
            return p.early();
        }
        Routes r = routes(t, p.platform(), p.account());
        if (r.candidates().isEmpty()) {
            if (t.providerCode() != null) {
                // 钉住的提供方暂不可用：结果未定，不换家，稍后再试
                return retryOrFail(t, lease, t.providerCode(), "PROVIDER_UNAVAILABLE", null);
            }
            return fail(t, lease, p.v(), "NO_LINKED_PROVIDER", false);
        }

        // 每日上限（锁账号行，同账号串行）
        Result capped = reserveDailySlot(t, lease, p.account(), r.half());
        if (capped != null) {
            return capped;
        }
        return publishVia(t, lease, p, r);
    }

    /** 发布前核对的结果：early 非空即本轮到此为止（取消、顺延或失败），否则带上后面要用的帖子、变体、平台、账号与素材。 */
    private record Prepared(
            Result early, PostRow post, VariantRow v, Platform platform, AccountRow account, Media media) {

        static Prepared stop(Result r) {
            return new Prepared(r, null, null, null, null, null);
        }
    }

    /** 发布前核对：帖子与变体仍在且版本未变、平台开关、账号启用、重跑自动检查、素材已就绪。 */
    private Prepared prepare(Task t, LocalDateTime lease) {
        Optional<PostRow> postOpt = growth.findPost(t.postId());
        List<VariantRow> vs = growth.variantsByIds(List.of(t.variantId()));
        if (postOpt.isEmpty() || vs.isEmpty()) {
            return Prepared.stop(cancel(t, lease, "POST_GONE"));
        }
        PostRow post = postOpt.get();
        VariantRow v = vs.getFirst();
        String st = post.status();
        if (post.version() != t.postVersion()
                || !(st.equals("SCHEDULED") || st.equals("PUBLISHED") || st.equals("FAILED"))) {
            return Prepared.stop(cancel(t, lease, "POST_CHANGED"));
        }
        Platform platform = Platform.valueOf(v.platform());
        if (!settings.platformPublishEnabled(platform)) {
            return Prepared.stop(defer(t, lease, null, now().plus(FLAG_OFF_RETRY), 0, "PLATFORM_DISABLED"));
        }
        AccountRow account =
                v.accountId() == null ? null : growth.findAccount(v.accountId()).orElse(null);
        if (account == null || !"ACTIVE".equals(account.status())) {
            return Prepared.stop(fail(t, lease, v, "ACCOUNT_DISABLED", false));
        }
        Map<Long, AccountRow> acc = new HashMap<>();
        acc.put(account.id(), account);
        List<CheckIssue> issues = checks.run(
                post,
                List.of(v),
                id -> acc.computeIfAbsent(id, k -> growth.findAccount(k).orElse(null)));
        if (!issues.isEmpty()) {
            return Prepared.stop(
                    fail(t, lease, v, "CHECK_FAILED:" + issues.getFirst().code(), false));
        }
        Media media = media(v);
        if (media.failure() != null) {
            return Prepared.stop(fail(t, lease, v, media.failure(), false));
        }
        if (media.notReady()) {
            if (t.deferCount() + 1 >= MEDIA_MAX_DEFERS) {
                return Prepared.stop(fail(t, lease, v, "MEDIA_NOT_READY", false));
            }
            return Prepared.stop(defer(t, lease, null, now().plus(MEDIA_RETRY), 1, "MEDIA_NOT_READY"));
        }
        return new Prepared(null, post, v, platform, account, media);
    }

    /** 路由候选：SPI 平台、账号在各提供方的授权链接、可用的提供方编码（按顺序）与其中最小的平台配额一半。 */
    private record Routes(
            com.yuanyuan.spi.publish.Platform sp, Map<String, Link> links, List<String> candidates, int half) {}

    /** 取候选提供方：已钉住时只用那一家，否则按身份绑定顺序；要求账号已连接（LINKED）且提供方覆盖该平台。 */
    private Routes routes(Task t, Platform platform, AccountRow account) {
        com.yuanyuan.spi.publish.Platform sp = com.yuanyuan.spi.publish.Platform.valueOf(platform.name());
        Map<String, Link> links = new HashMap<>();
        repo.linksOf(account.id()).forEach(l -> links.put(l.providerCode(), l));
        List<String> candidates = new ArrayList<>();
        int half = Integer.MAX_VALUE;
        List<String> order = t.providerCode() != null ? List.of(t.providerCode()) : providers.boundCodes();
        for (String code : order) {
            Link l = links.get(code);
            Optional<PlatformProfile> pp = providers.profile(code).flatMap(p -> p.platform(sp));
            if (l != null && "LINKED".equals(l.status()) && pp.isPresent()) {
                candidates.add(code);
                half = Math.min(half, pp.get().dailyCap().half());
            }
        }
        return new Routes(sp, links, candidates, half);
    }

    /** 锁账号行核对每日上限并占位；到上限顺延到下一业务日同一时刻并返回结果，占位成功返回 null。 */
    private Result reserveDailySlot(Task t, LocalDateTime lease, AccountRow account, int half) {
        int cap = PublishPolicy.dailyCap(account.dailyCap(), half);
        Instant nowI = clock.instant();
        Instant[] day = PublishPolicy.businessDay(nowI);
        Boolean reserved = tx.execute(s -> {
            repo.lockAccount(account.id());
            long used = repo.usedBetween(account.id(), utc(day[0]), utc(day[1]));
            if (used >= cap) {
                return false;
            }
            return repo.reserve(t.id(), lease, utc(nowI)) == 1;
        });
        if (!Boolean.TRUE.equals(reserved)) {
            Instant next = PublishPolicy.nextBusinessDaySameTime(t.dueAt().toInstant(ZoneOffset.UTC), nowI);
            log.info("发布任务 {} 账号 {} 已到今日上限 {}，顺延到 {}", t.id(), account.id(), cap, next);
            return defer(t, lease, utc(next), null, 0, "DAILY_CAP");
        }
        return null;
    }

    /** 依次经候选提供方发布：结果未定钉住重试、参数错误或业务拒绝失败、账号未绑定标 NEEDS_REAUTH 换下一家；都没发出按鉴权与钉住情况失败或退避。 */
    private Result publishVia(Task t, LocalDateTime lease, Prepared p, Routes r) {
        VariantRow v = p.v();
        AccountRow account = p.account();
        com.yuanyuan.spi.publish.Platform sp = r.sp();
        List<String> errors = new ArrayList<>();
        boolean onlyAuth = true;
        Duration retryAfter = null;
        for (String code : r.candidates()) {
            Link l = r.links().get(code);
            PlatformProfile pp =
                    providers.profile(code).flatMap(x -> x.platform(sp)).orElseThrow();
            PublishRequest req = request(t, v, sp, l.accountRef(), p.media().items(), pp, p.post());
            PublishOutcome o;
            try {
                o = providers.call(code, (x, ctx) -> x.publish(ctx, req));
            } catch (SpiException e) {
                SpiException.Kind k = e.kind();
                String err = code + ":" + k + e.reasonCode().map(rc -> ":" + rc).orElse("");
                if (k == SpiException.Kind.UNKNOWN_OUTCOME || (k == SpiException.Kind.RETRYABLE && !e.notSent())) {
                    // 可能已经发出：钉住这一家重试（包按变体 id 先查后发）
                    log.warn("发布任务 {} 经 {} 结果未定（{}），钉住该提供方重试", t.id(), code, k);
                    return retryOrFail(t, lease, code, err, e.retryAfter().orElse(null));
                }
                if (k == SpiException.Kind.BUSINESS_REJECTED
                        && e.reasonCode()
                                .filter(PublishReasons.ACCOUNT_NOT_LINKED::equals)
                                .isPresent()) {
                    markLink(account.id(), code, "NEEDS_REAUTH", err);
                } else if (k == SpiException.Kind.INVALID_REQUEST || k == SpiException.Kind.BUSINESS_REJECTED) {
                    return fail(t, lease, v, err, false);
                } else if (k != SpiException.Kind.AUTH_FAILED && k != SpiException.Kind.ACCOUNT_SUSPENDED) {
                    onlyAuth = false;
                }
                if (e.retryAfter().isPresent()
                        && (retryAfter == null || e.retryAfter().get().compareTo(retryAfter) > 0)) {
                    retryAfter = e.retryAfter().get();
                }
                errors.add(err);
                log.info("发布任务 {} 经 {} 未发出（{}），换下一家", t.id(), code, k);
                continue;
            }
            return outcome(t, lease, v, code, o);
        }
        String err = String.join(";", errors);
        // 已钉住（之前某次结果未定，帖子可能已经发出）：候选只有钉住的那一家，这一轮“未发出”不能说明上一次也没发出。
        // 任何退出路径都必须保持钉住——清掉它下一轮会重新路由到另一家，同一变体发两遍；鉴权失败也只重试，次数用尽后转失败由人核对。
        String pinned = t.providerCode();
        if (onlyAuth && pinned == null) {
            return fail(t, lease, v, "AUTH:" + err, false);
        }
        return retryOrFail(t, lease, pinned, err, retryAfter);
    }

    private Result outcome(Task t, LocalDateTime lease, VariantRow v, String code, PublishOutcome o) {
        LocalDateTime now = now();
        return switch (o) {
            case PublishOutcome.Published p -> {
                tx.executeWithoutResult(s -> {
                    if (repo.markDone(t.id(), lease, code, p.ref().id(), now, now) == 1) {
                        repo.variantPublished(v.id(), code, p.platformPostId(), p.url(), now, now);
                        repo.refreshPostStatus(t.postId(), now);
                        bio.pinPublished(v.id(), now);
                    }
                });
                log.info("发布任务 {} 已经 {} 发出", t.id(), code);
                yield Result.PUBLISHED;
            }
            case PublishOutcome.Pending p -> {
                tx.executeWithoutResult(s -> {
                    if (repo.markPolling(t.id(), lease, code, p.ref().id(), now.plus(p.retryAfter()), now) == 1) {
                        repo.variantStatus(v.id(), "PUBLISHING", null, now);
                    }
                });
                yield Result.POLLING;
            }
            case PublishOutcome.Rejected r -> fail(t, lease, v, code + ":REJECTED:" + r.reasonCode(), true);
        };
    }

    // ---------------------------------------------------------------- 查状态（异步发布）

    private Result poll(Task t, LocalDateTime lease) {
        VariantRow v = growth.variantsByIds(List.of(t.variantId())).stream()
                .findFirst()
                .orElse(null);
        if (v == null) {
            return cancel(t, lease, "POST_GONE");
        }
        com.yuanyuan.spi.publish.Platform sp = com.yuanyuan.spi.publish.Platform.valueOf(v.platform());
        PublishStatus s;
        try {
            s = providers.call(
                    t.providerCode(),
                    (p, ctx) -> p.status(ctx, new com.yuanyuan.spi.publish.ExternalPostRef(t.externalPostId(), sp)));
        } catch (SpiException e) {
            LocalDateTime next = now().plus(e.retryAfter().orElse(Duration.ofMinutes(2)));
            repo.pollLater(t.id(), lease, next, t.providerCode() + ":" + e.kind(), now());
            return Result.POLLING;
        }
        LocalDateTime now = now();
        switch (s.state()) {
            case PUBLISHED -> {
                tx.executeWithoutResult(x -> {
                    if (repo.markDone(t.id(), lease, t.providerCode(), t.externalPostId(), now, now) == 1) {
                        repo.variantPublished(
                                v.id(), t.providerCode(), s.platformPostId(), s.url(), t.publishedAt(), now);
                        repo.refreshPostStatus(t.postId(), now);
                        bio.pinPublished(v.id(), t.publishedAt());
                    }
                });
                return Result.PUBLISHED;
            }
            case PENDING -> {
                if (t.publishedAt() != null
                        && t.publishedAt().plus(POLL_GIVE_UP).isBefore(now)) {
                    return fail(t, lease, v, t.providerCode() + ":STATUS_TIMEOUT", true);
                }
                repo.pollLater(t.id(), lease, now.plus(s.retryAfter()), null, now);
                return Result.POLLING;
            }
            default -> {
                String reason = s.reasonCode() == null ? s.state().name() : s.reasonCode();
                return fail(t, lease, v, t.providerCode() + ":REJECTED:" + reason, true);
            }
        }
    }

    // ---------------------------------------------------------------- 回写

    private Result fail(Task t, LocalDateTime lease, VariantRow v, String error, boolean attempted) {
        LocalDateTime now = now();
        Platform platform = Platform.valueOf(v.platform());
        boolean done = Boolean.TRUE.equals(tx.execute(s -> {
            if (repo.markFailed(t.id(), lease, attempted, error, false, now) != 1) {
                return false;
            }
            repo.variantStatus(v.id(), "FAILED", error, now);
            repo.refreshPostStatus(t.postId(), now);
            events.publishEvent(new PostPublishFailed(
                    UUID.randomUUID().toString(),
                    String.valueOf(v.id()),
                    clock.instant(),
                    t.postId(),
                    v.id(),
                    platform.name(),
                    reasonOf(error),
                    eventBizCode()));
            return true;
        }));
        if (done) {
            log.warn("发布任务 {}（变体 {}）失败，不再重试：{}", t.id(), v.id(), reasonOf(error));
        }
        return Result.FAILED;
    }

    private Result retryOrFail(Task t, LocalDateTime lease, String sticky, String error, Duration retryAfter) {
        int failures = t.attempt() + 1;
        if (failures >= settings.publishMaxAttempts()) {
            VariantRow v = growth.variantsByIds(List.of(t.variantId())).stream()
                    .findFirst()
                    .orElse(null);
            if (v != null) {
                return fail(t, lease, v, "RETRIES_EXHAUSTED:" + error, true);
            }
        }
        LocalDateTime next = now().plus(PublishPolicy.backoff(failures, retryAfter));
        repo.retryLater(t.id(), lease, next, sticky, error, now());
        return Result.RETRY;
    }

    private Result defer(Task t, LocalDateTime lease, LocalDateTime dueAt, LocalDateTime next, int inc, String reason) {
        repo.defer(t.id(), lease, dueAt, next, inc, reason, now());
        return Result.DEFERRED;
    }

    private Result cancel(Task t, LocalDateTime lease, String reason) {
        LocalDateTime now = now();
        tx.executeWithoutResult(s -> {
            if (repo.cancel(t.id(), lease, reason, now) == 1) {
                repo.refreshPostStatus(t.postId(), now);
            }
        });
        log.info("发布任务 {} 取消：{}", t.id(), reason);
        return Result.CANCELLED;
    }

    private void markLink(long accountId, String code, String status, String error) {
        repo.setLinkStatus(accountId, code, status, error, now());
    }

    // ---------------------------------------------------------------- 请求

    private record Media(List<MediaItem> items, boolean notReady, String failure) {}

    /** 素材只用对象存储公开前缀下的地址（G1b 转存后的外部图、模板出图）；转存中顺延，转存失败或私有对象不能发。 */
    private Media media(VariantRow v) {
        List<MediaItem> items = new ArrayList<>();
        ObjectStorage s = storage.getIfAvailable();
        for (Long id : GrowthJson.longs(v.assetIdsJson())) {
            AssetView a;
            try {
                a = assets.get(id);
            } catch (BizException e) {
                return new Media(List.of(), false, "MEDIA_NOT_FOUND");
            }
            if (a.s3Key() == null || a.s3Key().isBlank()) {
                if ("FAILED".equals(a.rehostStatus())) {
                    return new Media(List.of(), false, "MEDIA_REHOST_FAILED");
                }
                return new Media(List.of(), true, null);
            }
            if (s == null || ObjectStorage.PUBLIC_PREFIXES.stream().noneMatch(a.s3Key()::startsWith)) {
                return new Media(List.of(), false, "MEDIA_NOT_PUBLIC");
            }
            MediaItem.Type type = "VIDEO".equalsIgnoreCase(a.type()) ? MediaItem.Type.VIDEO : MediaItem.Type.IMAGE;
            items.add(new MediaItem(s.publicUrl(a.s3Key()), type, null, ""));
        }
        return new Media(items, false, null);
    }

    private static PublishRequest request(
            Task t,
            VariantRow v,
            com.yuanyuan.spi.publish.Platform sp,
            String accountRef,
            List<MediaItem> media,
            PlatformProfile pp,
            PostRow post) {
        Platform p = Platform.valueOf(v.platform());
        List<String> tags = GrowthJson.strings(v.hashtagsJson());
        StringBuilder text = new StringBuilder(v.text() == null ? "" : v.text().strip());
        String line = PlatformRules.hashtagLine(tags);
        if (!line.isEmpty()) {
            text.append(text.isEmpty() ? "" : "\n").append(line);
        }
        PlatformRules.Limits l = PlatformRules.limits(p);
        if (l.linkInText() && v.linkUrl() != null && !v.linkUrl().isBlank()) {
            text.append("\n").append(v.linkUrl());
        }
        List<MediaItem> m = media.size() > pp.maxMedia() ? media.subList(0, pp.maxMedia()) : media;
        String link = p == Platform.PINTEREST ? v.linkUrl() : null;
        return new PublishRequest(
                String.valueOf(v.id()),
                sp,
                accountRef,
                text.toString(),
                m,
                link,
                post.title(),
                null,
                // 一期经聚合服务（其 TikTok 应用已审核）直接公开发布；发到草稿箱留给以后的 TikTok 直连（未审核应用）
                false);
    }

    /** 事件与通知里的原因码：去掉提供方前缀与细节，只留第一段原因。 */
    static String reasonOf(String error) {
        if (error == null || error.isBlank()) {
            return "UNKNOWN";
        }
        String e = error;
        int rej = e.indexOf("REJECTED:");
        if (rej >= 0) {
            return e.substring(rej + "REJECTED:".length()).split("[;:]")[0];
        }
        return e.split("[;:]")[0];
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC).truncatedTo(ChronoUnit.MILLIS);
    }

    private static LocalDateTime utc(Instant i) {
        return LocalDateTime.ofInstant(i, ZoneOffset.UTC);
    }
}
