package com.yuanyuan.app.ops;

import com.yuanyuan.common.event.EventDeadLetterStore;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * 事件发布登记积压指标（“非功能与安全基线”§5：未完成事件数与最早未完成时间纳入看板，事件未处理超过 15 分钟 P2）：
 * {@code event_publication_incomplete}（未完成记录数）与 {@code event_publication_oldest_incomplete_age_seconds}
 * （最早未完成记录距今秒数，无积压为 0）。只在 worker 上报（事件补投在 worker），抓取时查询、10 秒内复用结果。
 * 查询失败时两个值都为 -1（告警规则把 -1 视为“取不到”）。
 *
 * <p>{@code event_publication_dead}（变更 iteration-5 #822）：待处理的死信条数（补投到上限被放弃、还没有手动重投的），同样 10 秒缓存、
 * 查询失败 -1；任何 > 0 即 P2（docs/runbook/alerting.md）。
 */
@Component
@Profile("worker")
class EventPublicationMetrics {

    private static final Logger log = LoggerFactory.getLogger(EventPublicationMetrics.class);
    static final Duration CACHE = Duration.ofSeconds(10);

    private final JdbcClient jdbc;
    private final Clock clock;
    private final EventDeadLetterStore deadLetters;
    private volatile Snapshot snapshot;
    private volatile DeadSnapshot deadSnapshot;

    record Snapshot(long count, long oldestAgeSeconds, Instant takenAt) {}

    record DeadSnapshot(long count, Instant takenAt) {}

    /** 不带死信指标（只有积压两项）。 */
    EventPublicationMetrics(JdbcClient jdbc, Clock clock, MeterRegistry registry) {
        this(jdbc, clock, registry, null);
    }

    @Autowired
    EventPublicationMetrics(JdbcClient jdbc, Clock clock, MeterRegistry registry, EventDeadLetterStore deadLetters) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.deadLetters = deadLetters;
        if (deadLetters != null) {
            Gauge.builder("event_publication_dead", this, m -> m.dead())
                    .description("Event publications given up after too many attempts and not yet requeued")
                    .register(registry);
        }
        Gauge.builder("event_publication_incomplete", this, m -> m.current().count())
                .description("Incomplete event publications")
                .register(registry);
        Gauge.builder(
                        "event_publication_oldest_incomplete_age_seconds",
                        this,
                        m -> m.current().oldestAgeSeconds())
                .description("Age of the oldest incomplete event publication, in seconds")
                .register(registry);
    }

    Snapshot current() {
        Instant now = clock.instant();
        Snapshot s = snapshot;
        if (s != null && Duration.between(s.takenAt(), now).compareTo(CACHE) < 0) {
            return s;
        }
        try {
            s = jdbc.sql("""
                            SELECT COUNT(*) AS n, MIN(publication_date) AS oldest
                            FROM EVENT_PUBLICATION
                            WHERE completion_date IS NULL""")
                    .query((rs, i) -> snapshot(rs.getLong("n"), rs.getObject("oldest", LocalDateTime.class), now))
                    .single();
        } catch (RuntimeException e) {
            log.warn("event publication metrics unavailable: {}", e.toString());
            s = new Snapshot(-1, -1, now);
        }
        snapshot = s;
        return s;
    }

    /** 待处理的死信条数；10 秒内复用，查询失败 -1。 */
    long dead() {
        Instant now = clock.instant();
        DeadSnapshot s = deadSnapshot;
        if (s != null && Duration.between(s.takenAt(), now).compareTo(CACHE) < 0) {
            return s.count();
        }
        try {
            s = new DeadSnapshot(deadLetters.countPending(), now);
        } catch (RuntimeException e) {
            log.warn("event dead letter metric unavailable: {}", e.toString());
            s = new DeadSnapshot(-1, now);
        }
        deadSnapshot = s;
        return s.count();
    }

    /** publication_date 为 UTC（连接时区固定 UTC）。 */
    static Snapshot snapshot(long count, LocalDateTime oldest, Instant now) {
        long age = oldest == null
                ? 0
                : Math.max(
                        0,
                        Duration.between(oldest.toInstant(ZoneOffset.UTC), now).toSeconds());
        return new Snapshot(count, age, now);
    }
}
