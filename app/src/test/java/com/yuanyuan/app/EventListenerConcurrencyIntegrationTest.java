package com.yuanyuan.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.yuanyuan.SharedContainers;
import com.yuanyuan.SharedMySql;
import com.yuanyuan.common.event.ListenerConcurrencyLimit;
import com.yuanyuan.common.event.ListenerExecutors;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.micrometer.core.instrument.MeterRegistry;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Duration;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.redis.autoconfigure.DataRedisConnectionDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.scheduling.annotation.Async;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.mysql.MySQLContainer;

/**
 * 事件监听器并发上限（变更 iteration-5 #454，#306 的修复）。连接池压到 4、等连接 250 毫秒。
 * 第一个用例对真实 @ApplicationModuleListener：跑在受限执行器上，提交事务不被阻塞，事件全部完成。
 * 第二个用例同一连接池参数直接比较有无上限，数字打印到日志。
 */
@SpringBootTest(
        properties = {
            "spring.flyway.enabled=true",
            "management.server.port=0",
            "spring.datasource.hikari.maximum-pool-size=4",
            "spring.datasource.hikari.connection-timeout=250"
        })
@ActiveProfiles({"web", "test"})
@Import(EventListenerConcurrencyIntegrationTest.Infra.class)
class EventListenerConcurrencyIntegrationTest {

    public record ProbeEvent(String id) {}

    /** 模拟监听器：事务里占一会儿连接。 */
    public static class ProbeListener {
        // 静态：Bean 是 CGLIB 代理，字段读不到
        static final Set<String> threadNames = ConcurrentHashMap.newKeySet();
        static final AtomicInteger running = new AtomicInteger();
        static final AtomicInteger peak = new AtomicInteger();
        static final AtomicInteger done = new AtomicInteger();
        final JdbcClient jdbc;

        ProbeListener(JdbcClient jdbc) {
            this.jdbc = jdbc;
        }

        @ApplicationModuleListener
        public void on(ProbeEvent e) {
            threadNames.add(Thread.currentThread().getName());
            peak.accumulateAndGet(running.incrementAndGet(), Math::max);
            try {
                jdbc.sql("SELECT SLEEP(0.05)").query(Long.class).single();
                done.incrementAndGet();
            } finally {
                running.decrementAndGet();
            }
        }
    }

    public record SlowProbeEvent(String id) {}

    /** 模拟慢监听器（同步调模型）：不开事务，走慢通道（变更 iteration-5 #817）。 */
    public static class SlowProbeListener {
        static final Set<String> threadNames = ConcurrentHashMap.newKeySet();
        static final AtomicInteger running = new AtomicInteger();
        static final AtomicInteger peak = new AtomicInteger();
        static final AtomicInteger done = new AtomicInteger();

        @Async(ListenerExecutors.SLOW)
        @ApplicationModuleListener(propagation = Propagation.NOT_SUPPORTED)
        public void on(SlowProbeEvent e) throws InterruptedException {
            threadNames.add(Thread.currentThread().getName());
            peak.accumulateAndGet(running.incrementAndGet(), Math::max);
            try {
                Thread.sleep(20);
                done.incrementAndGet();
            } finally {
                running.decrementAndGet();
            }
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Infra {
        @Bean
        @ServiceConnection
        MySQLContainer mysql() {
            return SharedMySql.database();
        }

        @Bean
        DataRedisConnectionDetails redis() {
            return SharedContainers.redis();
        }

        @Bean
        ProbeListener probeListener(JdbcClient jdbc) {
            return new ProbeListener(jdbc);
        }

        @Bean
        SlowProbeListener slowProbeListener() {
            return new SlowProbeListener();
        }
    }

    @Autowired
    ApplicationEventPublisher publisher;

    @Autowired
    TransactionTemplate tx;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    MeterRegistry meters;

    @Autowired
    MySQLContainer mysql;

    @Test
    void realListenersRunBoundedWithoutBlockingThePublisherAndAllComplete() {
        int events = 60;
        String marker = UUID.randomUUID().toString();
        long start = System.nanoTime();
        for (int i = 0; i < events; i++) {
            String id = marker + "-" + i;
            tx.executeWithoutResult(st -> publisher.publishEvent(new ProbeEvent(id)));
        }
        Duration publish = Duration.ofNanos(System.nanoTime() - start);
        await().atMost(Duration.ofSeconds(60)).until(() -> ProbeListener.done.get() >= events);
        assertThat(ProbeListener.threadNames).allMatch(n -> n.startsWith("event-listener-"));
        // 池 4，上限是池的一半
        assertThat(ProbeListener.peak.get()).isLessThanOrEqualTo(2);
        await().atMost(Duration.ofSeconds(30))
                .until(
                        () -> jdbc.sql("""
                                        SELECT COUNT(*) FROM EVENT_PUBLICATION
                                         WHERE completion_date IS NULL AND serialized_event LIKE ?""")
                                .param("%" + marker + "%")
                                .query(Long.class)
                                .single(),
                        n -> n == 0);
        assertThat(meters.get("shop.event.listener.active").gauge()).isNotNull();
        System.out.printf(
                "[listener-concurrency] real listeners: events=%d publish=%dms peak=%d%n",
                events, publish.toMillis(), ProbeListener.peak.get());
    }

    /** 慢监听器走自己的执行器与额度：线程名不同，并发不超过慢通道上限（缺省通道 2 的三分之一、至少 1），事件照常登记完成。 */
    @Test
    void slowListenersRunOnTheirOwnLaneAndStillComplete() {
        int events = 12;
        String marker = UUID.randomUUID().toString();
        for (int i = 0; i < events; i++) {
            String id = marker + "-" + i;
            tx.executeWithoutResult(st -> publisher.publishEvent(new SlowProbeEvent(id)));
        }
        await().atMost(Duration.ofSeconds(60)).until(() -> SlowProbeListener.done.get() >= events);
        assertThat(SlowProbeListener.threadNames).allMatch(n -> n.startsWith("slow-event-listener-"));
        assertThat(SlowProbeListener.peak.get()).isEqualTo(1);
        await().atMost(Duration.ofSeconds(30))
                .until(
                        () -> jdbc.sql("""
                                        SELECT COUNT(*) FROM EVENT_PUBLICATION
                                         WHERE completion_date IS NULL AND serialized_event LIKE ?""")
                                .param("%" + marker + "%")
                                .query(Long.class)
                                .single(),
                        n -> n == 0);
        assertThat(meters.get("shop.event.listener.slow.active").gauge()).isNotNull();
    }

    record Outcome(int ok, int timedOut, long elapsedMs) {}

    /** 100 个任务各占连接 50 毫秒，经与生产相同的执行器，池 4、等 250 毫秒。 */
    Outcome run(ListenerConcurrencyLimit limit) throws Exception {
        HikariConfig cfg = new HikariConfig();
        cfg.setJdbcUrl(mysql.getJdbcUrl());
        cfg.setUsername(mysql.getUsername());
        cfg.setPassword(mysql.getPassword());
        cfg.setMaximumPoolSize(4);
        cfg.setConnectionTimeout(250);
        try (HikariDataSource ds = new HikariDataSource(cfg)) {
            SimpleAsyncTaskExecutor executor = new SimpleAsyncTaskExecutor("probe-");
            executor.setVirtualThreads(true);
            if (limit != null) {
                executor.setTaskDecorator(limit);
            }
            int tasks = 100;
            CountDownLatch finished = new CountDownLatch(tasks);
            AtomicInteger ok = new AtomicInteger();
            AtomicInteger timedOut = new AtomicInteger();
            long start = System.nanoTime();
            for (int i = 0; i < tasks; i++) {
                executor.execute(() -> {
                    try (Connection c = ds.getConnection();
                            Statement s = c.createStatement()) {
                        s.execute("SELECT SLEEP(0.05)");
                        ok.incrementAndGet();
                    } catch (Exception e) {
                        timedOut.incrementAndGet();
                    } finally {
                        finished.countDown();
                    }
                });
            }
            assertThat(finished.await(120, TimeUnit.SECONDS)).isTrue();
            return new Outcome(
                    ok.get(),
                    timedOut.get(),
                    Duration.ofNanos(System.nanoTime() - start).toMillis());
        }
    }

    @Test
    void limitRemovesConnectionTimeoutsUnderARestrictedPool() throws Exception {
        Outcome unbounded = run(null);
        Outcome bounded = run(new ListenerConcurrencyLimit(2, null));
        System.out.printf(
                "[listener-concurrency] pool=4 wait=250ms tasks=100: unbounded ok=%d timeouts=%d %dms; limit=2 ok=%d timeouts=%d %dms%n",
                unbounded.ok(),
                unbounded.timedOut(),
                unbounded.elapsedMs(),
                bounded.ok(),
                bounded.timedOut(),
                bounded.elapsedMs());
        assertThat(unbounded.timedOut()).as("无上限时确实复现连接等待超时").isGreaterThan(0);
        assertThat(bounded.timedOut()).isZero();
        assertThat(bounded.ok()).isEqualTo(100);
    }

    /** 装配：Stripe、PayPal、EasyPost 的 Bean 都套了熔断，指标启动时注册。 */
    @Test
    void channelBreakersAreWiredAndExposeMetrics() {
        for (String channel : java.util.List.of("stripe", "paypal", "easypost")) {
            assertThat(meters.get("shop.channel.breaker.state")
                            .tag("channel", channel)
                            .gauge()
                            .value())
                    .isZero();
            assertThat(meters.get("shop.channel.breaker.rejected")
                            .tag("channel", channel)
                            .counter()
                            .count())
                    .isZero();
        }
    }

    @Test
    void limitDefaultsToHalfThePool() {
        assertThat(EventListenerExecutionConfiguration.limit(0, 20)).isEqualTo(10);
        assertThat(EventListenerExecutionConfiguration.limit(0, 2)).isEqualTo(2);
        assertThat(EventListenerExecutionConfiguration.limit(5, 20)).isEqualTo(5);
    }
}
