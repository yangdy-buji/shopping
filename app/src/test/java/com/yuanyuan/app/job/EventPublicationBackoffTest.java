package com.yuanyuan.app.job;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.yuanyuan.common.event.EventDeadLetterStore;
import com.yuanyuan.common.job.JobHeartbeat;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.modulith.events.EventPublication;
import org.springframework.modulith.events.IncompleteEventPublications;
import org.springframework.modulith.events.ResubmissionOptions;

/** 事件补投退避（变更 platform-spi #935）：一直失败的监听器不再每分钟重试。 */
class EventPublicationBackoffTest {

    private static final Instant NOW = Instant.parse("2026-12-05T12:00:00Z");

    private final IncompleteEventPublications incomplete = mock(IncompleteEventPublications.class);
    private final JobHeartbeat heartbeat = mock(JobHeartbeat.class);
    private final EventPublicationMaintenanceJob job = new EventPublicationMaintenanceJob(
            incomplete,
            mock(EventDeadLetterStore.class),
            heartbeat,
            Duration.ofMinutes(5),
            Duration.ofDays(7),
            Duration.ofMinutes(1),
            Duration.ofHours(1),
            10,
            30,
            5000,
            Clock.fixed(NOW, ZoneOffset.UTC));

    @Test
    void backoffDoublesAndIsCapped() {
        Duration base = Duration.ofMinutes(1);
        Duration max = Duration.ofHours(1);
        assertThat(EventPublicationMaintenanceJob.backoff(1, base, max)).isEqualTo(Duration.ofMinutes(1));
        assertThat(EventPublicationMaintenanceJob.backoff(2, base, max)).isEqualTo(Duration.ofMinutes(2));
        assertThat(EventPublicationMaintenanceJob.backoff(4, base, max)).isEqualTo(Duration.ofMinutes(8));
        assertThat(EventPublicationMaintenanceJob.backoff(7, base, max)).isEqualTo(Duration.ofHours(1));
        assertThat(EventPublicationMaintenanceJob.backoff(2024, base, max)).isEqualTo(Duration.ofHours(1));
    }

    @Test
    void neverResubmittedIsAlwaysDue() {
        assertThat(job.due(publication(0, null), NOW)).isTrue();
        assertThat(job.due(publication(1, NOW.minusSeconds(10)), NOW)).isTrue();
    }

    @Test
    void repeatedFailuresWaitUntilBackoffElapses() {
        // 第 4 次失败：等 8 分钟
        assertThat(job.due(publication(4, NOW.minus(Duration.ofMinutes(7))), NOW))
                .isFalse();
        assertThat(job.due(publication(4, NOW.minus(Duration.ofMinutes(8))), NOW))
                .isTrue();
        // 上千次失败：每小时一次，不再每分钟
        assertThat(job.due(publication(2024, NOW.minus(Duration.ofMinutes(59))), NOW))
                .isFalse();
        assertThat(job.due(publication(2024, NOW.minus(Duration.ofMinutes(60))), NOW))
                .isTrue();
    }

    @Test
    void resubmitPassesMinAgeAndBackoffFilterThenBeatsHeartbeat() {
        job.resubmitIncomplete();
        ArgumentCaptor<ResubmissionOptions> options = ArgumentCaptor.forClass(ResubmissionOptions.class);
        verify(incomplete).resubmitIncompletePublications(options.capture());
        assertThat(options.getValue().getMinAge()).isEqualTo(Duration.ofMinutes(5));
        assertThat(options.getValue().getFilter().test(publication(4, NOW.minus(Duration.ofMinutes(7)))))
                .isFalse();
        assertThat(options.getValue().getFilter().test(publication(0, null))).isTrue();
        verify(heartbeat).success("events.resubmit-incomplete");
    }

    @Test
    void alertAttemptStillFollowsBackoff() {
        // 第 10 次记 ERROR（只在那一次），是否补投仍按退避判定
        assertThat(job.due(publication(10, NOW.minus(Duration.ofMinutes(30))), NOW))
                .isFalse();
        assertThat(job.due(publication(10, NOW.minus(Duration.ofHours(1))), NOW))
                .isTrue();
    }

    private static EventPublication publication(int attempts, Instant lastResubmission) {
        return new EventPublication() {
            @Override
            public UUID getIdentifier() {
                return UUID.randomUUID();
            }

            @Override
            public Object getEvent() {
                return "event";
            }

            @Override
            public Instant getPublicationDate() {
                return NOW.minus(Duration.ofDays(1));
            }

            @Override
            public Optional<Instant> getCompletionDate() {
                return Optional.empty();
            }

            @Override
            public Status getStatus() {
                return Status.FAILED;
            }

            @Override
            public Instant getLastResubmissionDate() {
                return lastResubmission;
            }

            @Override
            public int getCompletionAttempts() {
                return attempts;
            }
        };
    }
}
