package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.event.EventListener;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.session.data.redis.RedisIndexedSessionRepository;
import org.springframework.session.events.SessionDeletedEvent;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.mysql.MySQLContainer;

/**
 * Redis 启动时连不上，应用仍能起来，恢复后订阅自动接上（变更 iteration-5 #300；2026-11-04 dev worker 10:44–10:50 连续崩溃）。
 * 经代理连接：上下文启动时代理不监听（连接被拒），之后打开。就绪探针如实显示 Redis 异常，由编排层决定是否接流量。
 */
@SpringBootTest(properties = {"spring.flyway.enabled=true", "management.server.port=0"})
@ActiveProfiles({"web", "test"})
@Import(RedisDownAtStartupIntegrationTest.Infra.class)
class RedisDownAtStartupIntegrationTest {

    static final DelayingTcpProxy PROXY;
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7.4-alpine")
            .withCommand("redis-server", "--notify-keyspace-events", "Egx")
            .withExposedPorts(6379)
            .withStartupAttempts(SharedContainers.STARTUP_ATTEMPTS);

    static {
        try {
            PROXY = new DelayingTcpProxy();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @DynamicPropertySource
    static void redis(DynamicPropertyRegistry r) {
        r.add("spring.data.redis.host", () -> "127.0.0.1");
        r.add("spring.data.redis.port", () -> PROXY.port);
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Infra {
        @Bean
        @ServiceConnection
        MySQLContainer mysql() {
            return SharedMySql.database();
        }

        @Bean
        Deleted deleted() {
            return new Deleted();
        }
    }

    static class Deleted {
        final List<String> ids = new CopyOnWriteArrayList<>();

        @EventListener
        public void on(SessionDeletedEvent e) {
            ids.add(e.getSessionId());
        }
    }

    @AfterAll
    static void cleanup() throws IOException {
        PROXY.close();
        REDIS.stop();
    }

    @Autowired
    ApplicationContext context;

    @Autowired
    RedisIndexedSessionRepository sessions;

    @Autowired
    Deleted deleted;

    @Test
    void contextStartsWithoutRedisAndSubscriptionsRecoverWhenItComesBack() throws Exception {
        Map<String, RedisMessageListenerContainer> containers =
                context.getBeansOfType(RedisMessageListenerContainer.class);
        assertThat(containers).hasSizeGreaterThanOrEqualTo(2);
        assertThat(containers.values()).noneMatch(RedisMessageListenerContainer::isListening);

        REDIS.start();
        PROXY.open(REDIS.getHost(), REDIS.getMappedPort(6379));

        // 进程内缓存跨实例失效的订阅接上（没有主题的容器不会进入监听状态，所以看 Redis 这边的频道）。
        // 等 120 秒（变更 iteration-5 #606）：全量门禁中曾 60 秒内未接上，单独跑约 21 秒通过；按前序测试顺序复现不出依赖，
        // 订阅恢复走 Lettuce 重连退避 + 监听容器的恢复间隔，机器满载时会拉长，放宽等待而不改恢复行为。
        await().atMost(Duration.ofSeconds(120))
                .untilAsserted(() -> assertThat(REDIS.execInContainer("redis-cli", "PUBSUB", "CHANNELS")
                                .getStdout())
                        .contains("shop:cache-evict:"));

        var s = sessions.createSession();
        sessions.save(s);
        sessions.deleteById(s.getId());
        await().atMost(Duration.ofSeconds(30))
                .untilAsserted(() -> assertThat(deleted.ids).contains(s.getId()));
    }
}
