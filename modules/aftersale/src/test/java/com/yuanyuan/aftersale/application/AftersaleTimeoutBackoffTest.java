package com.yuanyuan.aftersale.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.aftersale.infrastructure.AftersaleLineMapper;
import com.yuanyuan.aftersale.infrastructure.AftersaleMiscMapper;
import com.yuanyuan.aftersale.infrastructure.AftersaleOrderMapper;
import com.yuanyuan.aftersale.infrastructure.AftersaleRows.OrderRow;
import com.yuanyuan.common.config.SysConfig;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;

/** 变更 iteration-5 #839：节点超时处理失败后按间隔退避，成功后清零；间隔与告警次数读运行参数。 */
class AftersaleTimeoutBackoffTest {

    static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 7, 12, 0);

    final AftersaleOrderMapper orders = mock(AftersaleOrderMapper.class);
    final Map<String, String> configured = new java.util.HashMap<>();
    final SysConfig config = key -> Optional.ofNullable(configured.get(key));
    final AftersaleSupport support = new AftersaleSupport(
            null,
            Clock.fixed(NOW.toInstant(ZoneOffset.UTC), ZoneOffset.UTC),
            null,
            config,
            mock(PlatformTransactionManager.class));
    final AftersaleStore store =
            new AftersaleStore(orders, mock(AftersaleLineMapper.class), mock(AftersaleMiscMapper.class), support);
    final AftersaleTimeoutService service = new AftersaleTimeoutService(support, store, null, null);

    private static OrderRow due(String no, Integer failures) {
        OrderRow r = new OrderRow();
        r.aftersaleNo = no;
        r.nodeDeadlineAt = NOW.minusMinutes(10);
        r.timeoutFailCount = failures;
        return r;
    }

    private void dueOnce(OrderRow... rows) {
        when(orders.dueForTimeout(any(), any(), anyString(), anyInt()))
                .thenReturn(List.of(rows))
                .thenReturn(List.of());
    }

    @Test
    void aFailedOrderIsPushedBackByTheConfiguredInterval() {
        dueOnce(due("A1", 0), due("A2", 2), due("A3", null));
        // orders.lock 返回 null → AFTERSALE_NOT_FOUND，三张单都处理失败
        assertThat(service.scan(10)).isEqualTo(3);
        verify(orders).markTimeoutFailed("A1", NOW.plusMinutes(5));
        verify(orders).markTimeoutFailed("A2", NOW.plusMinutes(60));
        verify(orders).markTimeoutFailed("A3", NOW.plusMinutes(5));
        verify(orders, never()).clearTimeoutFailed(anyString());
    }

    @Test
    void intervalsAndTheAlertCountComeFromRuntimeParameters() {
        configured.put(AftersaleTimeoutService.RETRY_BACKOFF_KEY, "2, 30");
        configured.put(AftersaleTimeoutService.ALERT_AFTER_KEY, "1");
        dueOnce(due("A1", 0), due("A2", 7));
        service.scan(10);
        verify(orders).markTimeoutFailed("A1", NOW.plusMinutes(2));
        verify(orders).markTimeoutFailed("A2", NOW.plusMinutes(30));
    }

    @Test
    void aFailureToRecordTheBackoffDoesNotStopTheRound() {
        dueOnce(due("A1", 0), due("A2", 0));
        when(orders.markTimeoutFailed(eq("A1"), any())).thenThrow(new IllegalStateException("db down"));
        assertThat(service.scan(10)).isEqualTo(2);
        verify(orders).markTimeoutFailed("A2", NOW.plusMinutes(5));
    }

    @Test
    void successClearsThePreviousFailuresAndLeavesCleanOrdersAlone() {
        OrderRow closed = new OrderRow();
        closed.aftersaleNo = "A1";
        closed.status = "CLOSED";
        when(orders.lock(anyString())).thenReturn(closed);
        dueOnce(due("A1", 3), due("A2", 0));
        service.scan(10);
        verify(orders).clearTimeoutFailed("A1");
        verify(orders, never()).clearTimeoutFailed("A2");
        verify(orders, never()).markTimeoutFailed(anyString(), any());
    }

    @Test
    void retryDelayWalksTheTableAndFallsBackWhenTheSettingIsBroken() {
        assertThat(AftersaleTimeoutService.retryDelay("5,15,60,240", 1)).isEqualTo(Duration.ofMinutes(5));
        assertThat(AftersaleTimeoutService.retryDelay("5,15,60,240", 4)).isEqualTo(Duration.ofHours(4));
        assertThat(AftersaleTimeoutService.retryDelay("5,15,60,240", 99)).isEqualTo(Duration.ofHours(4));
        assertThat(AftersaleTimeoutService.retryDelay("5,15,60,240", 0)).isEqualTo(Duration.ofMinutes(5));
        assertThat(AftersaleTimeoutService.retryDelay("abc", 2)).isEqualTo(Duration.ofMinutes(15));
        assertThat(AftersaleTimeoutService.retryDelay("5,0", 1)).isEqualTo(Duration.ofMinutes(5));
        assertThat(AftersaleTimeoutService.retryDelay(null, 3)).isEqualTo(Duration.ofMinutes(60));
        assertThat(AftersaleTimeoutService.retryDelay("", 1)).isEqualTo(Duration.ofMinutes(5));
    }
}
