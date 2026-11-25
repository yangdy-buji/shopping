package com.yuanyuan.web.b2b;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.crypto.Hashes;
import com.yuanyuan.common.crypto.SecurityKeys;
import com.yuanyuan.common.idempotency.IdempotencyKey;
import com.yuanyuan.common.idempotency.IdempotencyStore;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import tools.jackson.databind.json.JsonMapper;

class B2bIdempotencyTest {

    static final String KEY = "client-key-0001";

    /** 内存实现：语义与 RedisIdempotencyStore 相同。 */
    static class MemoryStore implements IdempotencyStore {
        final Map<String, String[]> records = new HashMap<>();

        @Override
        public Begin begin(IdempotencyKey key, String fingerprint) {
            String[] r = records.get(key.redisKey());
            if (r == null) {
                records.put(key.redisKey(), new String[] {fingerprint, null});
                return new Begin.Started();
            }
            if (!r[0].equals(fingerprint)) {
                return new Begin.Mismatch();
            }
            return r[1] == null ? new Begin.InProgress() : new Begin.Completed(r[1]);
        }

        @Override
        public void complete(IdempotencyKey key, String fingerprint, String response) {
            records.put(key.redisKey(), new String[] {fingerprint, response});
        }

        @Override
        public void release(IdempotencyKey key) {
            records.remove(key.redisKey());
        }
    }

    static final SecurityKeys KEYS =
            new SecurityKeys(new byte[32], "k".repeat(32).getBytes(StandardCharsets.UTF_8));

    record Out(String no) {}

    final MemoryStore store = new MemoryStore();
    final B2bIdempotency idempotency =
            new B2bIdempotency(store, JsonMapper.builder().build(), KEYS);
    final AtomicInteger calls = new AtomicInteger();

    Out run(String caller, String key, Object body) {
        return idempotency.run(caller, "POST /x", key, body, Out.class, () -> new Out("IQ" + calls.incrementAndGet()));
    }

    @Test
    void replaysTheFirstResultPerCallerAndKey() {
        assertThat(run("v:1", KEY, "a")).isEqualTo(new Out("IQ1"));
        assertThat(run("v:1", KEY, "a")).isEqualTo(new Out("IQ1"));
        assertThat(run("v:2", KEY, "a")).isEqualTo(new Out("IQ2"));
        assertThat(run("v:1", null, "a")).isEqualTo(new Out("IQ3"));
        assertThatThrownBy(() -> run("v:1", KEY, "other"))
                .extracting("code")
                .isEqualTo("COMMON_IDEMPOTENCY_KEY_REUSED");
        assertThatThrownBy(() -> run("v:1", "bad key!", "a")).isInstanceOfSatisfying(BizException.class, e -> {
            assertThat(e.code()).isEqualTo("COMMON_INVALID_ARGUMENT");
            assertThat(e.messageKey()).isEqualTo("COMMON_INVALID_ARGUMENT.webB2b.idempotencyKeyFormat");
        });
        assertThat(calls).hasValue(3);
    }

    @Test
    void concurrentDuplicateIsRejectedAndFailureReleases() {
        assertThatThrownBy(() -> idempotency.run("v:1", "POST /x", KEY, "a", Out.class, () -> {
                    assertThatThrownBy(() -> run("v:1", KEY, "a"))
                            .extracting("code")
                            .isEqualTo("COMMON_IDEMPOTENCY_IN_PROGRESS");
                    throw new BizException(CommonError.COMMON_INTERNAL);
                }))
                .extracting("code")
                .isEqualTo("COMMON_INTERNAL");
        // 失败后放开，同一个 Key 可以重试
        assertThat(run("v:1", KEY, "a")).isEqualTo(new Out("IQ1"));
    }

    /** 记录存取不了（Redis 不可用）：照常执行，业务错误原样抛出。 */
    @Test
    void anUnavailableStoreDoesNotRefuseTheRequest() {
        for (String broken : new String[] {"begin", "complete", "release"}) {
            IdempotencyStore failing = new MemoryStore() {
                void fail(String step) {
                    if (step.equals(broken)) {
                        throw new IllegalStateException("redis down");
                    }
                }

                @Override
                public Begin begin(IdempotencyKey key, String fingerprint) {
                    fail("begin");
                    return super.begin(key, fingerprint);
                }

                @Override
                public void complete(IdempotencyKey key, String fingerprint, String response) {
                    fail("complete");
                    super.complete(key, fingerprint, response);
                }

                @Override
                public void release(IdempotencyKey key) {
                    fail("release");
                    super.release(key);
                }
            };
            B2bIdempotency i = new B2bIdempotency(failing, JsonMapper.builder().build(), KEYS);
            assertThat(i.run("v:1", "POST /x", KEY, "a", Out.class, () -> new Out("IQ1")))
                    .as(broken)
                    .isEqualTo(new Out("IQ1"));
            assertThatThrownBy(() -> i.run("v:1", "POST /x", KEY + "b", "a", Out.class, () -> {
                        throw new BizException(CommonError.COMMON_INTERNAL);
                    }))
                    .as(broken)
                    .extracting("code")
                    .isEqualTo("COMMON_INTERNAL");
        }
    }

    @Test
    void callerIsTheContactOrAHashedIp() {
        MockHttpServletRequest req = new MockHttpServletRequest();
        req.setRemoteAddr("203.0.113.7");
        String anonymous = idempotency.caller(req);
        // 同一 IP 稳定；换密钥就变，也不是裸哈希
        assertThat(idempotency.caller(req)).isEqualTo(anonymous);
        assertThat(anonymous).doesNotContain(Hashes.sha256Hex("203.0.113.7").substring(0, 32));
        SecurityKeys other = new SecurityKeys(new byte[32], "z".repeat(32).getBytes(StandardCharsets.UTF_8));
        assertThat(new B2bIdempotency(store, JsonMapper.builder().build(), other).caller(req))
                .isNotEqualTo(anonymous);
        assertThat(idempotency.caller(req)).startsWith("v:").hasSize(34).doesNotContain("203.0.113.7");
        Instant now = Instant.parse("2026-11-24T00:00:00Z");
        req.getSession(true)
                .setAttribute(
                        Auth.PRINCIPAL_ATTR,
                        new SessionPrincipal(SessionPrincipal.BUYER, 9, null, "x", Set.of(), now, now, 1));
        assertThat(idempotency.caller(req)).startsWith("v:");
        req.getSession(true)
                .setAttribute(
                        Auth.PRINCIPAL_ATTR,
                        new SessionPrincipal(SessionPrincipal.B2B_CONTACT, 5, null, "x", Set.of(), now, now, 1));
        assertThat(idempotency.caller(req)).isEqualTo("b2b:5");
    }
}
