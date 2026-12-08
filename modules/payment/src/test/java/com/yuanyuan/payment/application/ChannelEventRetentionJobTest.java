package com.yuanyuan.payment.application;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.job.JobHeartbeat;
import com.yuanyuan.payment.infrastructure.ChannelEventMapper;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** 渠道事件到期删除（变更 iteration-5 #842）：按运行参数的保留天数与每批条数分批删，删完上报心跳。 */
class ChannelEventRetentionJobTest {

    @Test
    void purgesSettledEventsOlderThanTheConfiguredRetentionInBatches() {
        ChannelEventMapper events = mock(ChannelEventMapper.class);
        SysConfig config = key -> Optional.ofNullable(java.util.Map.of(
                        ChannelEventRetentionJob.RETENTION_KEY, "45", ChannelEventRetentionJob.BATCH_KEY, "200")
                .get(key));
        LocalDateTime cutoff = LocalDateTime.of(2026, 10, 24, 3, 0);
        when(events.deleteSettledBefore(eq(cutoff), eq(200))).thenReturn(200, 7);
        JobHeartbeat heartbeat = mock(JobHeartbeat.class);
        Clock clock = Clock.fixed(Instant.parse("2026-12-08T03:00:00Z"), ZoneOffset.UTC);

        new ChannelEventRetentionJob(events, config, heartbeat, clock).run();

        verify(events, times(2)).deleteSettledBefore(any(), eq(200));
        verify(events)
                .deleteExhaustedFailedBefore(LocalDateTime.of(2026, 9, 9, 3, 0), ChannelEventProcessor.MAX_RETRY, 200);
        verify(heartbeat).success(ChannelEventRetentionJob.NAME);
    }
}
