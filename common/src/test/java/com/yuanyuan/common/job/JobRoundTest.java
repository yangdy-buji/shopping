package com.yuanyuan.common.job;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** 逐条吞异常后的心跳（变更 iteration-5 #327）。 */
class JobRoundTest {

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final JobHeartbeat heartbeat = new JobHeartbeat(registry);

    @AfterEach
    void close() {
        JobRound.close();
    }

    private void round(int ok, int failed) {
        for (int i = 0; i < ok; i++) {
            JobRound.item();
        }
        for (int i = 0; i < failed; i++) {
            JobRound.item();
            JobRound.itemFailed();
        }
    }

    private boolean reported(String job) {
        return registry.find(JobHeartbeat.METRIC).tag("job", job).gauge() != null;
    }

    @Test
    void allFailedDoesNotReportSuccessAndThrows() {
        JobRound.open();
        round(0, 3);
        assertThatThrownBy(() -> heartbeat.success("a"))
                .isInstanceOf(JobItemsFailedException.class)
                .hasMessageContaining("a");
        assertThat(reported("a")).isFalse();
        assertThat(registry.get(JobHeartbeat.ITEMS_FAILED_METRIC)
                        .tag("job", "a")
                        .counter()
                        .count())
                .isEqualTo(3);
    }

    @Test
    void partialFailureStillReportsSuccessAndCounts() {
        JobRound.open();
        round(2, 1);
        heartbeat.success("b");
        assertThat(reported("b")).isTrue();
        assertThat(registry.get(JobHeartbeat.ITEMS_FAILED_METRIC)
                        .tag("job", "b")
                        .counter()
                        .count())
                .isEqualTo(1);
    }

    @Test
    void noCandidatesIsSuccess() {
        JobRound.open();
        heartbeat.success("c");
        assertThat(reported("c")).isTrue();
        assertThat(registry.find(JobHeartbeat.ITEMS_FAILED_METRIC).counter()).isNull();
    }

    @Test
    void withoutOpenRoundEverythingIsANoOp() {
        round(0, 2);
        heartbeat.success("d");
        assertThat(reported("d")).isTrue();
        assertThat(registry.find(JobHeartbeat.ITEMS_FAILED_METRIC).counter()).isNull();
    }

    @Test
    void countsAreTakenOnce() {
        JobRound.open();
        round(1, 1);
        heartbeat.success("e");
        heartbeat.success("e");
        assertThat(registry.get(JobHeartbeat.ITEMS_FAILED_METRIC)
                        .tag("job", "e")
                        .counter()
                        .count())
                .isEqualTo(1);
    }
}
