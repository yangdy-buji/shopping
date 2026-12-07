package com.yuanyuan.payment.application;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.channel.payment.api.ChannelPaymentError;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.config.FeatureFlags;
import com.yuanyuan.common.job.JobHeartbeat;
import com.yuanyuan.payment.infrastructure.ChannelEventMapper;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;

/** 对账任务（切片 P，变更 iteration-4 #364、#368）：开关关闭只写心跳；打开时对前一 UTC 日；渠道失败不写心跳。 */
class ReconcileJobTest {

    final ReconcileService service = mock(ReconcileService.class);
    final JobHeartbeat heartbeat = mock(JobHeartbeat.class);
    final FeatureFlags flags = mock(FeatureFlags.class);
    final PaySupport s = new PaySupport(
            () -> 1L,
            Clock.fixed(Instant.parse("2026-11-21T03:00:00Z"), ZoneOffset.UTC),
            e -> {},
            mock(ChannelEventMapper.class),
            mock(PlatformTransactionManager.class));
    final ReconcileJob job = new ReconcileJob(service, s, heartbeat, flags);

    @Test
    void flagOffOnlyBeats() {
        when(flags.isOn(ReconcileJob.FLAG)).thenReturn(false);
        job.run();
        verify(service, never()).runReconcile(anyString(), any());
        verify(heartbeat).success(ReconcileJob.NAME);
    }

    /** 渠道各自的开关（迭代 5 切片 5E）：只打开 PayPal 时只对 PayPal。 */
    @Test
    void perProviderFlags() {
        when(flags.isOn("payment.reconcile.paypal")).thenReturn(true);
        job.run();
        verify(service).runReconcile("paypal", LocalDate.parse("2026-11-20"));
        verify(service, never()).runReconcile(org.mockito.ArgumentMatchers.eq("stripe"), any());
        verify(heartbeat).success(ReconcileJob.NAME);
        org.assertj.core.api.Assertions.assertThat(ReconcileJob.flagOf("stripe"))
                .isEqualTo("payment.reconcile");
    }

    /** 微信支付（cn-#30）：UTC 日要用次日北京账单，任务对前两日。 */
    @Test
    void wechatPayReconcilesTwoDaysBack() {
        when(flags.isOn("payment.reconcile.wechatpay")).thenReturn(true);
        job.run();
        verify(service).runReconcile("wechatpay", LocalDate.parse("2026-11-19"));
        verify(service, never()).runReconcile(org.mockito.ArgumentMatchers.eq("paypal"), any());
        org.assertj.core.api.Assertions.assertThat(ReconcileJob.lagDays("stripe"))
                .isEqualTo(1);
    }

    /** 支付宝（cn-#32）：同样按北京日出账，对前两日；开关单独。 */
    @Test
    void alipayReconcilesTwoDaysBackUnderItsOwnFlag() {
        when(flags.isOn("payment.reconcile.alipay")).thenReturn(true);
        job.run();
        verify(service).runReconcile("alipay", LocalDate.parse("2026-11-19"));
        verify(service, never()).runReconcile(org.mockito.ArgumentMatchers.eq("wechatpay"), any());
    }

    @Test
    void flagOnReconcilesYesterdayAndSkipsHeartbeatOnFailure() {
        when(flags.isOn(ReconcileJob.FLAG)).thenReturn(true);
        job.run();
        verify(service).runReconcile("stripe", LocalDate.parse("2026-11-20"));
        verify(heartbeat).success(ReconcileJob.NAME);

        JobHeartbeat beats = mock(JobHeartbeat.class);
        ReconcileService failing = mock(ReconcileService.class);
        when(failing.runReconcile(anyString(), any()))
                .thenThrow(new BizException(ChannelPaymentError.CHANNEL_PAYMENT_UNAVAILABLE));
        new ReconcileJob(failing, s, beats, flags).run();
        verify(beats, never()).success(anyString());
    }

    /** 变更 iteration-5 #825：一家渠道抛非业务异常不拦后面的渠道，也不报心跳。 */
    @Test
    void unexpectedFailureOfOneProviderDoesNotStopTheOthers() {
        when(flags.isOn(anyString())).thenReturn(true);
        when(service.runReconcile(org.mockito.ArgumentMatchers.eq("alipay"), any()))
                .thenThrow(new IllegalStateException("boom"));
        job.run();
        for (String provider : ReconcileService.PROVIDERS) {
            verify(service).runReconcile(org.mockito.ArgumentMatchers.eq(provider), any());
        }
        verify(heartbeat, never()).success(anyString());
    }
}
