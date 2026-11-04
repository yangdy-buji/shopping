package com.yuanyuan.common.idempotency;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.common.idempotency.IdempotencyStore.Begin;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class RedisIdempotencyStoreTest {

    @Container
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7.4-alpine")
            .withCommand("redis-server", "--notify-keyspace-events", "Egx")
            .withExposedPorts(6379);

    static LettuceConnectionFactory factory;
    static RedisIdempotencyStore store;

    @BeforeAll
    static void setUp() {
        factory = new LettuceConnectionFactory(REDIS.getHost(), REDIS.getMappedPort(6379));
        factory.afterPropertiesSet();
        StringRedisTemplate template = new StringRedisTemplate(factory);
        template.afterPropertiesSet();
        store = new RedisIdempotencyStore(template);
    }

    @AfterAll
    static void tearDown() {
        factory.destroy();
    }

    private static IdempotencyKey key(String k) {
        return new IdempotencyKey("buyer:1", "POST /api/buyer/v1/orders", k);
    }

    @Test
    void lifecycle() {
        IdempotencyKey key = key("key-lifecycle-1");
        assertThat(store.begin(key, "h1")).isInstanceOf(Begin.Started.class);
        assertThat(store.begin(key, "h1")).isInstanceOf(Begin.InProgress.class);
        assertThat(store.begin(key, "h2")).isInstanceOf(Begin.Mismatch.class);

        store.complete(key, "h1", "201|{\"orderNo\":\"P1\"}");
        Begin again = store.begin(key, "h1");
        assertThat(again).isEqualTo(new Begin.Completed("201|{\"orderNo\":\"P1\"}"));
        assertThat(IdempotencyStore.completedResponse(again)).contains("201|{\"orderNo\":\"P1\"}");
        assertThat(store.begin(key, "h2")).isInstanceOf(Begin.Mismatch.class);
    }

    @Test
    void releaseAllowsRetry() {
        IdempotencyKey key = key("key-release-1");
        assertThat(store.begin(key, "h")).isInstanceOf(Begin.Started.class);
        store.release(key);
        assertThat(store.begin(key, "h")).isInstanceOf(Begin.Started.class);
    }

    /** 回归：迟到的 release（租期已过、另一次请求已完成）不得抹掉已完成的首次结果。 */
    @Test
    void lateReleaseDoesNotEraseCompletedResult() {
        IdempotencyKey key = key("key-late-release-1");
        assertThat(store.begin(key, "h")).isInstanceOf(Begin.Started.class);
        store.complete(key, "h", "201|{}");
        store.release(key);
        assertThat(store.begin(key, "h")).isEqualTo(new Begin.Completed("201|{}"));
    }

    @Test
    void keysAreScopedByCaller() {
        IdempotencyKey a = new IdempotencyKey("buyer:1", "POST /x", "same-key-123");
        IdempotencyKey b = new IdempotencyKey("buyer:2", "POST /x", "same-key-123");
        assertThat(store.begin(a, "h")).isInstanceOf(Begin.Started.class);
        assertThat(store.begin(b, "h")).isInstanceOf(Begin.Started.class);
    }

    @Test
    void validatesClientKey() {
        assertThatThrownBy(() -> key("short")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> key("has space in it")).isInstanceOf(IllegalArgumentException.class);
        assertThat(IdempotencyKey.isValidClientKey("550e8400-e29b-41d4-a716-446655440000"))
                .isTrue();
    }
}
