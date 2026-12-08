package com.yuanyuan.supply.application;

import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.job.JobHeartbeat;
import com.yuanyuan.supply.infrastructure.InboxRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** 供应商入站消息到期删除（变更 iteration-5 #842）：缺省保留 30 天、每批 1000 条。 */
class SupplyInboxRetentionJobTest {

    @Test
    void purgesProcessedMessagesOlderThanThirtyDaysByDefault() {
        InboxRepository inbox = mock(InboxRepository.class);
        SysConfig config = key -> Optional.empty();
        LocalDateTime cutoff = LocalDateTime.of(2026, 11, 8, 3, 0);
        when(inbox.deleteProcessedBefore(cutoff, 1000)).thenReturn(3);
        JobHeartbeat heartbeat = mock(JobHeartbeat.class);
        Clock clock = Clock.fixed(Instant.parse("2026-12-08T03:00:00Z"), ZoneOffset.UTC);

        new SupplyInboxRetentionJob(inbox, config, heartbeat, clock).run();

        verify(inbox).deleteProcessedBefore(eq(cutoff), eq(1000));
        verify(inbox).deleteFailedBefore(LocalDateTime.of(2026, 9, 9, 3, 0), 1000);
        verify(heartbeat).success(SupplyInboxRetentionJob.NAME);
    }
}
