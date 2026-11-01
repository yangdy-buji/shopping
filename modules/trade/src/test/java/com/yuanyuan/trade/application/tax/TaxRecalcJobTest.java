package com.yuanyuan.trade.application.tax;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.job.JobHeartbeat;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

class TaxRecalcJobTest {

    @Test
    void runsOneRoundAndReportsHeartbeat() {
        TaxRecalcService service = mock(TaxRecalcService.class);
        when(service.runOnce())
                .thenReturn(new TaxRecalcService.RunResult(1, 2, 1))
                .thenReturn(new TaxRecalcService.RunResult(0, 0, 0));
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        TaxRecalcJob job = new TaxRecalcJob(service, new JobHeartbeat(registry));
        job.run();
        job.run();
        verify(service, times(2)).runOnce();
        assertThat(registry.getMeters()).isNotEmpty();
    }
}
