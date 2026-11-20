package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.io.IOException;
import java.time.Duration;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.mysql.MySQLContainer;

/**
 * Redis 响应比命令超时（500 毫秒）还慢时应用仍能起来（变更 iteration-5 #300）：每段响应延迟 800 毫秒。
 * 修复前启动路径上的 CONFIG SET 直接超时，进程退出；响应恢复后订阅接上。
 */
@SpringBootTest(properties = {"spring.flyway.enabled=true", "management.server.port=0"})
@ActiveProfiles({"web", "test"})
@Import(RedisSlowAtStartupIntegrationTest.Infra.class)
class RedisSlowAtStartupIntegrationTest {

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
    static void redis(DynamicPropertyRegistry r) throws IOException {
        REDIS.start();
        PROXY.delayMillis = 800;
        PROXY.open(REDIS.getHost(), REDIS.getMappedPort(6379));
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
    }

    @AfterAll
    static void cleanup() throws IOException {
        PROXY.close();
        REDIS.stop();
    }

    @Autowired
    ApplicationContext context;

    @Test
    void contextStartsAndSubscriptionsEndUpListeningOnceRedisResponds() {
        var containers = context.getBeansOfType(RedisMessageListenerContainer.class);
        assertThat(containers).hasSizeGreaterThanOrEqualTo(2);
        PROXY.delayMillis = 0;
        await().atMost(Duration.ofSeconds(60))
                .untilAsserted(() -> assertThat(REDIS.execInContainer("redis-cli", "PUBSUB", "CHANNELS")
                                .getStdout())
                        .contains("shop:cache-evict:"));
    }
}
