package com.yuanyuan.app.job;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.event.EventDeadLetterStore;
import com.yuanyuan.common.event.EventDeadLetterStore.Moved;
import com.yuanyuan.common.job.JobHeartbeat;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.modulith.events.IncompleteEventPublications;
import org.springframework.modulith.events.ResubmissionOptions;

/** 事件死信与分批清理（变更 iteration-5 #822）：放弃条件与批次、0 = 不放弃、清理按批循环并受时间预算限制。 */
class EventPublicationGiveUpTest {

    private static final Instant NOW = Instant.parse("2026-12-07T12:00:00Z");
    private static final Duration MIN_AGE = Duration.ofMinutes(5);
    private static final Duration RETAIN = Duration.ofDays(7);

    private final IncompleteEventPublications incomplete = mock(IncompleteEventPublications.class);
    private final EventDeadLetterStore store = mock(EventDeadLetterStore.class);
    private final JobHeartbeat heartbeat = mock(JobHeartbeat.class);

    private EventPublicationMaintenanceJob job(int giveUpAttempts, int purgeBatch, Clock clock) {
        return new EventPublicationMaintenanceJob(
                incomplete,
                store,
                heartbeat,
                MIN_AGE,
                RETAIN,
                Duration.ofMinutes(1),
                Duration.ofHours(1),
                10,
                giveUpAttempts,
                purgeBatch,
                clock);
    }

    private EventPublicationMaintenanceJob job(int giveUpAttempts) {
        return job(giveUpAttempts, 5000, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private static List<Moved> moved(int n) {
        return IntStream.range(0, n)
                .mapToObj(i -> new Moved("id-" + i, i % 2 == 0 ? "listenerA" : "listenerB", "com.example.Event"))
                .toList();
    }

    @Test
    void zeroMeansNeverGiveUp() {
        EventPublicationMaintenanceJob job = job(0);
        assertThat(job.giveUpExhausted()).isZero();
        job.resubmitIncomplete();
        verifyNoInteractions(store);
        verify(incomplete).resubmitIncompletePublications(any(ResubmissionOptions.class));
        verify(heartbeat).success("events.resubmit-incomplete");
    }

    @Test
    void movesExhaustedBeforeResubmittingWithTheConfiguredThreshold() {
        when(store.moveExhausted(30, MIN_AGE)).thenReturn(moved(3));
        job(30).resubmitIncomplete();
        InOrder order = inOrder(store, incomplete);
        order.verify(store).moveExhausted(30, MIN_AGE);
        order.verify(incomplete).resubmitIncompletePublications(any(ResubmissionOptions.class));
        // 不足一批：不再查下一批
        verify(store, times(1)).moveExhausted(30, MIN_AGE);
    }

    @Test
    void keepsMovingWhileBatchesAreFull() {
        when(store.moveExhausted(30, MIN_AGE))
                .thenReturn(moved(EventDeadLetterStore.MOVE_BATCH))
                .thenReturn(moved(EventDeadLetterStore.MOVE_BATCH))
                .thenReturn(moved(7));
        assertThat(job(30).giveUpExhausted()).isEqualTo(2 * EventDeadLetterStore.MOVE_BATCH + 7);
        verify(store, times(3)).moveExhausted(30, MIN_AGE);
    }

    @Test
    void stopsOnAnEmptyBatchAndCapsBatchesPerRound() {
        when(store.moveExhausted(30, MIN_AGE)).thenReturn(List.of());
        assertThat(job(30).giveUpExhausted()).isZero();
        verify(store, times(1)).moveExhausted(30, MIN_AGE);

        EventDeadLetterStore always = mock(EventDeadLetterStore.class);
        when(always.moveExhausted(30, MIN_AGE)).thenReturn(moved(EventDeadLetterStore.MOVE_BATCH));
        EventPublicationMaintenanceJob capped = new EventPublicationMaintenanceJob(
                incomplete,
                always,
                heartbeat,
                MIN_AGE,
                RETAIN,
                Duration.ofMinutes(1),
                Duration.ofHours(1),
                10,
                30,
                5000,
                Clock.fixed(NOW, ZoneOffset.UTC));
        assertThat(capped.giveUpExhausted())
                .isEqualTo(EventPublicationMaintenanceJob.MAX_MOVE_BATCHES * EventDeadLetterStore.MOVE_BATCH);
        verify(always, times(EventPublicationMaintenanceJob.MAX_MOVE_BATCHES)).moveExhausted(30, MIN_AGE);
    }

    @Test
    void summaryCountsByListenerAndEventTypeWithoutPayload() {
        assertThat(EventPublicationMaintenanceJob.summary(moved(5)))
                .containsEntry("listenerA | com.example.Event", 3)
                .containsEntry("listenerB | com.example.Event", 2)
                .hasSize(2);
    }

    @Test
    void purgeDeletesInBatchesUntilAShortBatch() {
        when(store.purgeCompleted(RETAIN, 100)).thenReturn(100, 100, 40);
        when(store.purgeRequeued(RETAIN, 100)).thenReturn(0);
        job(30, 100, Clock.fixed(NOW, ZoneOffset.UTC)).purgeCompleted();
        verify(store, times(3)).purgeCompleted(RETAIN, 100);
        verify(store, times(1)).purgeRequeued(RETAIN, 100);
        verify(heartbeat).success("events.purge-completed");
    }

    @Test
    void purgeStopsWhenTheTimeBudgetIsUsedUp() {
        // 每批“耗时” 10 分钟：预算 25 分钟内只能开始 3 批（0、10、20 分钟），之后停下，痕迹清理留到下次
        AtomicInteger batches = new AtomicInteger();
        Clock clock = new Clock() {
            @Override
            public java.time.ZoneId getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(java.time.ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return NOW.plus(Duration.ofMinutes(10L * batches.get()));
            }
        };
        when(store.purgeCompleted(RETAIN, 100)).thenAnswer(inv -> {
            batches.incrementAndGet();
            return 100;
        });
        job(30, 100, clock).purgeCompleted();
        verify(store, times(3)).purgeCompleted(RETAIN, 100);
        verify(store, never()).purgeRequeued(any(), anyInt());
        verify(heartbeat).success("events.purge-completed");
    }
}
