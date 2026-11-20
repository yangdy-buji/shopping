package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.event.EventListener;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.session.data.redis.RedisIndexedSessionRepository;
import org.springframework.session.events.SessionDeletedEvent;
import org.springframework.session.events.SessionExpiredEvent;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.mysql.MySQLContainer;

/**
 * 托管 Redis 形态（变更 iteration-5 #300）：CONFIG 被禁用（ElastiCache 同样），keyspace 通知由启动参数开启。
 * 上下文能起来就证明启动路径上没有 CONFIG；过期与删除事件证明会话的索引清理仍然有效。
 */
@SpringBootTest(properties = {"spring.flyway.enabled=true", "management.server.port=0"})
@ActiveProfiles({"web", "test"})
@Import(RedisManagedModeIntegrationTest.Infra.class)
class RedisManagedModeIntegrationTest {

    @TestConfiguration(proxyBeanMethods = false)
    static class Infra {
        @Bean
        @ServiceConnection
        MySQLContainer mysql() {
            return SharedMySql.database();
        }

        @Bean
        @ServiceConnection(name = "redis")
        GenericContainer<?> redis() {
            return new GenericContainer<>("redis:7.4-alpine")
                    .withCommand("redis-server", "--rename-command", "CONFIG", "", "--notify-keyspace-events", "Egx")
                    .withExposedPorts(6379)
                    .withStartupAttempts(SharedContainers.STARTUP_ATTEMPTS);
        }

        @Bean
        SessionEvents sessionEvents() {
            return new SessionEvents();
        }
    }

    static class SessionEvents {
        final List<String> expired = new CopyOnWriteArrayList<>();
        final List<String> deleted = new CopyOnWriteArrayList<>();

        @EventListener
        public void on(SessionExpiredEvent e) {
            expired.add(e.getSessionId());
        }

        @EventListener
        public void on(SessionDeletedEvent e) {
            deleted.add(e.getSessionId());
        }
    }

    @Autowired
    GenericContainer<?> redis;

    @Autowired
    RedisIndexedSessionRepository sessions;

    @Autowired
    SessionEvents events;

    String save(String principal, Duration maxInactive) {
        var s = sessions.createSession();
        s.setMaxInactiveInterval(maxInactive);
        s.setAttribute(FindByIndexNameSessionRepository.PRINCIPAL_NAME_INDEX_NAME, principal);
        sessions.save(s);
        return s.getId();
    }

    @Test
    void configCommandIsReallyDisabledInThisRedis() throws Exception {
        var r = redis.execInContainer("redis-cli", "CONFIG", "GET", "notify-keyspace-events");
        assertThat(r.getStdout() + r.getStderr()).containsIgnoringCase("unknown command");
    }

    @Test
    void sessionExpiryIsStillObservedAndCleansThePrincipalIndex() {
        String id = save("BUYER:900001", Duration.ofSeconds(1));
        assertThat(sessions.findByPrincipalName("BUYER:900001")).containsKey(id);
        await().atMost(Duration.ofSeconds(30))
                .untilAsserted(() -> assertThat(events.expired).contains(id));
        await().atMost(Duration.ofSeconds(10))
                .untilAsserted(() ->
                        assertThat(sessions.findByPrincipalName("BUYER:900001")).doesNotContainKey(id));
    }

    @Test
    void sessionDeletionIsStillObserved() {
        String id = save("BUYER:900002", Duration.ofMinutes(30));
        sessions.deleteById(id);
        await().atMost(Duration.ofSeconds(30))
                .untilAsserted(() -> assertThat(events.deleted).contains(id));
        assertThat(sessions.findByPrincipalName("BUYER:900002")).isEmpty();
    }
}
