package com.yuanyuan.agent.application;

import com.yuanyuan.agent.infrastructure.AssetRepository;
import com.yuanyuan.agent.infrastructure.AssetRepository.AssetRow;
import com.yuanyuan.agent.infrastructure.AssetRepository.RehostRow;
import com.yuanyuan.product.api.ImageIngestApi;
import com.yuanyuan.product.api.ImageIngestApi.IngestResult;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 素材外部图片转存（平台 SPI 计划 G1b，platform-spi #733–#735）：消化 agt_asset_rehost 中到期的 PENDING 行。
 *
 * <ol>
 *   <li>认领：条件更新 version，把 next_at 推后 {@link #LEASE}（进程中断后到点由下一轮重来）；
 *   <li>事务外调 product {@link ImageIngestApi#ingest}（SSRF 防护、15 MB、类型限制不放松），对象 key {@code assets/<sha256>.<ext>}；
 *   <li>回写（一个事务）：成功回填 s3_key、sha256、宽高（不动 agt_asset.version），内容与更早的素材相同则记 duplicate_of；
 *       不可重试的失败（内网地址、不是图片、超限、4xx）直接 FAILED；临时故障按 {@link #BACKOFF} 退避，共 {@link #MAX_ATTEMPTS} 次后 FAILED。
 * </ol>
 *
 * 开关 {@code agent.assets} 关闭时整轮跳过（登记照样入队，打开后补做）。日志只记素材 id 与原因码，不打印地址。
 */
@Service
class AssetRehostService {

    private static final Logger log = LoggerFactory.getLogger(AssetRehostService.class);

    static final String KEY_PREFIX = "assets/";
    static final Duration LEASE = Duration.ofMinutes(5);
    /** 第 n 次临时失败后的等待（n 从 1 起）；用完即 FAILED。 */
    static final List<Duration> BACKOFF = List.of(
            Duration.ofMinutes(1),
            Duration.ofMinutes(5),
            Duration.ofMinutes(30),
            Duration.ofHours(2),
            Duration.ofHours(6));

    static final int MAX_ATTEMPTS = BACKOFF.size() + 1;

    private final AssetRepository repo;
    private final AssetSettings settings;
    private final ImageIngestApi ingest;
    private final TransactionTemplate tx;
    private final Clock clock;

    AssetRehostService(
            AssetRepository repo, AssetSettings settings, ImageIngestApi ingest, TransactionTemplate tx, Clock clock) {
        this.repo = repo;
        this.settings = settings;
        this.ingest = ingest;
        this.tx = tx;
        this.clock = clock;
    }

    /** 处理一轮到期行，返回处理（认领到）的行数；开关关闭返回 0。 */
    int runDue(int limit) {
        if (!settings.assetsEnabled()) {
            return 0;
        }
        int handled = 0;
        for (RehostRow due : repo.dueRehosts(now(), limit)) {
            Optional<Integer> claimed = repo.claimRehost(due, now().plus(LEASE), now());
            if (claimed.isEmpty()) {
                continue;
            }
            handled++;
            process(due, claimed.get());
        }
        return handled;
    }

    private void process(RehostRow due, int version) {
        Optional<AssetRow> asset = repo.find(due.assetId());
        if (asset.isEmpty() || !AssetService.needsRehost(asset.get())) {
            repo.skipRehost(due.assetId(), version, now());
            return;
        }
        IngestResult r;
        try {
            r = ingest.ingest(asset.get().sourceUrl(), KEY_PREFIX);
        } catch (RuntimeException e) {
            log.warn(
                    "asset rehost error asset={} error={}",
                    due.assetId(),
                    e.getClass().getSimpleName());
            r = IngestResult.failed(
                    ImageIngestApi.Failure.FETCH_ERROR, e.getClass().getSimpleName());
        }
        IngestResult result = r;
        tx.executeWithoutResult(s -> apply(due, version, asset.get(), result));
    }

    private void apply(RehostRow due, int version, AssetRow asset, IngestResult r) {
        LocalDateTime now = now();
        int attempts = due.attempts() + 1;
        if (r.ok()) {
            Long duplicateOf = repo.findCanonicalBySha(r.sha256(), asset.id())
                    .filter(c -> c.id() != asset.id())
                    .map(AssetRow::id)
                    .orElse(null);
            repo.completeRehost(
                    asset.id(), version, r.objectKey(), r.sha256(), r.width(), r.height(), duplicateOf, now);
            return;
        }
        String failure = r.failure() == null ? "UNKNOWN" : r.failure().name();
        boolean retry = r.outcome() == ImageIngestApi.Outcome.FAILED && attempts < MAX_ATTEMPTS;
        if (retry) {
            repo.failRehost(asset.id(), version, "PENDING", now.plus(BACKOFF.get(attempts - 1)), failure, now);
            log.info("asset rehost will retry asset={} attempt={} failure={}", asset.id(), attempts, failure);
        } else {
            repo.failRehost(asset.id(), version, "FAILED", now, failure, now);
            log.warn("asset rehost gave up asset={} attempts={} failure={}", asset.id(), attempts, failure);
        }
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }
}
