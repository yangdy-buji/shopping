package com.yuanyuan.analytics.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.analytics.infrastructure.AnalyticsRepository;
import com.yuanyuan.common.job.JobHeartbeat;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class TouchpointPurgeJobTest {

    @Test
    void deletesInBatchesOlderThanThirteenMonthsAndReportsHeartbeat() {
        AnalyticsRepository repo = mock(AnalyticsRepository.class);
        JobHeartbeat heartbeat = mock(JobHeartbeat.class);
        when(repo.purgeTouchpointsBefore(any())).thenReturn(1000, 1000, 7, 0);
        Clock clock = Clock.fixed(Instant.parse("2027-03-01T12:47:00Z"), ZoneOffset.UTC);
        new TouchpointPurgeJob(repo, heartbeat, clock).purge();
        ArgumentCaptor<LocalDateTime> cutoff = ArgumentCaptor.forClass(LocalDateTime.class);
        verify(repo, times(4)).purgeTouchpointsBefore(cutoff.capture());
        assertThat(cutoff.getValue()).isEqualTo(LocalDateTime.parse("2026-02-01T12:47:00"));
        verify(heartbeat).success("analytics.touchpoint-purge");
        assertThat(new TouchpointPurgeJob(repo, heartbeat, clock).purgeBefore(LocalDateTime.now()))
                .isZero();
    }
}
