package com.yuanyuan.trade.application.order;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.job.JobHeartbeat;
import com.yuanyuan.trade.api.CloseReason;
import com.yuanyuan.trade.api.OperatorType;
import com.yuanyuan.trade.infrastructure.TradeSqlMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class PayTimeoutCloseJobTest {

    @Test
    void scansDueParentsWithGraceAndClosesEach() {
        TradeSqlMapper sql = mock(TradeSqlMapper.class);
        OrderCloseService closer = mock(OrderCloseService.class);
        SysConfig config = key -> Optional.empty();
        Instant now = Instant.parse("2026-11-01T10:00:00Z");
        when(sql.dueUnpaid(any(), any(), anyInt())).thenReturn(List.of("P1", "P2", "P3"));
        when(closer.close("P1", CloseReason.PAY_TIMEOUT, OperatorType.SYSTEM, null))
                .thenReturn(OrderCloseService.Result.CLOSED);
        when(closer.close("P2", CloseReason.PAY_TIMEOUT, OperatorType.SYSTEM, null))
                .thenReturn(OrderCloseService.Result.POSTPONED);
        when(closer.close("P3", CloseReason.PAY_TIMEOUT, OperatorType.SYSTEM, null))
                .thenThrow(new IllegalStateException("boom"));
        PayTimeoutCloseJob job = new PayTimeoutCloseJob(
                sql, closer, config, new JobHeartbeat(new SimpleMeterRegistry()), Clock.fixed(now, ZoneOffset.UTC));
        job.run();
        verify(sql)
                .dueUnpaid(
                        eq(LocalDateTime.ofInstant(now.minus(Duration.ofMinutes(1)), ZoneOffset.UTC)),
                        eq(LocalDateTime.ofInstant(now, ZoneOffset.UTC)),
                        eq(100));
        assertThat(job.scan()).isEqualTo(1);
    }
}
