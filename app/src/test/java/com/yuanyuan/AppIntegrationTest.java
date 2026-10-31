package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.config.FeatureFlags;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.event.ConsumedEventGuard;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.modulith.events.ApplicationModuleListener;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.client.RestClient;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.mysql.MySQLContainer;

/**
 * 集成测试（Testcontainers：MySQL 8 + Redis）：Flyway 从空库执行、应用启动、健康检查、
 * 事件发布登记与业务同事务落库并在提交后被监听器处理、监听器按 eventId 幂等、sys_config 与 feature_flag 读取。
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.flyway.enabled=true", "management.server.port=0"})
@ActiveProfiles({"web", "test"})
class AppIntegrationTest {

    @TestConfiguration(proxyBeanMethods = false)
    static class Containers {
        @Bean
        @ServiceConnection
        MySQLContainer mysql() {
            return new MySQLContainer("mysql:8.4").withDatabaseName("shop");
        }

        @Bean
        @ServiceConnection(name = "redis")
        GenericContainer<?> redis() {
            return new GenericContainer<>("redis:7.4-alpine").withExposedPorts(6379);
        }

        @Bean
        ProbeListener probeListener(ConsumedEventGuard guard) {
            return new ProbeListener(guard);
        }
    }

    record ProbeEvent(String eventId, String bizNo, Instant occurredAt) implements DomainEvent {}

    static class ProbeListener {
        private final AtomicInteger handled = new AtomicInteger();
        private final ConsumedEventGuard guard;

        ProbeListener(ConsumedEventGuard guard) {
            this.guard = guard;
        }

        /** 监听器 bean 被代理（异步 + 事务），测试经方法而不是字段读取计数。 */
        public int handledCount() {
            return handled.get();
        }

        @ApplicationModuleListener
        void on(ProbeEvent event) {
            if (guard.firstTime(event.eventId(), "test.probe")) {
                handled.incrementAndGet();
            }
        }
    }

    @Autowired
    ApplicationEventPublisher publisher;

    @Autowired
    TransactionTemplate tx;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    ProbeListener listener;

    @Autowired
    ConsumedEventGuard guard;

    @Autowired
    SysConfig sysConfig;

    @Autowired
    FeatureFlags featureFlags;

    @LocalManagementPort
    int managementPort;

    @Test
    void healthEndpointIsUp() {
        String body = RestClient.create()
                .get()
                .uri("http://localhost:" + managementPort + "/actuator/health")
                .retrieve()
                .body(String.class);
        assertThat(body).contains("\"status\":\"UP\"");
    }

    @Test
    void flywayCreatedInfraTables() {
        for (String table :
                new String[] {"EVENT_PUBLICATION", "consumed_event", "shedlock", "sys_config", "feature_flag"}) {
            Integer n = jdbc.sql(
                            "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = DATABASE() AND table_name = ?")
                    .param(table)
                    .query(Integer.class)
                    .single();
            assertThat(n).as(table).isEqualTo(1);
        }
    }

    @Test
    void eventIsRegisteredInTransactionAndHandledOnceAfterCommit() {
        ProbeEvent event = new ProbeEvent(DomainEvent.newEventId(), "P0001", Instant.now());
        int before = listener.handledCount();
        tx.executeWithoutResult(s -> publisher.publishEvent(event));

        await().atMost(Duration.ofSeconds(10)).until(() -> listener.handledCount() == before + 1);
        await().atMost(Duration.ofSeconds(10))
                .until(() -> jdbc.sql(
                                        "SELECT COUNT(*) FROM EVENT_PUBLICATION WHERE serialized_event LIKE ? AND completion_date IS NOT NULL")
                                .param("%" + event.eventId() + "%")
                                .query(Integer.class)
                                .single()
                        == 1);

        // 补投同一事件时，监听器按 eventId 去重，不重复处理
        Boolean first = tx.execute(s -> guard.firstTime(event.eventId(), "test.probe"));
        assertThat(first).isFalse();
        assertThat(listener.handledCount()).isEqualTo(before + 1);
    }

    @Test
    void readsSysConfigAndFeatureFlags() {
        jdbc.sql("INSERT INTO sys_config (config_key, config_value, value_type, created_at, updated_at) "
                        + "VALUES ('test.timeout', '15m', 'DURATION', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))")
                .update();
        jdbc.sql("INSERT INTO feature_flag (flag_key, enabled, rules, created_at, updated_at) "
                        + "VALUES ('test.flag', 1, '{\"envs\":[\"local\"]}', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))")
                .update();
        ((com.yuanyuan.config.application.DbSysConfig) sysConfig).invalidate();
        ((com.yuanyuan.config.application.DbFeatureFlags) featureFlags).invalidate();

        assertThat(sysConfig.getDuration("test.timeout", Duration.ZERO)).isEqualTo(Duration.ofMinutes(15));
        assertThat(featureFlags.isOn("test.flag")).isTrue();
        assertThat(featureFlags.isOn("missing.flag")).isFalse();
    }
}
