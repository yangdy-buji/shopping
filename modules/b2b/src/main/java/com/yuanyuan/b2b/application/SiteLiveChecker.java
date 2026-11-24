package com.yuanyuan.b2b.application;

import com.yuanyuan.b2b.api.PublishFailCode;
import com.yuanyuan.b2b.api.PublishRunStatus;
import com.yuanyuan.b2b.infrastructure.PublishRequestRepository;
import com.yuanyuan.b2b.infrastructure.PublishRunRepository;
import com.yuanyuan.b2b.infrastructure.PublishRunRepository.RunRow;
import com.yuanyuan.b2b.infrastructure.SiteBuildInfoClient;
import com.yuanyuan.channel.open.api.SiteDeployApi;
import com.yuanyuan.channel.open.api.SiteDeployApi.DeployTriggerResult;
import com.yuanyuan.product.api.ProductStatus;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.IntSupplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 上线确认：站点 build-info 的版本一致 → LIVE（包括到时限才上线的，只要 latest.json 还指着它）；等待超过时限先补触发一次构建并重新计时，
 * 再超时 FAILED（NOT_LIVE）并告警。改状态前先锁 b2b_publish_request 行，与发布收尾同一加锁顺序；外部调用在事务之外。
 */
@Component
class SiteLiveChecker {

    /** 记失败之后还留意它有没有上线的时间。 */
    static final Duration LATE_WATCH = Duration.ofHours(24);

    private static final Logger log = LoggerFactory.getLogger(SiteLiveChecker.class);

    private final PublishRunRepository runs;
    private final PublishRequestRepository requests;
    private final ListingProducts products;
    private final PublishRequests publishRequests;
    private final SiteBuildInfoClient buildInfo;
    private final SiteDeployApi deploy;
    private final PublishAvailability availability;
    private final B2bSettings settings;
    private final Clock clock;
    private final TransactionTemplate tx;

    SiteLiveChecker(
            PublishRunRepository runs,
            PublishRequestRepository requests,
            ListingProducts products,
            PublishRequests publishRequests,
            SiteBuildInfoClient buildInfo,
            SiteDeployApi deploy,
            PublishAvailability availability,
            B2bSettings settings,
            Clock clock,
            PlatformTransactionManager txManager) {
        this.runs = runs;
        this.requests = requests;
        this.products = products;
        this.publishRequests = publishRequests;
        this.buildInfo = buildInfo;
        this.deploy = deploy;
        this.availability = availability;
        this.settings = settings;
        this.clock = clock;
        this.tx = new TransactionTemplate(txManager);
        this.tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    void runOnce() {
        List<RunRow> candidates = new ArrayList<>(runs.waitingLive());
        runs.latestWritten().filter(this::maybeLate).ifPresent(candidates::add);
        if (candidates.isEmpty()) {
            return;
        }
        Optional<String> live = buildInfo.catalogVersion();
        for (RunRow r : candidates) {
            if (live.isPresent() && live.get().equals(r.snapshotVersion())) {
                if (update(() -> runs.live(r.id(), r.version(), now()))) {
                    log.info("B2B 站点发布 {} 快照 {} 已上线", r.id(), r.snapshotVersion());
                }
            } else if (r.statusEnum() == PublishRunStatus.WAITING_LIVE && expired(r)) {
                overdue(r);
            }
        }
    }

    /** latest.json 还指着它、但已记失败的：到时限才上线，或钩子报错其实触发了。 */
    private boolean maybeLate(RunRow r) {
        PublishFailCode code = SitePublishService.failCode(r.failReason());
        return r.statusEnum() == PublishRunStatus.FAILED
                && (code == PublishFailCode.NOT_LIVE || code == PublishFailCode.HOOK_FAILED)
                && r.latestAt().plus(LATE_WATCH).isAfter(now());
    }

    private boolean expired(RunRow r) {
        LocalDateTime since = r.waitingAt() == null ? r.updatedAt() : r.waitingAt();
        return since.plus(Duration.ofSeconds(settings.liveTimeoutSeconds())).isBefore(now());
    }

    private void overdue(RunRow r) {
        if (!r.rehooked() && availability.available()) {
            if (update(() -> runs.rehook(r.id(), r.version(), now()))) {
                DeployTriggerResult again = deploy.trigger(SiteDeployApi.VOYAGESEEK);
                log.warn("B2B 站点发布 {} 到时限未上线，补触发一次构建：{}", r.id(), again.detail());
            }
            return;
        }
        // 线上版本来自站点响应，不落库
        String reason = PublishFailCode.NOT_LIVE.name();
        if (update(() -> runs.notLive(r.id(), r.version(), reason, now()))) {
            SitePublisher.alert(r, reason);
            forceIfLiveHasBlocked();
        }
    }

    /**
     * 等待上线期间封禁的产品，强制发布可能因“内容与等待上线的那条相同”跳过并清了标记；那条最终没上线，站点仍是上一次的快照——
     * 里面有封禁产品就再强制一次（那条已记失败，这次不会再跳过）。
     */
    private void forceIfLiveHasBlocked() {
        List<Long> onSite = runs.latestLive()
                .map(r -> runs.productsOfSnapshot(r.snapshotVersion()))
                .orElse(List.of());
        boolean blocked = products.find(onSite).values().stream().anyMatch(p -> p.status() == ProductStatus.BLOCKED);
        if (blocked) {
            tx.executeWithoutResult(s -> publishRequests.markForced(ProductBlockListener.REASON));
        }
    }

    private boolean update(IntSupplier work) {
        return Boolean.TRUE.equals(tx.execute(s -> {
            requests.lock();
            return work.getAsInt() > 0;
        }));
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }
}
