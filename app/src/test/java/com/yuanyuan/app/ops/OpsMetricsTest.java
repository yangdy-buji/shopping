package com.yuanyuan.app.ops;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.Money;
import com.yuanyuan.common.job.JobHeartbeat;
import com.yuanyuan.events.payment.PayFailed;
import com.yuanyuan.events.payment.PaySucceeded;
import com.yuanyuan.events.payment.RefundFailed;
import com.yuanyuan.events.payment.RefundSucceeded;
import com.yuanyuan.events.trade.OrderClosed;
import com.yuanyuan.events.trade.OrderCreated;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.beans.factory.support.RootBeanDefinition;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.boot.health.contributor.ReactiveHealthIndicator;
import org.springframework.boot.health.registry.HealthContributorRegistry;
import org.springframework.boot.health.registry.ReactiveHealthContributorRegistry;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** 运维指标（迭代 4 切片 3）：心跳周期登记、事件积压、依赖健康、业务事件计数。 */
class OpsMetricsTest {

    /** 仪表以弱引用持有 DependencyHealthMetrics（生产中是 Bean）；测试里不保留引用时 GC 后读数为 NaN（偶发失败）。 */
    private final java.util.List<Object> retained = new java.util.ArrayList<>();

    static final Instant NOW = Instant.parse("2026-12-21T08:00:00Z");
    final SimpleMeterRegistry registry = new SimpleMeterRegistry();

    static class Jobs {
        @Scheduled(cron = "0 * * * * *")
        @SchedulerLock(name = "demo.minutely")
        public void minutely() {}

        @Scheduled(fixedRateString = "${demo.rate:PT1H}")
        @SchedulerLock(name = "demo.hourly")
        public void hourly() {}

        @Scheduled(fixedDelay = 10, timeUnit = java.util.concurrent.TimeUnit.MINUTES)
        @SchedulerLock(name = "demo.delay")
        public void delayed() {}

        @Scheduled(fixedDelayString = "30000")
        @SchedulerLock(name = "demo.delay-ms")
        public void delayedMillis() {}

        @Scheduled(cron = "0 * * * * *")
        public void unlocked() {}

        @SchedulerLock(name = "demo.unscheduled")
        public void unscheduled() {}

        @Scheduled(cron = "-")
        @SchedulerLock(name = "demo.disabled")
        public void disabled() {}
    }

    @Test
    void cronPeriodTakesLongestGap() {
        assertThat(JobScheduleMetrics.cronPeriod("0 * * * * *")).isEqualTo(Duration.ofMinutes(1));
        assertThat(JobScheduleMetrics.cronPeriod("30 * * * * *")).isEqualTo(Duration.ofMinutes(1));
        assertThat(JobScheduleMetrics.cronPeriod("0 7 * * * *")).isEqualTo(Duration.ofHours(1));
        assertThat(JobScheduleMetrics.cronPeriod("0 40 */6 * * *")).isEqualTo(Duration.ofHours(6));
        assertThat(JobScheduleMetrics.cronPeriod("0 17 3 * * *")).isEqualTo(Duration.ofDays(1));
        assertThat(JobScheduleMetrics.cronPeriod("0 0 9 * * MON-FRI")).isEqualTo(Duration.ofDays(3));
        // 只在 4–23 点跑：夜间 23:30 → 次日 04:30 是 5 小时（原来只取 8 次，得到 1 小时，每晚误报超期）
        assertThat(JobScheduleMetrics.cronPeriod("0 30 4-23 * * *")).isEqualTo(Duration.ofHours(5));
        assertThat(JobScheduleMetrics.cronPeriod("* * * * * *")).isEqualTo(Duration.ofSeconds(1));
    }

    @Test
    void registersLockedScheduledMethodsOnly() {
        DefaultListableBeanFactory beans = new DefaultListableBeanFactory();
        beans.registerBeanDefinition("jobs", new RootBeanDefinition(Jobs.class));
        beans.registerBeanDefinition("other", new RootBeanDefinition(String.class));
        MockEnvironment env = new MockEnvironment();
        JobHeartbeat heartbeat = new JobHeartbeat(registry);
        new JobScheduleMetrics(beans, env, heartbeat).register();

        assertThat(heartbeat.expectedJobs()).isEqualTo(4);
        assertThat(period("demo.minutely")).isEqualTo(60);
        assertThat(period("demo.hourly")).isEqualTo(3600);
        assertThat(period("demo.delay")).isEqualTo(600);
        assertThat(period("demo.delay-ms")).isEqualTo(30);
        assertThat(registry.find(JobHeartbeat.PERIOD_METRIC)
                        .tag("job", "demo.unscheduled")
                        .gauge())
                .isNull();
    }

    private double period(String job) {
        return registry.get(JobHeartbeat.PERIOD_METRIC).tag("job", job).gauge().value();
    }

    @Test
    void eventBacklogIsQueriedAndCached() {
        JdbcClient jdbc = mock(JdbcClient.class, RETURNS_DEEP_STUBS);
        AtomicReference<Instant> now = new AtomicReference<>(NOW);
        Clock clock = new Clock() {
            @Override
            public java.time.ZoneId getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(java.time.ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return now.get();
            }
        };
        when(jdbc.sql(anyString()).query(any(RowMapper.class)).single())
                .thenReturn(EventPublicationMetrics.snapshot(3, LocalDateTime.of(2026, 12, 21, 7, 58), NOW));
        new EventPublicationMetrics(jdbc, clock, registry);

        assertThat(registry.get("event_publication_incomplete").gauge().value()).isEqualTo(3);
        assertThat(registry.get("event_publication_oldest_incomplete_age_seconds")
                        .gauge()
                        .value())
                .isEqualTo(120);
        when(jdbc.sql(anyString()).query(any(RowMapper.class)).single())
                .thenThrow(new IllegalStateException("db down"));
        // 缓存期内复用上一次结果
        assertThat(registry.get("event_publication_incomplete").gauge().value()).isEqualTo(3);
        now.set(NOW.plusSeconds(11));
        assertThat(registry.get("event_publication_incomplete").gauge().value()).isEqualTo(-1);
    }

    @Test
    void snapshotWithoutBacklogHasZeroAge() {
        assertThat(EventPublicationMetrics.snapshot(0, null, NOW).oldestAgeSeconds())
                .isZero();
        assertThat(EventPublicationMetrics.snapshot(1, LocalDateTime.of(2026, 12, 21, 9, 0), NOW)
                        .oldestAgeSeconds())
                .isZero();
    }

    @Test
    void dependencyHealthMapsStatus() {
        HealthContributorRegistry contributors = mock(HealthContributorRegistry.class);
        HealthIndicator db = () -> Health.up().build();
        HealthIndicator redis = () -> Health.down().build();
        when(contributors.getContributor("db")).thenReturn(db);
        when(contributors.getContributor("redis")).thenReturn(redis);
        when(contributors.getContributor("opensearch")).thenReturn(null);
        retained.add(
                new DependencyHealthMetrics(contributors, reactive(null), Clock.fixed(NOW, ZoneOffset.UTC), registry));

        assertThat(registry.get("shop_dependency_up")
                        .tag("component", "db")
                        .gauge()
                        .value())
                .isEqualTo(1);
        assertThat(registry.get("shop_dependency_up")
                        .tag("component", "redis")
                        .gauge()
                        .value())
                .isZero();
        assertThat(registry.get("shop_dependency_up")
                        .tag("component", "opensearch")
                        .gauge()
                        .value())
                .isEqualTo(-1);
        // 缓存期内不重复检查
        registry.get("shop_dependency_up").tag("component", "db").gauge().value();
        verify(contributors, times(1)).getContributor("db");
    }

    @Test
    void reactiveRedisIndicatorIsAdapted() {
        HealthContributorRegistry contributors = mock(HealthContributorRegistry.class);
        ReactiveHealthContributorRegistry reactiveRegistry = mock(ReactiveHealthContributorRegistry.class);
        ReactiveHealthIndicator redis =
                () -> reactor.core.publisher.Mono.just(Health.up().build());
        when(reactiveRegistry.getContributor("redis")).thenReturn(redis);
        retained.add(new DependencyHealthMetrics(
                contributors, reactive(reactiveRegistry), Clock.fixed(NOW, ZoneOffset.UTC), registry));
        assertThat(registry.get("shop_dependency_up")
                        .tag("component", "redis")
                        .gauge()
                        .value())
                .isEqualTo(1);
        assertThat(registry.get("shop_dependency_up")
                        .tag("component", "db")
                        .gauge()
                        .value())
                .isEqualTo(-1);
    }

    @SuppressWarnings("unchecked")
    private static ObjectProvider<ReactiveHealthContributorRegistry> reactive(ReactiveHealthContributorRegistry r) {
        ObjectProvider<ReactiveHealthContributorRegistry> p = mock(ObjectProvider.class);
        when(p.getIfAvailable()).thenReturn(r);
        return p;
    }

    @Test
    void dependencyHealthCheckFailureIsDown() {
        HealthContributorRegistry contributors = mock(HealthContributorRegistry.class);
        HealthIndicator broken = () -> {
            throw new IllegalStateException("boom");
        };
        when(contributors.getContributor(anyString())).thenReturn(broken);
        retained.add(
                new DependencyHealthMetrics(contributors, reactive(null), Clock.fixed(NOW, ZoneOffset.UTC), registry));
        assertThat(registry.get("shop_dependency_up")
                        .tag("component", "db")
                        .gauge()
                        .value())
                .isZero();
    }

    @Test
    void businessEventsAreCounted() {
        BusinessEventMetrics m = new BusinessEventMetrics(registry);
        m.on(new OrderCreated(
                "e1",
                "P1",
                NOW,
                1L,
                "WEB",
                List.of(),
                List.of("O1"),
                List.of(),
                List.of(),
                Money.usd("12.50"),
                NOW,
                Map.of(),
                Map.of(),
                false,
                "self.vsmall.2c"));
        m.on(new OrderClosed("e0", "P0", NOW, "P0", 1L, 1L, "PAY_TIMEOUT", false, List.of(), "self.vsmall.2c"));
        m.on(new PaySucceeded(
                "e2",
                "P1",
                NOW,
                "PAY1",
                "P1",
                "ORDER",
                "BUYER",
                "T1",
                Money.usd("12.50"),
                "stripe",
                "CARD",
                "ch",
                "visa",
                "4242",
                null,
                NOW,
                "self.vsmall.2c"));
        m.on(new PayFailed(
                "e3", "P1", NOW, "PAY1", "P1", "ORDER", "T2", "CARD_DECLINED", false, 1, 0L, "self.vsmall.2c"));
        m.on(new PayFailed(
                "e4", "P1", NOW, "PAY1", "P1", "ORDER", "T3", "CHANNEL_ERROR", false, 2, 0L, "self.vsmall.2c"));
        m.on(new PayFailed("e5", "P1", NOW, "PAY1", "P1", "ORDER", "T4", null, false, 3, 0L, "self.vsmall.2c"));
        m.on(new RefundSucceeded(
                "e6",
                "R1",
                NOW,
                "R1",
                "AFTERSALE",
                "PAY1",
                "P1",
                "T1",
                Money.usd("1.00"),
                "ORIGINAL",
                NOW,
                "self.vsmall.2c"));
        m.on(new RefundFailed(
                "e7", "R2", NOW, "R2", "AFTERSALE", "PAY1", "P1", Money.usd("1.00"), "x", true, "self.vsmall.2c"));

        assertThat(registry.get("shop_orders_created").counter().count()).isEqualTo(1);
        assertThat(registry.get("shop_orders_created_amount").counter().count()).isEqualTo(12.5);
        assertThat(registry.get("shop_orders_closed").counter().count()).isEqualTo(1);
        assertThat(registry.get("shop_payments")
                        .tag("outcome", "succeeded")
                        .counter()
                        .count())
                .isEqualTo(1);
        assertThat(registry.get("shop_payments")
                        .tag("class", "business")
                        .counter()
                        .count())
                .isEqualTo(1);
        assertThat(registry.get("shop_payments").tag("class", "technical").counters())
                .hasSize(2);
        assertThat(registry.get("shop_refunds")
                        .tag("outcome", "failed")
                        .tag("permanent", "true")
                        .counter()
                        .count())
                .isEqualTo(1);
        assertThat(registry.get("shop_refunds")
                        .tag("outcome", "succeeded")
                        .counter()
                        .count())
                .isEqualTo(1);
        // 拒付（变更 iteration-4 #131）
        m.on(new com.yuanyuan.events.payment.DisputeOpened(
                "e8",
                "DP1",
                NOW,
                "DP1",
                "PAY1",
                "P1",
                "T1",
                Money.usd("12.50"),
                "fraudulent",
                null,
                null,
                "self.vsmall.2c"));
        m.on(new com.yuanyuan.events.payment.DisputeOpened(
                "e9",
                "DP2",
                NOW,
                "DP2",
                "PAY1",
                "P1",
                "T1",
                Money.usd("12.50"),
                "something_new",
                null,
                null,
                "self.vsmall.2c"));
        m.on(new com.yuanyuan.events.payment.DisputeClosed(
                "e10", "DP1", NOW, "DP1", "PAY1", "P1", "T1", "LOST", Money.usd("12.50"), "self.vsmall.2c"));
        m.on(new com.yuanyuan.events.payment.DisputeClosed(
                "e11", "DP2", NOW, "DP2", "PAY1", "P1", "T1", null, Money.usd("12.50"), "self.vsmall.2c"));
        m.on(new com.yuanyuan.events.payment.EarlyFraudWarningReceived(
                "e12", "W1", NOW, "PAY1", "P1", "T1", "W1", "made_with_stolen_card", null, "self.vsmall.2c"));
        assertThat(registry.get("shop_disputes_opened")
                        .tag("reason", "fraudulent")
                        .counter()
                        .count())
                .isEqualTo(1);
        assertThat(registry.get("shop_disputes_opened")
                        .tag("reason", "other")
                        .counter()
                        .count())
                .isEqualTo(1);
        assertThat(registry.get("shop_disputes_closed")
                        .tag("outcome", "LOST")
                        .counter()
                        .count())
                .isEqualTo(1);
        assertThat(registry.get("shop_disputes_closed")
                        .tag("outcome", "OTHER")
                        .counter()
                        .count())
                .isEqualTo(1);
        assertThat(registry.get("shop_early_fraud_warnings").counter().count()).isEqualTo(1);
    }

    @Test
    void countsOnlyAfterCommit() {
        TransactionSynchronizationManager.initSynchronization();
        try {
            BusinessEventMetrics m = new BusinessEventMetrics(registry);
            m.on(new PayFailed(
                    "e3", "P1", NOW, "PAY1", "P1", "ORDER", "T2", "RISK_BLOCKED", false, 1, 0L, "self.vsmall.2c"));
            assertThat(registry.find("shop_payments").counters()).isEmpty();
            TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
            assertThat(registry.get("shop_payments")
                            .tag("reason", "RISK_BLOCKED")
                            .counter()
                            .count())
                    .isEqualTo(1);
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }
}
