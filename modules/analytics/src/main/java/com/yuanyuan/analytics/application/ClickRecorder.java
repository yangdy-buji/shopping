package com.yuanyuan.analytics.application;

import com.yuanyuan.analytics.domain.BotDetector;
import com.yuanyuan.analytics.infrastructure.AnalyticsRepository;
import com.yuanyuan.common.config.FeatureFlags;
import jakarta.annotation.PreDestroy;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 短链点击异步累加（引流页「短链服务成为单点」：点击记录异步写，失败也先跳转）。单线程、有界队列；队列满或写库失败只告警，不影响跳转。
 * 开关 {@code analytics.shortlink} 关闭时不计。按 UTC 整点 × 设备大类累加，机器人计入 bot_clicks。不保存 UA 与 IP。
 */
@Component
class ClickRecorder {

    static final String FLAG = "analytics.shortlink";
    private static final Logger log = LoggerFactory.getLogger(ClickRecorder.class);

    private final AnalyticsRepository repo;
    private final FeatureFlags flags;
    private final Clock clock;
    private final ThreadPoolExecutor executor;

    ClickRecorder(AnalyticsRepository repo, FeatureFlags flags, Clock clock) {
        this.repo = repo;
        this.flags = flags;
        this.clock = clock;
        this.executor = new ThreadPoolExecutor(
                1,
                1,
                0L,
                TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(10_000),
                r -> {
                    Thread t = new Thread(r, "analytics-click");
                    t.setDaemon(true);
                    return t;
                },
                (r, e) -> log.warn("short link click dropped: queue full"));
    }

    void submit(long shortLinkId, String userAgent, Instant at) {
        boolean bot = BotDetector.isBot(userAgent);
        String device = BotDetector.deviceClass(userAgent);
        Instant when = at == null ? clock.instant() : at;
        executor.execute(() -> write(shortLinkId, bot, device, when));
    }

    void write(long shortLinkId, boolean bot, String device, Instant at) {
        try {
            if (!flags.isOn(FLAG)) {
                return;
            }
            repo.addClick(
                    shortLinkId,
                    TouchpointService.utc(at.truncatedTo(ChronoUnit.HOURS)),
                    device,
                    bot ? 0 : 1,
                    bot ? 1 : 0,
                    TouchpointService.utc(clock.instant()));
        } catch (RuntimeException e) {
            log.warn("short link click not recorded: {}", e.getClass().getSimpleName());
        }
    }

    @PreDestroy
    void shutdown() throws InterruptedException {
        executor.shutdown();
        executor.awaitTermination(5, TimeUnit.SECONDS);
    }
}
