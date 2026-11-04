package com.yuanyuan.notification.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.job.JobHeartbeat;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.lang.reflect.Method;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;

/** 卡住的 PENDING 收尾（变更 iteration-5 #302）。真实 SQL 见 app 的 NotificationRetryIntegrationTest。 */
class SendLogSweepJobTest {

    final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    final JdbcClient jdbc = mock(JdbcClient.class, RETURNS_DEEP_STUBS);
    final JobHeartbeat heartbeat = mock(JobHeartbeat.class);
    final SendLogSweepJob job = new SendLogSweepJob(
            jdbc,
            new NotificationSendMetrics(meters),
            heartbeat,
            Clock.fixed(Instant.parse("2026-11-04T00:00:00Z"), ZoneOffset.UTC));

    void updates(Integer first, Integer... rest) {
        when(jdbc.sql(anyString())
                        .param(anyString(), any(Object.class))
                        .param(anyString(), any(Object.class))
                        .param(anyString(), any(Object.class))
                        .update())
                .thenReturn(first, rest);
    }

    @Test
    void marksStaleRowsFailedInBatchesAndCountsThem() {
        updates(1000, 3, 0);
        job.run();
        assertThat(meters.get("shop.notification.send.failed")
                        .tag("reason", "stale_pending")
                        .counter()
                        .count())
                .isEqualTo(1003.0);
        verify(heartbeat).success(SendLogSweepJob.NAME);
    }

    @Test
    void nothingStuckStillReportsTheHeartbeat() {
        updates(0);
        job.run();
        assertThat(meters.get("shop.notification.send.failed")
                        .tag("reason", "stale_pending")
                        .counter()
                        .count())
                .isZero();
        verify(heartbeat).success(SendLogSweepJob.NAME);
    }

    @Test
    void runsOnTheWorkerEveryFifteenMinutes() throws Exception {
        Method run = SendLogSweepJob.class.getMethod("run");
        assertThat(run.getAnnotation(Scheduled.class).cron()).isEqualTo("0 7/15 * * * *");
        assertThat(SendLogSweepJob.class.getAnnotation(Profile.class).value()).containsExactly("worker");
    }

    @Test
    void metricsWithoutARegistryDoNothing() {
        NotificationSendMetrics.noop().failed(NotificationSendMetrics.RETRY_EXHAUSTED);
    }

    @Test
    void metricsArePreRegisteredAtZero() {
        new NotificationSendMetrics(meters);
        for (String r : new String[] {"retry_exhausted", "sync_temporary", "stale_pending"}) {
            assertThat(meters.get("shop.notification.send.failed")
                            .tag("reason", r)
                            .counter()
                            .count())
                    .isZero();
        }
    }
}
