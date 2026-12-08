package com.yuanyuan.app.job;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.job.JobHeartbeat;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;

/** 消费记录到期删除（变更 iteration-5 #842）：按批删到不足一批，上报心跳。SQL 由 EventDeadLetterIntegrationTest 在 MySQL 上验证。 */
class ConsumedEventRetentionJobTest {

    @Test
    void deletesInBatchesAndReportsTheHeartbeat() {
        SysConfig config =
                key -> ConsumedEventRetentionJob.BATCH_KEY.equals(key) ? Optional.of("100") : Optional.empty();
        JobHeartbeat heartbeat = mock(JobHeartbeat.class);
        Clock clock = Clock.fixed(Instant.parse("2026-12-08T03:00:00Z"), ZoneOffset.UTC);
        List<Integer> results = new ArrayList<>(List.of(100, 5));
        List<LocalDateTime> cutoffs = new ArrayList<>();
        ConsumedEventRetentionJob job =
                new ConsumedEventRetentionJob(mock(JdbcClient.class), config, heartbeat, clock) {
                    @Override
                    int deleteBatch(LocalDateTime cutoff, int limit) {
                        cutoffs.add(cutoff);
                        return results.removeFirst();
                    }
                };

        job.run();

        assertThat(cutoffs).containsExactly(LocalDateTime.of(2026, 11, 8, 3, 0), LocalDateTime.of(2026, 11, 8, 3, 0));
        verify(heartbeat).success(ConsumedEventRetentionJob.NAME);
    }
}
