package com.yuanyuan.channel.payment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.channel.payment.infrastructure.WebhookInboxMapper;
import com.yuanyuan.common.job.JobHeartbeat;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** 入站载荷 90 天清理（变更 iteration-5 #330）：分批删到不满一批为止，上报心跳。 */
class WebhookInboxRetentionJobTest {

    @Test
    void deletesInBatchesOlderThan90Days() {
        WebhookInboxMapper inbox = mock(WebhookInboxMapper.class);
        when(inbox.deleteOlderThan(any(), anyInt())).thenReturn(1000, 3);
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        new WebhookInboxRetentionJob(
                        inbox,
                        new JobHeartbeat(registry),
                        Clock.fixed(Instant.parse("2026-12-01T00:00:00Z"), ZoneOffset.UTC))
                .run();
        ArgumentCaptor<LocalDateTime> cutoff = ArgumentCaptor.forClass(LocalDateTime.class);
        verify(inbox, times(2)).deleteOlderThan(cutoff.capture(), anyInt());
        assertThat(cutoff.getValue()).isEqualTo(LocalDateTime.of(2026, 9, 2, 0, 0));
        assertThat(registry.find(JobHeartbeat.METRIC)
                        .tag("job", WebhookInboxRetentionJob.NAME)
                        .gauge())
                .isNotNull();
    }
}
