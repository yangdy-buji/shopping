package com.yuanyuan.growth.application;

import com.yuanyuan.growth.domain.PublishPolicy;
import com.yuanyuan.growth.infrastructure.GrowthRepository;
import com.yuanyuan.growth.infrastructure.PublishRepository;
import com.yuanyuan.growth.infrastructure.PublishRepository.Task;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.publish.ExternalPostRef;
import com.yuanyuan.spi.publish.Platform;
import com.yuanyuan.spi.publish.PostMetrics;
import com.yuanyuan.spi.publish.PublishCapability;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 帖子指标（平台 SPI 计划 G3 步骤 7）：对 30 天内发出的变体，经发出它的提供方的指标端口取累计曝光、互动、外链点击、保存，按洛杉矶业务日写
 * {@code grw_post_metrics}（同日重拉覆盖）。没有 METRICS 能力的提供方跳过；单条失败不影响其他。
 */
@Service
public class MetricsPuller {

    private static final Logger log = LoggerFactory.getLogger(MetricsPuller.class);
    static final Duration WINDOW = Duration.ofDays(30);
    static final int LIMIT = 500;

    private final PublishRepository repo;
    private final GrowthRepository growth;
    private final PublishProviders providers;
    private final Clock clock;

    MetricsPuller(PublishRepository repo, GrowthRepository growth, PublishProviders providers, Clock clock) {
        this.repo = repo;
        this.growth = growth;
        this.providers = providers;
        this.clock = clock;
    }

    /** @return 写入的行数 */
    public int run() {
        LocalDateTime now = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
        LocalDate date = PublishPolicy.businessDate(clock.instant());
        int n = 0;
        for (Task t : repo.publishedSince(now.minus(WINDOW), LIMIT)) {
            boolean hasMetrics = providers
                    .profile(t.providerCode())
                    .map(p -> p.has(PublishCapability.METRICS))
                    .orElse(false);
            if (!hasMetrics) {
                continue;
            }
            String platform = growth.variantsByIds(List.of(t.variantId())).stream()
                    .findFirst()
                    .map(GrowthRepository.VariantRow::platform)
                    .orElse(null);
            if (platform == null) {
                continue;
            }
            ExternalPostRef ref = new ExternalPostRef(t.externalPostId(), Platform.valueOf(platform));
            try {
                Optional<PostMetrics> m = providers.call(
                        t.providerCode(), (p, ctx) -> p.metrics().flatMap(port -> port.metrics(ctx, ref)));
                if (m.isPresent()) {
                    PostMetrics x = m.get();
                    repo.upsertMetrics(
                            t.variantId(),
                            date,
                            t.providerCode(),
                            x.impressions(),
                            x.engagements(),
                            x.clicks(),
                            x.saves(),
                            now);
                    n++;
                }
            } catch (SpiException e) {
                log.info("变体 {} 的指标拉取失败（{}），明天再拉", t.variantId(), e.kind());
            }
        }
        return n;
    }
}
