package com.yuanyuan.b2b.application;

import com.yuanyuan.b2b.api.PublishFailCode;
import com.yuanyuan.b2b.api.PublishRunStatus;
import com.yuanyuan.b2b.infrastructure.PublishRequestRepository;
import com.yuanyuan.b2b.infrastructure.PublishRunRepository;
import com.yuanyuan.b2b.infrastructure.PublishRunRepository.RunRow;
import com.yuanyuan.b2b.infrastructure.SiteBuildInfoClient;
import com.yuanyuan.channel.open.api.SiteDeployApi;
import com.yuanyuan.channel.open.api.SiteDeployApi.DeployTriggerResult;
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

    /** 漂移核对的间隔；刚结束的发布也隔这么久再看（站点边缘可能短暂返回旧文件）。 */
    static final Duration DRIFT_EVERY = Duration.ofMinutes(10);

    private static final Logger log = LoggerFactory.getLogger(SiteLiveChecker.class);

    private final PublishRunRepository runs;
    private final PublishRequestRepository requests;
    private final SiteBlockGuard siteBlocks;
    private final SiteBuildInfoClient buildInfo;
    private final SiteDeployApi deploy;
    private final PublishAvailability availability;
    private final B2bSettings settings;
    private final Clock clock;
    private final TransactionTemplate tx;

    /** 上次漂移核对的时间；已告警的那次漂移（应为|实为），恢复一致清空。都在进程内，重启后同一次漂移会再告警一次。 */
    LocalDateTime driftCheckedAt;

    String driftAlerted;

    SiteLiveChecker(
            PublishRunRepository runs,
            PublishRequestRepository requests,
            SiteBlockGuard siteBlocks,
            SiteBuildInfoClient buildInfo,
            SiteDeployApi deploy,
            PublishAvailability availability,
            B2bSettings settings,
            Clock clock,
            PlatformTransactionManager txManager) {
        this.runs = runs;
        this.requests = requests;
        this.siteBlocks = siteBlocks;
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
        boolean driftDue = driftDue();
        if (candidates.isEmpty() && !driftDue) {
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
        if (driftDue) {
            driftCheckedAt = now();
            live.ifPresent(this::drift);
        }
    }

    /** 每 10 分钟一次；发布关着、从没发布过、有进行中或刚结束的发布都不核对。 */
    private boolean driftDue() {
        return (driftCheckedAt == null || !driftCheckedAt.plus(DRIFT_EVERY).isAfter(now()))
                && availability.available()
                && expected().isPresent();
    }

    /** 没有进行中的发布时，站点应该是的那条。 */
    private Optional<RunRow> expected() {
        return runs.latestWritten()
                .filter(r -> !r.updatedAt().plus(DRIFT_EVERY).isAfter(now()))
                .filter(r -> runs.current().isEmpty());
    }

    /** 站点不是 latest.json 指着的快照（控制台回退、前缀配错、旧构建晚完成、额度用完）：告警一次，不改任何状态。 */
    private void drift(String live) {
        // 读站点期间可能开始了新的发布：按此刻的再看
        RunRow r = expected().orElse(null);
        if (r == null) {
            return;
        }
        if (live.equals(r.snapshotVersion())) {
            driftAlerted = null;
            return;
        }
        String key = r.snapshotVersion() + "|" + live;
        if (!key.equals(driftAlerted)) {
            driftAlerted = key;
            log.error("B2B_SITE_DRIFT expected={} live={} run={}", r.snapshotVersion(), printable(live), r.id());
        }
    }

    /** 线上版本来自站点响应：只留版本号会有的字符与长度再进日志。 */
    private static String printable(String version) {
        String s = version.replaceAll("[^A-Za-z0-9-]", "?");
        return s.length() > 40 ? s.substring(0, 40) : s;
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
        // 等待上线期间封禁的产品，强制发布可能因“内容与等待上线的这条相同”跳过、或被回滚清了标记：这条没上线，站点还是旧快照
        if (update(() -> {
            int n = runs.notLive(r.id(), r.version(), reason, now());
            if (n > 0) {
                siteBlocks.forceIfBlockedOnSite();
            }
            return n;
        })) {
            SitePublisher.alert(r, reason);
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
