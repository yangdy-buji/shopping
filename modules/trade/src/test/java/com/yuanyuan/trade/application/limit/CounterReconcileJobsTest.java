package com.yuanyuan.trade.application.limit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.job.JobHeartbeat;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

class CounterReconcileJobsTest {

    @Test
    void runsBothReconciliationsAndReportsHeartbeat() {
        CounterReconciler reconciler = mock(CounterReconciler.class);
        when(reconciler.reconcileUnpaid()).thenReturn(new CounterReconciler.Result(2, 1));
        when(reconciler.reconcileLimits()).thenReturn(new CounterReconciler.Result(0, 0));
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        CounterReconcileJobs jobs = new CounterReconcileJobs(reconciler, new JobHeartbeat(registry));
        jobs.unpaid();
        jobs.limits();
        verify(reconciler).reconcileUnpaid();
        verify(reconciler).reconcileLimits();
        assertThat(registry.getMeters()).isNotEmpty();
    }
}
