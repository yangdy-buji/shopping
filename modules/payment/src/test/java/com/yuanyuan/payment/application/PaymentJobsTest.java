package com.yuanyuan.payment.application;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.job.JobHeartbeat;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;

/** 调度壳只委托兜底逻辑并上报心跳（逻辑本身在 PaymentFlowIntegrationTest 中覆盖）。 */
class PaymentJobsTest {

    @Test
    void delegatesAndReportsHeartbeat() {
        PaymentCompensation comp = mock(PaymentCompensation.class);
        PaySupport s = mock(PaySupport.class);
        LocalDateTime now = LocalDateTime.of(2026, 11, 23, 10, 0);
        when(s.nowUtc()).thenReturn(now);
        DisputeEvidenceReminder reminder = mock(DisputeEvidenceReminder.class);
        ShippingInfoService shipping = mock(ShippingInfoService.class);
        SellerPayoutService sellerPayouts = mock(SellerPayoutService.class);
        SellerApplymentService applyments = mock(SellerApplymentService.class);
        PaymentJobs jobs = new PaymentJobs(
                comp,
                s,
                new JobHeartbeat(new SimpleMeterRegistry()),
                reminder,
                shipping,
                sellerPayouts,
                mock(SplitPayments.class),
                applyments);

        jobs.pendingTxnQuery();
        jobs.pendingRefundQuery();
        jobs.eventBackfill();
        jobs.channelEventRetry();
        jobs.disputeEvidenceReminder();
        jobs.shippingInfoUpload();
        jobs.sellerReversalRetry();

        verify(comp).queryStaleTxns(now.minusMinutes(10));
        verify(comp).queryStaleRefunds(eq(now.minusMinutes(1)), eq(now.minusMinutes(10)));
        verify(comp).backfill(Duration.ofHours(2));
        verify(comp).retryEvents();
        verify(reminder).remind();
        verify(shipping).uploadDue();
        verify(sellerPayouts).retryReversals();
        verify(applyments).refreshOpen();
        verify(comp).queryStaleTxns(any());
    }
}
