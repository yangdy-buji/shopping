package com.yuanyuan.b2b.application;

import com.yuanyuan.b2b.api.PublishFailCode;
import com.yuanyuan.b2b.infrastructure.PublishRunRepository;
import com.yuanyuan.b2b.infrastructure.PublishRunRepository.RunRow;
import com.yuanyuan.b2b.infrastructure.SiteBuildInfoClient;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** 等待上线的发布：站点 build-info 的版本一致 → LIVE；构建开始后超过时限仍不一致 → FAILED（NOT_LIVE）并告警。 */
@Component
class SiteLiveChecker {

    private static final Logger log = LoggerFactory.getLogger(SiteLiveChecker.class);

    private final PublishRunRepository runs;
    private final SiteBuildInfoClient buildInfo;
    private final B2bSettings settings;
    private final Clock clock;

    SiteLiveChecker(PublishRunRepository runs, SiteBuildInfoClient buildInfo, B2bSettings settings, Clock clock) {
        this.runs = runs;
        this.buildInfo = buildInfo;
        this.settings = settings;
        this.clock = clock;
    }

    void runOnce() {
        List<RunRow> waiting = runs.waitingLive();
        if (waiting.isEmpty()) {
            return;
        }
        Optional<String> live = buildInfo.catalogVersion();
        Duration limit = Duration.ofSeconds(settings.liveTimeoutSeconds());
        for (RunRow r : waiting) {
            LocalDateTime now = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
            if (live.isPresent() && live.get().equals(r.snapshotVersion())) {
                if (runs.live(r.id(), r.version(), now) > 0) {
                    log.info("B2B 站点发布 {} 快照 {} 已上线", r.id(), r.snapshotVersion());
                }
            } else if (r.buildingAt() != null && r.buildingAt().plus(limit).isBefore(now)) {
                // 线上版本来自站点响应，不落库
                String reason = PublishFailCode.NOT_LIVE.name();
                if (runs.notLive(r.id(), r.version(), reason, now) > 0) {
                    SitePublisher.alert(r, reason);
                }
            }
        }
    }
}
