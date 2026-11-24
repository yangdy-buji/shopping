package com.yuanyuan.b2b.application;

import com.yuanyuan.b2b.api.PublishFailCode;
import com.yuanyuan.b2b.api.PublishRunStatus;
import com.yuanyuan.b2b.api.PublishTrigger;
import com.yuanyuan.b2b.domain.PublishFailure;
import com.yuanyuan.b2b.domain.SiteImages;
import com.yuanyuan.b2b.domain.SiteStorage;
import com.yuanyuan.b2b.domain.SiteStorageException;
import com.yuanyuan.b2b.infrastructure.PublishRequestRepository;
import com.yuanyuan.b2b.infrastructure.PublishRequestRepository.RequestRow;
import com.yuanyuan.b2b.infrastructure.PublishRunRepository;
import com.yuanyuan.b2b.infrastructure.PublishRunRepository.RunRow;
import com.yuanyuan.channel.open.api.SiteDeployApi;
import com.yuanyuan.channel.open.api.SiteDeployApi.DeployTriggerResult;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.common.storage.ObjectStorage;
import com.yuanyuan.product.api.ProductStatus;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * 执行发布（worker 每 30 秒一轮，ShedLock 保证单实例）：认领手动请求、回滚或到期的自动发布 → 构建并校验快照 → 上传媒体与快照 →
 * 最后更新 latest.json → 触发站点构建 → 等待上线。数据库只在短事务里用，对象存储与外部调用都在事务之外。
 *
 * <p>写 latest.json 之前先条件更新记录（{@code beforeLatest}）：记录已被判中断就放弃，不会用旧内容覆盖。写上之后记 {@code latest_at}，
 * 从此只重试部署钩子，不再从库里重建。构建时限 8 分钟，小于中断判定的 10 分钟，再小于任务锁的 15 分钟。
 */
@Component
class SitePublisher {

    static final String LATEST = "latest.json";
    static final Duration BUILD_LIMIT = Duration.ofMinutes(8);
    static final Duration STALE_AFTER = Duration.ofMinutes(10);
    /** 失败后同样内容的自动重试间隔。 */
    static final Duration RETRY_AFTER = Duration.ofMinutes(15);

    /** 强制发布（产品封禁）失败后的重试间隔。 */
    static final Duration FORCED_RETRY_AFTER = Duration.ofMinutes(5);
    /** 部署钩子最多试几次，第 n 次失败后隔 n 个间隔。 */
    static final int HOOK_TRIES = 3;

    static final Duration HOOK_RETRY_AFTER = Duration.ofMinutes(1);

    /** 回滚时库里的内容发不出去。 */
    private static final String UNBUILDABLE = "0".repeat(64);

    private static final long MAX_IMAGE_BYTES = 15L * 1024 * 1024;
    private static final String JSON_TYPE = "application/json";
    /** 发布不可用而召回或已切换的发布卡着：告警限频。 */
    static final Duration UNAVAILABLE_ALERT_EVERY = Duration.ofMinutes(10);

    private static final Logger log = LoggerFactory.getLogger(SitePublisher.class);

    private final PublishRunRepository runs;
    private final PublishRequestRepository requests;
    private final ListingProducts products;
    private final SnapshotReader reader;
    private final PublishRequests publishRequests;
    private final SiteBlockGuard siteBlocks;
    private final SiteMediaCache cache;
    private final PublishAvailability availability;
    private final B2bSettings settings;
    private final SiteStorage site;
    private final ObjectStorage source;
    private final SiteDeployApi deploy;
    private final IdGenerator ids;
    private final Clock clock;
    private final TransactionTemplate tx;

    /** 上次“发布不可用”告警的时间（进程内；任务单实例执行）。 */
    LocalDateTime unavailableAlertedAt;

    SitePublisher(
            PublishRunRepository runs,
            PublishRequestRepository requests,
            ListingProducts products,
            SnapshotReader reader,
            PublishRequests publishRequests,
            SiteBlockGuard siteBlocks,
            SiteMediaCache cache,
            PublishAvailability availability,
            B2bSettings settings,
            SiteStorage site,
            ObjectStorage source,
            SiteDeployApi deploy,
            IdGenerator ids,
            Clock clock,
            PlatformTransactionManager txManager) {
        this.runs = runs;
        this.requests = requests;
        this.products = products;
        this.reader = reader;
        this.publishRequests = publishRequests;
        this.siteBlocks = siteBlocks;
        this.cache = cache;
        this.availability = availability;
        this.settings = settings;
        this.site = site;
        this.source = source;
        this.deploy = deploy;
        this.ids = ids;
        this.clock = clock;
        this.tx = new TransactionTemplate(txManager);
        this.tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    /**
     * 推进一轮。
     *
     * @param progress 长构建期间反复调用（任务心跳）
     * @return 这一轮处理了一次发布
     */
    boolean runOnce(Runnable progress) {
        boolean available = availability.available();
        recoverStale(available);
        RunRow run = claim(available);
        if (run == null) {
            if (!available) {
                alertIfStuck();
            }
            return false;
        }
        Work work = new Work(run, progress);
        try {
            if (run.latestAt() != null) {
                resume(work);
            } else if (run.trigger() == PublishTrigger.ROLLBACK) {
                rollback(work);
            } else {
                publish(work);
            }
        } catch (PublishFailure e) {
            fail(work, e);
        } catch (SiteStorageException e) {
            fail(work, new PublishFailure(PublishFailCode.STORAGE_FAILED, e.getMessage()));
        } catch (RuntimeException e) {
            log.error("B2B 站点发布 {} 出错", run.id(), e);
            fail(
                    work,
                    new PublishFailure(
                            PublishFailCode.INTERNAL_ERROR, e.getClass().getSimpleName()));
        }
        // 失败先落库、先告警，再做可能很慢的收尾；进程崩溃（Error）不走到这里
        work.after.run();
        return true;
    }

    /**
     * 发布不可用（开关关了 / 配置没了）时召回出不去，也没有失败记录：站点上有过内容而强制发布等着，或有一条已（可能）切换 latest.json
     * 的记录卡在 BUILDING，就告警（限频）。从没发布过的站点没有可撤的内容，不告警。
     */
    private void alertIfStuck() {
        LocalDateTime now = now();
        if (unavailableAlertedAt != null
                && unavailableAlertedAt.plus(UNAVAILABLE_ALERT_EVERY).isAfter(now)) {
            return;
        }
        boolean forced = requests.get().forced() && runs.latestWritten().isPresent();
        RunRow stuck = runs.current().filter(r -> stuck(r, now)).orElse(null);
        if (!forced && stuck == null) {
            return;
        }
        unavailableAlertedAt = now;
        log.error(
                "B2B_SITE_PUBLISH_UNAVAILABLE reason={}{}{}",
                availability.enabled() ? "not-configured" : "disabled",
                forced ? " forced=true" : "",
                stuck == null ? "" : " run=" + stuck.id());
    }

    /** latest.json 已切换；或走到写 latest.json 那一步后中断、没法核对（可能已切换）。 */
    private static boolean stuck(RunRow r, LocalDateTime now) {
        return r.statusEnum() == PublishRunStatus.BUILDING
                && (r.latestAt() != null
                        || (r.contentSha256() != null
                                && r.buildingAt() != null
                                && r.buildingAt().plus(STALE_AFTER).isBefore(now)));
    }

    // ---------------------------------------------------------------- 认领

    /** 进程中断留下的：走到要写 latest.json 那一步的先去桶里核对，已经切过去就接着触发构建，没切才算失败。 */
    private void recoverStale(boolean available) {
        for (RunRow r : runs.staleBuilding(now().minus(STALE_AFTER))) {
            if (r.contentSha256() != null) {
                Switched s = available ? switched(r.snapshotVersion()) : Switched.UNKNOWN;
                if (s == Switched.UNKNOWN) {
                    log.warn("B2B 站点发布 {} 中断，暂时无法核对 latest.json，下一轮再看", r.id());
                    continue;
                }
                if (s == Switched.YES) {
                    written(r, r.version(), r.requestGeneration(), now());
                    continue;
                }
            }
            PublishFailure f = new PublishFailure(PublishFailCode.INTERRUPTED, "");
            Integer n = tx.execute(s -> {
                requests.lock();
                return runs.fail(r.id(), r.version(), null, f.reason(), now());
            });
            if (n != null && n > 0) {
                alert(r, f.reason());
            }
        }
    }

    private RunRow claim(boolean available) {
        return tx.execute(s -> {
            RequestRow req = requests.lock();
            LocalDateTime now = now();
            RunRow building = runs.building().orElse(null);
            if (building != null) {
                return inFlight(building, available, req, now);
            }
            if (!available || !req.dirty() || !due(req, now) || backingOff(req, now)) {
                return null;
            }
            long id = ids.nextId();
            runs.insert(id, PublishTrigger.AUTO, null, null, req.generation(), req.forceReason(), now, now);
            return runs.find(id).orElseThrow();
        });
    }

    /** 排队的开始构建；latest 已切、等着重试钩子的到点继续；构建中的不动。 */
    private RunRow inFlight(RunRow run, boolean available, RequestRow req, LocalDateTime now) {
        if (run.latestAt() != null) {
            boolean ready = run.nextHookAt() == null || !run.nextHookAt().isAfter(now);
            return available && ready ? run : null;
        }
        if (run.buildingAt() != null) {
            return null;
        }
        if (!available) {
            runs.fail(run.id(), run.version(), null, PublishFailCode.DISABLED.name(), now);
            log.info("B2B 站点发布 {} 排队期间发布被关闭，取消", run.id());
            return null;
        }
        return runs.start(run.id(), run.version(), req.generation(), now) == 0
                ? null
                : runs.find(run.id()).orElseThrow();
    }

    /** 强制发布不等；否则最后一次修改后安静了一个去抖时间，一直有修改时最早一次修改起两个去抖时间也发。 */
    private boolean due(RequestRow req, LocalDateTime now) {
        Duration d = Duration.ofSeconds(settings.debounceSeconds());
        return req.forced()
                || !req.updatedAt().plus(d).isAfter(now)
                || (req.dirtySince() != null
                        && !req.dirtySince().plus(d.multipliedBy(2)).isAfter(now));
    }

    /** 上一次（不算回滚）失败后内容没再变：内容本身的问题等下一次修改，其余隔一段时间再试；强制发布一律隔较短时间再试。 */
    private boolean backingOff(RequestRow req, LocalDateTime now) {
        RunRow last = runs.latestNotRollback().orElse(null);
        if (last == null) {
            return false;
        }
        PublishFailCode code = SitePublishService.failCode(last.failReason());
        if (code == null
                || !code.alerts()
                || (last.requestGeneration() != null && last.requestGeneration() != req.generation())) {
            return false;
        }
        if (last.statusEnum() == PublishRunStatus.SKIPPED) {
            // 分不清是不是新修改的跳过：标记留着等人工，同样的内容不反复；强制发布不受限
            return !req.forced();
        }
        if (last.statusEnum() != PublishRunStatus.FAILED) {
            return false;
        }
        if (req.forced()) {
            return last.updatedAt().plus(FORCED_RETRY_AFTER).isAfter(now);
        }
        return !code.retryable() || last.updatedAt().plus(RETRY_AFTER).isAfter(now);
    }

    // ---------------------------------------------------------------- 发布

    private void publish(Work w) {
        Latest before = readLatest();
        SnapshotSource data = reader.read();
        w.generation = data.generation();
        Media media = new Media(w);
        SnapshotBuilder.Built built;
        try {
            built = SnapshotBuilder.build(data, media::siteKey, clock.instant());
        } catch (PublishFailure e) {
            if (e.code().empty() && runs.latestWritten().isEmpty()) {
                skipEmpty(w, e);
                return;
            }
            throw e;
        }
        String json = SnapshotJson.write(built.model());
        SnapshotValidator.requireValid(json);
        // 先看与站点停着的快照是不是一样：一样就是没有修改，不必管回滚时记没记下库里的哈希
        RunRow same = before == null || !before.contentSha256().equals(built.contentSha256())
                ? null
                : published(before).orElse(null);
        if (same != null) {
            skip(w, built, same);
            return;
        }
        if (w.run.trigger() == PublishTrigger.AUTO && !data.forced() && keepsRollback(w, built)) {
            return;
        }
        media.upload();
        String version = built.model().catalogVersion();
        site.put(snapshotKey(version), JSON_TYPE, json.getBytes(StandardCharsets.UTF_8));
        goLive(w, version, built.contentSha256(), built.productIds());
    }

    /** 从没发布过的站点还没有可发的内容（首次导入、只有类目或草稿）：跳过，不算失败、不告警；标记留着，等下一次修改再看。 */
    private void skipEmpty(Work w, PublishFailure e) {
        tx.executeWithoutResult(s -> {
            requests.lock();
            if (runs.skip(w.run.id(), w.version, null, e.reason(), w.generation, now()) > 0) {
                log.info("B2B 站点发布 {} 跳过：站点从没发布过，还没有可发的内容（{}）", w.run.id(), e.code());
            }
        });
    }

    /**
     * 站点停在回滚版本时，自动发布要不要跳过：库里的内容与回滚时一样（期间只有知识库草稿、停用的类目这类不上站的修改）就跳过。
     * 回滚时没记下哈希的分不清：保持回滚，但不悄悄吞掉——待发布标记留着、告警一次、状态里可见，以这次的内容作基准，等人工决定。
     */
    private boolean keepsRollback(Work w, SnapshotBuilder.Built built) {
        RunRow rollback = runs.currentRollback().orElse(null);
        if (rollback == null) {
            return false;
        }
        boolean known = rollback.dbSha256() != null;
        if (known && !rollback.dbSha256().equals(built.contentSha256())) {
            return false;
        }
        boolean flagged = runs.hashUnknownSince(rollback.id());
        if (known && !flagged) {
            skip(w, built, null);
            return true;
        }
        String reason = PublishFailCode.ROLLED_BACK_HASH_UNKNOWN.name();
        Integer n = tx.execute(s -> {
            requests.lock();
            runs.setDatabaseHash(rollback.id(), built.contentSha256());
            return runs.skip(w.run.id(), w.version, built.contentSha256(), reason, w.generation, now());
        });
        if (n != null && n > 0 && !flagged) {
            alert(w.run, reason);
        }
        return true;
    }

    /** latest.json 指着的快照确实发出去了（等待上线或已上线）；发了但没成功的要能原样重发。 */
    private Optional<RunRow> published(Latest latest) {
        return runs.latestOfSnapshot(latest.catalogVersion())
                .filter(r ->
                        r.statusEnum() == PublishRunStatus.LIVE || r.statusEnum() == PublishRunStatus.WAITING_LIVE);
    }

    /** @param same 内容相同、已发出去的那条：关联的产品可能换过，并进它的产品集；没有为空 */
    private void skip(Work w, SnapshotBuilder.Built built, RunRow same) {
        tx.executeWithoutResult(s -> {
            requests.lock();
            if (runs.skip(w.run.id(), w.version, built.contentSha256(), null, w.generation, now()) > 0) {
                requests.clearDirty(w.generation);
                if (same != null) {
                    runs.addProducts(same.id(), built.productIds(), now());
                    if (same.trigger() == PublishTrigger.ROLLBACK) {
                        // 回滚时没记下哈希的：库里与站点停着的快照一样，就以它为基准（已记下的不改）
                        runs.setDatabaseHash(same.id(), built.contentSha256());
                    }
                }
                log.info("B2B 站点发布 {} 内容没有变化，跳过", w.run.id());
            }
        });
    }

    // ---------------------------------------------------------------- 回滚

    private void rollback(Work w) {
        String target = w.run.snapshotVersion();
        SnapshotSource data = reader.read();
        // 到这一刻为止的修改算积压，回滚写完 latest 后一并清掉；之后的修改照常自动发布
        w.generation = data.generation();
        byte[] bytes = site.get(snapshotKey(target))
                .orElseThrow(() -> new PublishFailure(PublishFailCode.SNAPSHOT_MISSING, target));
        String json = new String(bytes, StandardCharsets.UTF_8);
        SnapshotValidator.requireValid(json);
        JsonNode tree = SnapshotJson.parse(json);
        String sha256 = SnapshotJson.contentSha256(tree);
        if (!target.equals(SnapshotJson.model(tree).catalogVersion())
                || !target.endsWith("-" + sha256.substring(0, 8))) {
            throw new PublishFailure(PublishFailCode.INVALID_SNAPSHOT, "catalogVersion does not match the content");
        }
        List<Long> productIds = runs.productsOfSnapshot(target);
        requireNoBlockedProduct(productIds);
        // 成功与否都记（出错时可能已经切换了）；失败的先落库、先告警
        w.after = () -> storeDatabaseHash(w, data);
        goLive(w, target, sha256, productIds);
    }

    /** 旧快照自己涉及的产品（不看如今的关联）：有封禁的、查不到的、或不清楚涉及哪些，都不能借回滚重新上站。 */
    private void requireNoBlockedProduct(List<Long> productIds) {
        if (productIds.isEmpty()) {
            throw new PublishFailure(PublishFailCode.ROLLBACK_PRODUCTS_UNKNOWN, "no products recorded");
        }
        Map<Long, ListingProducts.Ref> refs = products.find(productIds);
        long blocked = refs.values().stream()
                .filter(r -> r.status() == ProductStatus.BLOCKED)
                .count();
        if (blocked > 0) {
            throw new PublishFailure(PublishFailCode.ROLLBACK_BLOCKED_PRODUCT, blocked + " blocked product(s)");
        }
        long missing = productIds.stream().filter(p -> !refs.containsKey(p)).count();
        if (missing > 0) {
            throw new PublishFailure(PublishFailCode.ROLLBACK_PRODUCTS_UNKNOWN, missing + " missing product(s)");
        }
    }

    /**
     * 记下回滚时库里内容的哈希（data 是切换之前读的）。放在切换与触发构建之后、出什么错都不影响回滚。内容本身发不出去（空目录、缺图、坏图）
     * 记全零：之后修好的内容一定不同，照常发布；其余算不出的（读取出错等）留空，见 {@link #keepsRollback}。
     */
    private void storeDatabaseHash(Work w, SnapshotSource data) {
        try {
            runs.setDatabaseHash(w.run.id(), databaseHash(w, data));
        } catch (RuntimeException e) {
            log.warn("B2B 站点回滚 {}：库里的内容此刻算不出哈希（{}）", w.run.id(), e.getClass().getSimpleName());
        }
    }

    private String databaseHash(Work w, SnapshotSource data) {
        try {
            return SnapshotBuilder.build(data, new Media(w)::siteKey, clock.instant())
                    .contentSha256();
        } catch (PublishFailure e) {
            if (e.content()) {
                return UNBUILDABLE;
            }
            throw e;
        }
    }

    /** 切换之后中断或钩子没成的接着做；回滚没来得及记哈希的，库里没再改过就补记。 */
    private void resume(Work w) {
        boolean missing = w.run.trigger() == PublishTrigger.ROLLBACK && w.run.dbSha256() == null;
        try {
            hook(w);
        } finally {
            if (missing) {
                fillDatabaseHash(w);
            }
        }
    }

    private void fillDatabaseHash(Work w) {
        try {
            SnapshotSource data = reader.read();
            if (w.generation != null && data.generation() == w.generation) {
                // 构建的时限从最初开始算起，恢复时多半早过了；补哈希另给一份
                w.deadline = now().plus(BUILD_LIMIT);
                storeDatabaseHash(w, data);
            }
        } catch (RuntimeException e) {
            log.warn("B2B 站点回滚 {}：补记哈希失败（{}）", w.run.id(), e.getClass().getSimpleName());
        }
    }

    // ---------------------------------------------------------------- 上线

    /** 更新 latest.json → 记下已切换 → 触发站点构建。 */
    private void goLive(Work w, String snapshotVersion, String sha256, Collection<Long> productIds) {
        w.checkDeadline();
        Integer gate = tx.execute(s -> {
            int n = runs.beforeLatest(w.run.id(), w.version, snapshotVersion, sha256, w.generation, now());
            if (n > 0) {
                // 先于 latest 落库：切换之后封禁的产品，封禁监听查得到
                runs.addProducts(w.run.id(), productIds, now());
            }
            return n;
        });
        if (gate == null || gate == 0) {
            log.warn("B2B 站点发布 {} 已被判中断，放弃", w.run.id());
            return;
        }
        w.version++;
        ObjectNode latest = SnapshotJson.object();
        latest.put("catalogVersion", snapshotVersion);
        latest.put("key", site.fullKey(snapshotKey(snapshotVersion)));
        latest.put("contentSha256", sha256);
        try {
            site.put(LATEST, JSON_TYPE, SnapshotJson.writeNode(latest).getBytes(StandardCharsets.UTF_8));
        } catch (SiteStorageException e) {
            // 写请求报错不等于没写上
            Switched s = switched(snapshotVersion);
            if (s == Switched.NO) {
                throw e;
            }
            if (s == Switched.UNKNOWN) {
                alert(w.run, PublishFailCode.STORAGE_FAILED + ": latest.json unknown");
                return; // 留在 BUILDING，中断恢复时再核对
            }
        }
        if (!written(w.run, w.version, w.generation, now().plus(HOOK_RETRY_AFTER))) {
            log.warn("B2B 站点发布 {} 已更新 latest，但记录已被别处推进", w.run.id());
            return;
        }
        w.version++;
        hook(w);
    }

    /** latest.json 已切到这条记录的快照：之前在等的版本不会再上线；回滚到这一步就算数，清掉积压的待发布标记。 */
    private boolean written(RunRow run, int version, Long generation, LocalDateTime nextHookAt) {
        return Boolean.TRUE.equals(tx.execute(s -> {
            requests.lock();
            if (runs.markLatest(run.id(), version, nextHookAt, now()) == 0) {
                return false;
            }
            runs.supersedeWaiting(run.id(), PublishFailCode.SUPERSEDED.name(), now());
            if (run.trigger() == PublishTrigger.ROLLBACK && generation != null) {
                requests.clearDirty(generation);
            }
            return true;
        }));
    }

    /** 触发站点构建；失败的同一条记录稍后再试，共 {@value #HOOK_TRIES} 次（不从库里重建，回滚不会因此被撤销）。 */
    private void hook(Work w) {
        DeployTriggerResult result = rechecked(w)
                ? deploy.trigger(SiteDeployApi.VOYAGESEEK)
                : new DeployTriggerResult(false, "recheck-failed");
        int attempts = w.run.hookAttempts() + 1;
        PublishFailure failure = new PublishFailure(PublishFailCode.HOOK_FAILED, result.detail());
        boolean giveUp = !result.accepted() && attempts >= HOOK_TRIES;
        Integer n = tx.execute(s -> {
            requests.lock();
            LocalDateTime now = now();
            if (giveUp) {
                int rows = runs.fail(w.run.id(), w.version, w.generation, failure.reason(), now);
                if (rows > 0) {
                    siteBlocks.forceIfBlockedOnSite();
                }
                return rows;
            }
            if (!result.accepted()) {
                return runs.hookFailed(
                        w.run.id(), w.version, attempts, now.plus(HOOK_RETRY_AFTER.multipliedBy(attempts)), now);
            }
            int rows = runs.waitLive(w.run.id(), w.version, attempts, now);
            if (rows > 0 && w.generation != null) {
                requests.clearDirty(w.generation);
            }
            return rows;
        });
        if (n == null || n == 0) {
            log.warn("B2B 站点发布 {} 记录已被别处推进", w.run.id());
        } else if (giveUp) {
            alert(w.run, failure.reason());
        } else if (result.accepted()) {
            log.info("B2B 站点发布 {} 已发布，等待上线", w.run.id());
        }
    }

    /** 核对不了（数据库一时出错）就不触发构建，当作这一次没成，按钩子的次数与间隔再来。 */
    private boolean rechecked(Work w) {
        try {
            recheck(w);
            return true;
        } catch (DataAccessException | TransactionException e) {
            log.warn("B2B 站点发布 {} 切换后核对产品失败：{}", w.run.id(), e.getClass().getSimpleName());
            return false;
        }
    }

    /**
     * 切换之后、触发构建之前再核对一次产品（重试与恢复也先核对）：构建或核对之后才封禁、而封禁监听还查不到这条记录的，在这里补上强制发布。
     * 计数要比这条记录读到的大，收尾清标记才清不掉它；已经更大的不重复加。
     */
    private void recheck(Work w) {
        if (!siteBlocks.anyBlocked(runs.productsOfRun(w.run.id()))) {
            return;
        }
        tx.executeWithoutResult(s -> {
            RequestRow req = requests.lock();
            boolean newer = w.generation != null && req.generation() != w.generation;
            if (!req.forced() || !newer) {
                log.warn("B2B 站点发布 {} 里有刚封禁的产品，强制再发一次", w.run.id());
                publishRequests.markForced(ProductBlockListener.REASON);
            }
        });
    }

    private void fail(Work w, PublishFailure f) {
        Integer n = tx.execute(s -> {
            requests.lock();
            int rows = runs.fail(w.run.id(), w.version, w.generation, f.reason(), now());
            boolean switched =
                    runs.find(w.run.id()).map(r -> r.latestAt() != null).orElse(false);
            if (rows > 0 && switched) {
                siteBlocks.forceIfBlockedOnSite();
            }
            return rows;
        });
        if (n != null && n > 0) {
            alert(w.run, f.reason());
        }
    }

    /** 告警关键字，见 shop-alert-rules.yaml 与 docs/runbook/b2b-site.md#发布失败。 */
    static void alert(RunRow run, String reason) {
        log.error("B2B_SITE_PUBLISH_FAILED run={} trigger={} reason={}", run.id(), run.triggerType(), reason);
    }

    // ---------------------------------------------------------------- 辅助

    private record Latest(String catalogVersion, String contentSha256) {}

    /** 没有或内容坏了按没有处理（随后会被覆盖）。 */
    private Latest readLatest() {
        Optional<byte[]> bytes = site.get(LATEST);
        if (bytes.isEmpty()) {
            return null;
        }
        try {
            JsonNode n = SnapshotJson.parse(new String(bytes.get(), StandardCharsets.UTF_8));
            JsonNode v = n.get("catalogVersion");
            JsonNode h = n.get("contentSha256");
            return v != null && v.isString() && h != null && h.isString()
                    ? new Latest(v.asString(), h.asString())
                    : null;
        } catch (JacksonException e) {
            log.warn("B2B 站点 latest.json 不是 JSON，按没有处理");
            return null;
        }
    }

    private enum Switched {
        YES,
        NO,
        UNKNOWN
    }

    /** latest.json 现在指着这个快照没有；读不到为 UNKNOWN。 */
    private Switched switched(String snapshotVersion) {
        try {
            Latest l = readLatest();
            return l != null && l.catalogVersion().equals(snapshotVersion) ? Switched.YES : Switched.NO;
        } catch (SiteStorageException e) {
            log.warn("B2B 站点 latest.json 读取失败：{}", e.getMessage());
            return Switched.UNKNOWN;
        }
    }

    private static String snapshotKey(String version) {
        return "snapshots/" + version + ".json";
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }

    /** 一次发布进行中的状态。 */
    private final class Work {
        final RunRow run;
        final Runnable progress;
        int version;
        Long generation;
        LocalDateTime deadline;
        /** 主流程结束（含失败落库与告警）之后的收尾。 */
        Runnable after = () -> {};

        Work(RunRow run, Runnable progress) {
            this.run = run;
            this.progress = progress;
            this.version = run.version();
            this.generation = run.requestGeneration();
            this.deadline = run.buildingAt().plus(BUILD_LIMIT);
        }

        void checkDeadline() {
            progress.run();
            if (deadline.isBefore(now())) {
                throw new PublishFailure(PublishFailCode.BUILD_TIMEOUT, "");
            }
        }
    }

    /** 快照用到的图片：第一遍只取哈希与真实类型（不变的用缓存），校验通过后才上传（桶里已有的不再读）。 */
    private final class Media {

        private final Work work;
        private final Map<String, SiteMediaCache.Item> items = new LinkedHashMap<>();

        Media(Work work) {
            this.work = work;
        }

        String siteKey(String objectKey) {
            return items.computeIfAbsent(objectKey, k -> cache.get(k, this::inspect))
                    .siteKey();
        }

        void upload() {
            Map<String, String> bySiteKey = new LinkedHashMap<>();
            items.forEach((objectKey, i) -> bySiteKey.putIfAbsent(i.siteKey(), objectKey));
            bySiteKey.forEach((siteKey, objectKey) -> {
                work.checkDeadline();
                SiteMediaCache.Item i = items.get(objectKey);
                site.putIfAbsent(siteKey, i.type().contentType(), () -> reload(objectKey, i));
            });
        }

        private SiteMediaCache.Item inspect(String objectKey) {
            work.checkDeadline();
            byte[] bytes = load(objectKey);
            SiteImages.Type type = SiteImages.sniff(bytes)
                    .orElseThrow(() -> new PublishFailure(PublishFailCode.MEDIA_INVALID, objectKey, true));
            String sha256 = Hashes.sha256Hex(bytes);
            return new SiteMediaCache.Item(sha256, "media/" + sha256 + "." + type.ext(), type);
        }

        private byte[] reload(String objectKey, SiteMediaCache.Item i) {
            byte[] bytes = load(objectKey);
            if (!Hashes.sha256Hex(bytes).equals(i.sha256())) {
                cache.forget(objectKey);
                throw new PublishFailure(PublishFailCode.MEDIA_UNAVAILABLE, objectKey + " changed");
            }
            return bytes;
        }

        private byte[] load(String objectKey) {
            Optional<byte[]> bytes;
            try {
                bytes = source.get(objectKey, MAX_IMAGE_BYTES);
            } catch (RuntimeException e) {
                throw new PublishFailure(
                        PublishFailCode.MEDIA_UNAVAILABLE,
                        objectKey + " " + e.getClass().getSimpleName());
            }
            return bytes.orElseThrow(() -> new PublishFailure(PublishFailCode.MEDIA_UNAVAILABLE, objectKey, true));
        }
    }
}
