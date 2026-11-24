package com.yuanyuan.b2b.application;

import com.yuanyuan.b2b.api.PublishFailCode;
import com.yuanyuan.b2b.api.PublishRunStatus;
import com.yuanyuan.b2b.api.PublishTrigger;
import com.yuanyuan.b2b.domain.PublishFailure;
import com.yuanyuan.b2b.domain.SiteImages;
import com.yuanyuan.b2b.domain.SiteStorage;
import com.yuanyuan.b2b.domain.SiteStorageException;
import com.yuanyuan.b2b.domain.SnapshotModel;
import com.yuanyuan.b2b.infrastructure.ListingRepository;
import com.yuanyuan.b2b.infrastructure.ListingRepository.ProductRel;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * 执行发布（worker 每 30 秒一轮，ShedLock 保证单实例）：认领手动请求、回滚或到期的自动发布 → 构建并校验快照 → 上传媒体与快照 →
 * 最后更新 latest.json → 触发站点构建 → 等待上线。数据库只在短事务里用，对象存储与外部调用都在事务之外。
 *
 * <p>写 latest.json 之前先条件更新记录（{@code beforeLatest}）：记录已被判中断就放弃，不会用旧内容覆盖。构建时限 8 分钟，
 * 小于中断判定的 10 分钟，再小于任务锁的 15 分钟。
 */
@Component
class SitePublisher {

    static final String LATEST = "latest.json";
    static final Duration BUILD_LIMIT = Duration.ofMinutes(8);
    static final Duration STALE_AFTER = Duration.ofMinutes(10);
    /** 失败后同样内容的自动重试间隔。 */
    static final Duration RETRY_AFTER = Duration.ofMinutes(15);

    private static final long MAX_IMAGE_BYTES = 15L * 1024 * 1024;
    private static final String JSON_TYPE = "application/json";
    private static final Logger log = LoggerFactory.getLogger(SitePublisher.class);

    private final PublishRunRepository runs;
    private final PublishRequestRepository requests;
    private final ListingRepository listings;
    private final ListingProducts products;
    private final SnapshotReader reader;
    private final PublishAvailability availability;
    private final B2bSettings settings;
    private final SiteStorage site;
    private final ObjectStorage source;
    private final SiteDeployApi deploy;
    private final IdGenerator ids;
    private final Clock clock;
    private final TransactionTemplate tx;

    SitePublisher(
            PublishRunRepository runs,
            PublishRequestRepository requests,
            ListingRepository listings,
            ListingProducts products,
            SnapshotReader reader,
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
        this.listings = listings;
        this.products = products;
        this.reader = reader;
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
        recoverStale();
        RunRow run = claim();
        if (run == null) {
            return false;
        }
        Work work = new Work(run, progress);
        try {
            if (run.trigger() == PublishTrigger.ROLLBACK) {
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
        return true;
    }

    // ---------------------------------------------------------------- 认领

    private void recoverStale() {
        for (RunRow r : runs.staleBuilding(now().minus(STALE_AFTER))) {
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

    private RunRow claim() {
        boolean available = availability.available();
        return tx.execute(s -> {
            RequestRow req = requests.lock();
            LocalDateTime now = now();
            RunRow building = runs.building().orElse(null);
            if (building != null) {
                return building.buildingAt() == null ? startQueued(building, available, now) : null;
            }
            if (!available || !req.dirty() || !due(req, now) || backingOff(req, now)) {
                return null;
            }
            long id = ids.nextId();
            runs.insert(id, PublishTrigger.AUTO, null, null, null, null, now, now);
            return runs.find(id).orElseThrow();
        });
    }

    private RunRow startQueued(RunRow queued, boolean available, LocalDateTime now) {
        if (!available) {
            runs.fail(queued.id(), queued.version(), null, PublishFailCode.DISABLED.name(), now);
            log.info("B2B 站点发布 {} 排队期间发布被关闭，取消", queued.id());
            return null;
        }
        return runs.start(queued.id(), queued.version(), now) == 0
                ? null
                : runs.find(queued.id()).orElseThrow();
    }

    /** 最后一次修改后安静了一个去抖时间；一直有修改时，最早一次修改起两个去抖时间也发（下架等不能无限推迟）。 */
    private boolean due(RequestRow req, LocalDateTime now) {
        Duration d = Duration.ofSeconds(settings.debounceSeconds());
        return !req.updatedAt().plus(d).isAfter(now)
                || (req.dirtySince() != null
                        && !req.dirtySince().plus(d.multipliedBy(2)).isAfter(now));
    }

    /** 上一次失败后内容没再变：内容本身的问题等下一次修改，其余隔一段时间再试。 */
    private boolean backingOff(RequestRow req, LocalDateTime now) {
        RunRow last = runs.latest().orElse(null);
        if (last == null || last.statusEnum() != PublishRunStatus.FAILED) {
            return false;
        }
        PublishFailCode code = SitePublishService.failCode(last.failReason());
        if (code == null
                || !code.alerts()
                || (last.requestGeneration() != null && last.requestGeneration() != req.generation())) {
            return false;
        }
        return !code.retryable() || last.updatedAt().plus(RETRY_AFTER).isAfter(now);
    }

    // ---------------------------------------------------------------- 发布

    private void publish(Work w) {
        Latest before = readLatest();
        SnapshotSource data = reader.read();
        w.generation = data.generation();
        Media media = new Media(w);
        SnapshotBuilder.Built built = SnapshotBuilder.build(data, media::siteKey, clock.instant());
        String json = SnapshotJson.write(built.model());
        SnapshotValidator.requireValid(json);
        if (before != null && before.contentSha256().equals(built.contentSha256()) && published(before)) {
            skip(w, built.contentSha256());
            return;
        }
        media.upload();
        String version = built.model().catalogVersion();
        site.put(snapshotKey(version), JSON_TYPE, json.getBytes(StandardCharsets.UTF_8));
        goLive(w, version, built.contentSha256());
    }

    /** latest.json 指着的快照确实发出去了（等待上线或已上线）；发了但没成功的要能原样重发。 */
    private boolean published(Latest latest) {
        return runs.latestOfSnapshot(latest.catalogVersion())
                .map(r -> r.statusEnum() == PublishRunStatus.LIVE || r.statusEnum() == PublishRunStatus.WAITING_LIVE)
                .orElse(false);
    }

    private void skip(Work w, String sha256) {
        tx.executeWithoutResult(s -> {
            requests.lock();
            if (runs.finishBuilding(w.run.id(), w.version, PublishRunStatus.SKIPPED, sha256, now()) > 0) {
                requests.clearDirty(w.generation);
                log.info("B2B 站点发布 {} 内容没有变化，跳过", w.run.id());
            }
        });
    }

    // ---------------------------------------------------------------- 回滚

    private void rollback(Work w) {
        String target = w.run.snapshotVersion();
        w.generation = w.run.requestGeneration();
        byte[] bytes = site.get(snapshotKey(target))
                .orElseThrow(() -> new PublishFailure(PublishFailCode.SNAPSHOT_MISSING, target));
        String json = new String(bytes, StandardCharsets.UTF_8);
        SnapshotValidator.requireValid(json);
        JsonNode tree = SnapshotJson.parse(json);
        SnapshotModel model = SnapshotJson.model(tree);
        String sha256 = SnapshotJson.contentSha256(tree);
        if (!target.equals(model.catalogVersion()) || !target.endsWith("-" + sha256.substring(0, 8))) {
            throw new PublishFailure(PublishFailCode.INVALID_SNAPSHOT, "catalogVersion does not match the content");
        }
        requireNoBlockedProduct(model);
        goLive(w, target, sha256);
    }

    /** 旧快照里的商品如今有封禁（召回）的产品：不能借回滚重新上站。按 slug 找（首次发布后锁定）。 */
    private void requireNoBlockedProduct(SnapshotModel model) {
        List<Long> listingIds = listings.idsBySlugs(
                model.listings().stream().map(SnapshotModel.Listing::slug).toList());
        List<Long> productIds = listings.productRels(listingIds).stream()
                .map(ProductRel::productId)
                .toList();
        long blocked = products.find(productIds).values().stream()
                .filter(r -> r.status() == ProductStatus.BLOCKED)
                .count();
        if (blocked > 0) {
            throw new PublishFailure(PublishFailCode.ROLLBACK_BLOCKED_PRODUCT, blocked + " blocked product(s)");
        }
    }

    // ---------------------------------------------------------------- 上线

    /** 更新 latest.json → 触发站点构建 → 记状态。 */
    private void goLive(Work w, String snapshotVersion, String sha256) {
        w.checkDeadline();
        if (runs.beforeLatest(w.run.id(), w.version, snapshotVersion, sha256, w.generation, now()) == 0) {
            log.warn("B2B 站点发布 {} 已被判中断，放弃", w.run.id());
            return;
        }
        w.version++;
        ObjectNode latest = SnapshotJson.object();
        latest.put("catalogVersion", snapshotVersion);
        latest.put("key", site.fullKey(snapshotKey(snapshotVersion)));
        latest.put("contentSha256", sha256);
        site.put(LATEST, JSON_TYPE, SnapshotJson.writeNode(latest).getBytes(StandardCharsets.UTF_8));
        DeployTriggerResult hook = deploy.trigger(SiteDeployApi.VOYAGESEEK);
        PublishFailure failure =
                hook.accepted() ? null : new PublishFailure(PublishFailCode.HOOK_FAILED, hook.detail());
        Boolean recorded = tx.execute(s -> {
            requests.lock();
            int n = failure == null
                    ? runs.finishBuilding(w.run.id(), w.version, PublishRunStatus.WAITING_LIVE, sha256, now())
                    : runs.fail(w.run.id(), w.version, w.generation, failure.reason(), now());
            if (n == 0) {
                return false;
            }
            // latest 已经换了，之前在等的版本不会再上线
            runs.supersedeWaiting(w.run.id(), PublishFailCode.SUPERSEDED.name(), now());
            if (failure == null) {
                requests.clearDirty(w.generation);
            }
            return true;
        });
        if (!Boolean.TRUE.equals(recorded)) {
            log.warn("B2B 站点发布 {} 已更新 latest，但记录已被别处推进", w.run.id());
        } else if (failure != null) {
            alert(w.run, failure.reason());
        } else {
            log.info("B2B 站点发布 {} 快照 {} 已发布，等待上线", w.run.id(), snapshotVersion);
        }
    }

    private void fail(Work w, PublishFailure f) {
        Integer n = tx.execute(s -> {
            requests.lock();
            return runs.fail(w.run.id(), w.version, w.generation, f.reason(), now());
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

        Work(RunRow run, Runnable progress) {
            this.run = run;
            this.progress = progress;
            this.version = run.version();
            this.generation = run.requestGeneration();
        }

        void checkDeadline() {
            progress.run();
            if (run.buildingAt().plus(BUILD_LIMIT).isBefore(now())) {
                throw new PublishFailure(PublishFailCode.BUILD_TIMEOUT, "");
            }
        }
    }

    /** 快照用到的图片：第一遍读取只算哈希与真实类型，校验通过后才上传（已有的不再读）。 */
    private final class Media {

        private record Item(String objectKey, String sha256, String siteKey, SiteImages.Type type) {}

        private final Work work;
        private final Map<String, Item> items = new LinkedHashMap<>();

        Media(Work work) {
            this.work = work;
        }

        String siteKey(String objectKey) {
            return items.computeIfAbsent(objectKey, this::inspect).siteKey();
        }

        void upload() {
            Map<String, Item> bySiteKey = new LinkedHashMap<>();
            items.values().forEach(i -> bySiteKey.putIfAbsent(i.siteKey(), i));
            for (Item i : bySiteKey.values()) {
                work.checkDeadline();
                site.putIfAbsent(i.siteKey(), i.type().contentType(), () -> reload(i));
            }
        }

        private Item inspect(String objectKey) {
            work.checkDeadline();
            byte[] bytes = load(objectKey);
            SiteImages.Type type = SiteImages.sniff(bytes)
                    .orElseThrow(() -> new PublishFailure(PublishFailCode.MEDIA_INVALID, objectKey));
            String sha256 = Hashes.sha256Hex(bytes);
            return new Item(objectKey, sha256, "media/" + sha256 + "." + type.ext(), type);
        }

        private byte[] reload(Item i) {
            byte[] bytes = load(i.objectKey());
            if (!Hashes.sha256Hex(bytes).equals(i.sha256())) {
                throw new PublishFailure(PublishFailCode.MEDIA_UNAVAILABLE, i.objectKey() + " changed");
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
            return bytes.orElseThrow(() -> new PublishFailure(PublishFailCode.MEDIA_UNAVAILABLE, objectKey));
        }
    }
}
