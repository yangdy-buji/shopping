package com.yuanyuan.product.application.price;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.job.JobHeartbeat;
import com.yuanyuan.common.testing.MutableClock;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Instant;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;

class PriceJobsTest {

    @Test
    void jobsDelegateWithClockAndReportHeartbeat() {
        PriceScheduleService schedule = mock(PriceScheduleService.class);
        PriceSnapshotService snapshot = mock(PriceSnapshotService.class);
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        // 洛杉矶 2026-11-10 00:10（PST，UTC-8）
        Instant now = Instant.parse("2026-11-10T08:10:00Z");
        PriceJobs jobs = new PriceJobs(schedule, snapshot, new JobHeartbeat(registry), new MutableClock(now));
        when(schedule.runDue(now)).thenReturn(2);

        jobs.priceSchedule();
        jobs.priceDaily();

        verify(schedule).runDue(now);
        // 刚结束的业务日是洛杉矶的 11-09
        verify(snapshot).run(LocalDate.of(2026, 11, 9), now);
        assertThat(PriceSnapshotService.lastClosedBizDate(now)).isEqualTo(LocalDate.of(2026, 11, 9));
        assertThat(registry.find(JobHeartbeat.METRIC)
                        .tag("job", "product.price-schedule")
                        .gauge())
                .isNotNull();
        assertThat(registry.find(JobHeartbeat.METRIC)
                        .tag("job", "product.price-daily")
                        .gauge())
                .isNotNull();
    }
}
