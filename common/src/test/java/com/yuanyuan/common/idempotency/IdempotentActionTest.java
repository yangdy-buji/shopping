package com.yuanyuan.common.idempotency;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class IdempotentActionTest {

    static final IdempotencyKey KEY = new IdempotencyKey("buyer:1", "cart.add", "client-key-0001");

    /** 记录调用顺序；可让 complete / release 抛异常（模拟 Redis 抖动）。 */
    static class RecordingStore implements IdempotencyStore {
        final List<String> calls = new ArrayList<>();
        boolean failComplete;
        boolean failRelease;

        @Override
        public Begin begin(IdempotencyKey key, String fingerprint) {
            return new Begin.Started();
        }

        @Override
        public void complete(IdempotencyKey key, String fingerprint, String response) {
            calls.add("complete:" + response);
            if (failComplete) {
                throw new IllegalStateException("redis down");
            }
        }

        @Override
        public void release(IdempotencyKey key) {
            calls.add("release");
            if (failRelease) {
                throw new IllegalStateException("redis down");
            }
        }
    }

    @Test
    void successRecordsTheResult() {
        RecordingStore store = new RecordingStore();
        assertThat(IdempotentAction.run(store, KEY, "fp", () -> "ok", r -> "\"" + r + "\""))
                .isEqualTo("ok");
        assertThat(store.calls).containsExactly("complete:\"ok\"");
    }

    @Test
    void businessSucceededButRecordingFailedKeepsTheKeyAndReturnsTheResult() {
        RecordingStore store = new RecordingStore();
        store.failComplete = true;
        // 业务已提交：照常返回，不释放 Key（释放后同一 Key 重试会再执行一遍）
        assertThat(IdempotentAction.run(store, KEY, "fp", () -> "ok", r -> r)).isEqualTo("ok");
        assertThat(store.calls).containsExactly("complete:ok");
    }

    @Test
    void serializationFailureAfterSuccessDoesNotReleaseEither() {
        RecordingStore store = new RecordingStore();
        assertThat(IdempotentAction.<String>run(store, KEY, "fp", () -> "ok", r -> {
                    throw new IllegalArgumentException("cannot serialize");
                }))
                .isEqualTo("ok");
        assertThat(store.calls).isEmpty();
    }

    @Test
    void businessFailureReleasesTheKeyAndRethrows() {
        RecordingStore store = new RecordingStore();
        assertThatThrownBy(() -> IdempotentAction.<String>run(
                        store,
                        KEY,
                        "fp",
                        () -> {
                            throw new IllegalStateException("biz");
                        },
                        r -> r))
                .hasMessage("biz");
        assertThat(store.calls).containsExactly("release");
    }

    @Test
    void releaseFailureDoesNotMaskTheBusinessException() {
        RecordingStore store = new RecordingStore();
        store.failRelease = true;
        assertThatThrownBy(() -> IdempotentAction.<String>run(
                        store,
                        KEY,
                        "fp",
                        () -> {
                            throw new IllegalStateException("biz");
                        },
                        r -> r))
                .hasMessage("biz");
    }
}
