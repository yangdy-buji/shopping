package com.yuanyuan.trade.application.order;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.job.JobHeartbeat;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

/** 迭代 3 切片 4 的定时任务：自动完成逐单事务、失败不影响其他单；巡检取前一业务日。 */
class Iteration3JobsTest {

    @Test
    void autoCompleteScansDueOrdersOneTransactionEach() {
        OrderCompletionService completion = mock(OrderCompletionService.class);
        TransactionTemplate tx = mock(TransactionTemplate.class);
        when(tx.execute(any())).thenAnswer(inv -> ((TransactionCallback<?>) inv.getArgument(0)).doInTransaction(null));
        when(completion.due(anyInt())).thenReturn(List.of("S1", "S2", "S3"));
        when(completion.completeIfDue("S1")).thenReturn(true);
        when(completion.completeIfDue("S2")).thenReturn(false);
        when(completion.completeIfDue("S3")).thenThrow(new IllegalStateException("boom"));
        AutoCompleteJob job = new AutoCompleteJob(completion, tx, new JobHeartbeat(new SimpleMeterRegistry()));
        job.run();
        assertThat(job.scan()).isEqualTo(1);
    }

    @Test
    void consistencyCheckRunsForPreviousBusinessDay() {
        ConsistencyCheckService service = mock(ConsistencyCheckService.class);
        when(service.run(any())).thenReturn(Map.of());
        // 2026-12-10T05:00Z = 洛杉矶 12-09 21:00 → 巡检 12-08
        ConsistencyCheckJob job = new ConsistencyCheckJob(
                service,
                new JobHeartbeat(new SimpleMeterRegistry()),
                Clock.fixed(Instant.parse("2026-12-10T05:00:00Z"), ZoneOffset.UTC));
        job.run();
        verify(service).run(LocalDate.of(2026, 12, 8));
    }
}
