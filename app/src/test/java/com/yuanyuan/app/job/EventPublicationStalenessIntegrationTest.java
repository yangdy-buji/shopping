package com.yuanyuan.app.job;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.yuanyuan.SharedContainers;
import com.yuanyuan.SharedMySql;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.AutowireCapableBeanFactory;
import org.springframework.boot.data.redis.autoconfigure.DataRedisConnectionDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.modulith.events.config.StalenessProperties;
import org.springframework.modulith.events.core.EventPublicationRegistry;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.mysql.MySQLContainer;

/**
 * 进程退出后留下的事件登记能被补投（review 2026-12-21 S4，MySQL + Redis）。
 *
 * <p>Spring Modulith 2.1 的补投（{@code IncompleteEventPublications#resubmitIncompletePublications(ResubmissionOptions)}）只取
 * FAILED 或状态为空的登记；web 进程在监听器开跑前（PUBLISHED，排在执行器 / 并发上限后面）或 worker 补投后开跑前（RESUBMITTED）退出，
 * 登记会一直停在该状态。按 {@code spring.modulith.events.staleness.published / resubmitted} 把过期的标成 FAILED，
 * worker 每分钟的补投任务就能接上。这里用应用实际配置的 {@link StalenessProperties}：模拟登记停在 PUBLISHED / RESUBMITTED 20 分钟，
 * 跑一次过期检查与补投，监听器再执行一次、登记完成。
 */
@SpringBootTest(properties = {"spring.flyway.enabled=true", "management.server.port=0"})
@ActiveProfiles({"web", "test"})
@Import(EventPublicationStalenessIntegrationTest.Infra.class)
class EventPublicationStalenessIntegrationTest {

    public record StaleProbeEvent(String id) {}

    public static class StaleProbeListener {
        // 静态：Bean 是代理，字段读不到
        static final ConcurrentMap<String, AtomicInteger> calls = new ConcurrentHashMap<>();

        @ApplicationModuleListener
        public void on(StaleProbeEvent e) {
            calls.computeIfAbsent(e.id(), k -> new AtomicInteger()).incrementAndGet();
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
        StaleProbeListener staleProbeListener() {
            return new StaleProbeListener();
        }
    }

    @Autowired
    ApplicationEventPublisher publisher;

    @Autowired
    TransactionTemplate tx;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    EventPublicationRegistry registry;

    @Autowired
    StalenessProperties staleness;

    @Autowired
    AutowireCapableBeanFactory beans;

    @Test
    void publicationLeftPublishedByDeadProcessIsResubmitted() {
        assertRecovered("PUBLISHED");
    }

    @Test
    void publicationLeftResubmittedByDeadWorkerIsResubmittedAgain() {
        assertRecovered("RESUBMITTED");
    }

    /**
     * 慢通道的外部模型调用（约 240 秒）加上排在并发上限后的时间可能超过 5 分钟：还在跑的 PROCESSING 不能被过期检查标成 FAILED
     * 再补投一次（重复调模型、重复计费）。processing 缺省 PT10M（{@code EVENT_STALE_PROCESSING}），7 分钟的不动，
     * 进程真死了留下的 PROCESSING 过了 10 分钟仍会被补投。
     */
    @Test
    void processingPublicationStillRunningAfterSevenMinutesIsNotMarkedFailed() {
        String id = UUID.randomUUID().toString();
        tx.executeWithoutResult(s -> publisher.publishEvent(new StaleProbeEvent(id)));
        await().atMost(Duration.ofSeconds(10)).until(() -> calls(id) == 1 && "COMPLETED".equals(status(id)));

        stick(id, "PROCESSING", Duration.ofMinutes(7));
        registry.markStalePublicationsFailed(staleness);
        assertThat(status(id)).isEqualTo("PROCESSING");

        stick(id, "PROCESSING", Duration.ofMinutes(11));
        registry.markStalePublicationsFailed(staleness);
        assertThat(status(id)).isEqualTo("FAILED");
    }

    private void stick(String id, String stuckStatus, Duration age) {
        Timestamp at = Timestamp.from(Instant.now().minus(age));
        jdbc.sql("UPDATE EVENT_PUBLICATION SET status = :status, completion_date = NULL, publication_date = :at,"
                        + " last_resubmission_date = NULL, completion_attempts = 0 WHERE serialized_event LIKE :marker")
                .param("status", stuckStatus)
                .param("at", at)
                .param("marker", "%" + id + "%")
                .update();
    }

    private void assertRecovered(String stuckStatus) {
        String id = UUID.randomUUID().toString();
        tx.executeWithoutResult(s -> publisher.publishEvent(new StaleProbeEvent(id)));
        await().atMost(Duration.ofSeconds(10)).until(() -> calls(id) == 1 && "COMPLETED".equals(status(id)));

        // 模拟进程在监听器开跑前退出：登记停在 stuckStatus，最近一次发布 / 补投在 20 分钟前
        Timestamp twentyMinutesAgo = Timestamp.from(Instant.now().minus(Duration.ofMinutes(20)));
        jdbc.sql("UPDATE EVENT_PUBLICATION SET status = :status, completion_date = NULL, publication_date = :at,"
                        + " last_resubmission_date = :resubmitted, completion_attempts = :attempts"
                        + " WHERE serialized_event LIKE :marker")
                .param("status", stuckStatus)
                .param("at", twentyMinutesAgo)
                .param("resubmitted", "RESUBMITTED".equals(stuckStatus) ? twentyMinutesAgo : null)
                .param("attempts", "RESUBMITTED".equals(stuckStatus) ? 1 : 0)
                .param("marker", "%" + id + "%")
                .update();

        // 过期检查（Modulith 在每个进程里按 check-interval 跑）：按应用配置的时长标成 FAILED
        registry.markStalePublicationsFailed(staleness);
        assertThat(status(id)).isEqualTo("FAILED");

        // worker 的补投任务接上：监听器再执行一次，登记完成
        beans.createBean(EventPublicationMaintenanceJob.class).resubmitIncomplete();
        await().atMost(Duration.ofSeconds(10)).until(() -> calls(id) == 2 && "COMPLETED".equals(status(id)));
    }

    private static int calls(String id) {
        AtomicInteger n = StaleProbeListener.calls.get(id);
        return n == null ? 0 : n.get();
    }

    private String status(String id) {
        return jdbc.sql("SELECT status FROM EVENT_PUBLICATION WHERE serialized_event LIKE ?")
                .param("%" + id + "%")
                .query(String.class)
                .optional()
                .orElse(null);
    }
}
