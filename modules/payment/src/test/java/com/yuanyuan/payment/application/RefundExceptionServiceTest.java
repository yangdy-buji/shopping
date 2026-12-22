package com.yuanyuan.payment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.PageQuery;
import com.yuanyuan.payment.api.RefundExceptionAdminApi.Action;
import com.yuanyuan.payment.api.RefundExceptionAdminApi.ResolveCommand;
import com.yuanyuan.payment.infrastructure.ChannelEventMapper;
import com.yuanyuan.payment.infrastructure.RefundExceptionMapper;
import com.yuanyuan.payment.infrastructure.RefundMapper;
import com.yuanyuan.payment.infrastructure.RefundRows.RefundAttemptRow;
import com.yuanyuan.payment.infrastructure.RefundRows.RefundExceptionRow;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

/** 退款异常待办的处理校验（类型与动作、状态、尝试仍处理中）；端到端见 app PaymentFlowIntegrationTest Order 12。 */
class RefundExceptionServiceTest {

    final RefundExceptionMapper rows = mock(RefundExceptionMapper.class);
    final RefundMapper refunds = mock(RefundMapper.class);
    final RefundEngine engine = mock(RefundEngine.class);
    RefundExceptionService service;
    RefundExceptionRow row;

    @BeforeEach
    void setUp() {
        PlatformTransactionManager tm = mock(PlatformTransactionManager.class);
        when(tm.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        AtomicLong ids = new AtomicLong(1);
        PaySupport s = new PaySupport(
                ids::incrementAndGet,
                Clock.fixed(Instant.parse("2026-11-23T10:00:00Z"), ZoneOffset.UTC),
                e -> {},
                mock(ChannelEventMapper.class),
                tm);
        service = new RefundExceptionService(s, rows, refunds, engine);
        row = new RefundExceptionRow();
        row.id = 7L;
        row.refundNo = "RF1";
        row.attemptNo = "RA1";
        row.type = "RETRY_EXHAUSTED";
        row.status = "OPEN";
        row.version = 0;
        row.amount = new BigDecimal("5.00");
        row.currency = "USD";
        row.createdAt = LocalDateTime.parse("2026-11-23T09:00:00");
        when(rows.lock(7L)).thenReturn(row);
        when(rows.find(7L)).thenReturn(row);
        when(rows.resolve(anyLong(), anyInt(), anyString(), any(), anyLong(), any()))
                .thenReturn(1);
        RefundAttemptRow a = new RefundAttemptRow();
        a.attemptNo = "RA1";
        a.status = "PROCESSING";
        a.createdAt = LocalDateTime.parse("2026-11-23T10:00:00"); // 刚建立（在重发期限内）
        when(refunds.findAttempt("RA1")).thenReturn(a);
    }

    @Test
    void resubmitResetsRetryAndSubmitsWithTheSameAttempt() {
        service.resolveRefundException(new ResolveCommand(7L, Action.RESUBMIT, " ok ", 3L));
        verify(rows).resolve(eq(7L), eq(0), eq("RESUBMIT"), eq("ok"), eq(3L), any());
        verify(refunds).resetRetry(eq("RA1"), any());
        verify(engine).submit("RA1");
    }

    /**
     * review 2026-12-21 S3：尝试建立超过 23 小时（渠道幂等键 24 小时有效）不能按原尝试号重发——渠道不再认作同一请求，可能退两次。
     * 拒绝并提示到渠道后台核对后标记成功 / 失败；列表上同一判定去掉“重新提交”并标出。
     */
    @Test
    void resubmitIsRejectedOnceTheAttemptIsOlderThanTheIdempotencyWindow() {
        refunds.findAttempt("RA1").createdAt = LocalDateTime.parse("2026-11-22T10:59:00"); // 23 小时 1 分钟前
        assertThatThrownBy(() -> service.resolveRefundException(new ResolveCommand(7L, Action.RESUBMIT, "x", 3L)))
                .hasFieldOrPropertyWithValue("code", "PAY_REFUND_RESUBMIT_WINDOW_EXPIRED");
        verify(rows, never()).resolve(anyLong(), anyInt(), anyString(), any(), anyLong(), any());
        verify(refunds, never()).resetRetry(anyString(), any());
        verify(engine, never()).submit(anyString());

        when(rows.search("OPEN", 20, 0)).thenReturn(List.of(row));
        when(rows.count("OPEN")).thenReturn(1L);
        var expired = service.listRefundExceptions("OPEN", null).items().get(0);
        assertThat(expired.allowedActions()).containsExactly(Action.MARK_SUCCEEDED, Action.MARK_FAILED);
        assertThat(expired.resubmitWindowExpired()).isTrue();

        // 标记成功 / 失败仍可用
        service.resolveRefundException(new ResolveCommand(7L, Action.MARK_FAILED, "checked in Stripe", 3L));
        verify(engine).apply(eq("RA1"), any(), any(), eq(RefundExceptionService.MANUAL_FAILED));
    }

    @Test
    void resubmitWithinTheWindowStillWorks() {
        refunds.findAttempt("RA1").createdAt = LocalDateTime.parse("2026-11-22T11:01:00"); // 22 小时 59 分钟前
        when(rows.search("OPEN", 20, 0)).thenReturn(List.of(row));
        when(rows.count("OPEN")).thenReturn(1L);
        var view = service.listRefundExceptions("OPEN", null).items().get(0);
        assertThat(view.allowedActions()).contains(Action.RESUBMIT);
        assertThat(view.resubmitWindowExpired()).isFalse();
        service.resolveRefundException(new ResolveCommand(7L, Action.RESUBMIT, "ok", 3L));
        verify(engine).submit("RA1");
    }

    @Test
    void actionMustBeAllowedForTheTypeAndExceptionMustBeOpen() {
        row.type = "FAILED_AFTER_SUCCEEDED";
        assertThatThrownBy(() -> service.resolveRefundException(new ResolveCommand(7L, Action.MARK_FAILED, "x", 3L)))
                .hasFieldOrPropertyWithValue("code", "PAY_REFUND_EXCEPTION_ACTION_INVALID");
        service.resolveRefundException(new ResolveCommand(7L, Action.ACKNOWLEDGE, "x", 3L));
        verify(engine, never()).apply(anyString(), any(), any(), any());
        row.status = "RESOLVED";
        assertThatThrownBy(() -> service.resolveRefundException(new ResolveCommand(7L, Action.ACKNOWLEDGE, "x", 3L)))
                .hasFieldOrPropertyWithValue("code", "PAY_REFUND_EXCEPTION_STATE");
        assertThatThrownBy(() -> service.resolveRefundException(new ResolveCommand(8L, Action.ACKNOWLEDGE, "x", 3L)))
                .hasFieldOrPropertyWithValue("code", "PAY_REFUND_EXCEPTION_NOT_FOUND");
        assertThatThrownBy(() -> service.resolveRefundException(new ResolveCommand(7L, null, "x", 3L)))
                .hasFieldOrPropertyWithValue("code", "PAY_REFUND_EXCEPTION_ACTION_INVALID");
    }

    @Test
    void markRequiresTheAttemptStillProcessing() {
        refunds.findAttempt("RA1").status = "SUCCEEDED";
        assertThatThrownBy(() -> service.resolveRefundException(new ResolveCommand(7L, Action.MARK_SUCCEEDED, "x", 3L)))
                .hasFieldOrPropertyWithValue("code", "PAY_REFUND_EXCEPTION_STATE");
        refunds.findAttempt("RA1").status = "PROCESSING";
        when(rows.resolve(anyLong(), anyInt(), anyString(), any(), anyLong(), any()))
                .thenReturn(0);
        assertThatThrownBy(() -> service.resolveRefundException(new ResolveCommand(7L, Action.MARK_FAILED, "x", 3L)))
                .hasFieldOrPropertyWithValue("code", "PAY_REFUND_EXCEPTION_STATE");
    }

    @Test
    void listMapsRowsAndOffersActionsOnlyWhileOpen() {
        RefundExceptionRow done = new RefundExceptionRow();
        done.id = 9L;
        done.refundNo = "RF2";
        done.type = "CHANNEL_ALREADY_REFUNDED";
        done.status = "RESOLVED";
        done.resolution = "AUTO";
        done.amount = BigDecimal.ONE;
        done.currency = "USD";
        when(rows.search(null, 20, 0)).thenReturn(List.of(row, done));
        when(rows.count(null)).thenReturn(2L);
        var page = service.listRefundExceptions(" ", null);
        assertThat(page.total()).isEqualTo(2);
        assertThat(page.items().get(0).allowedActions())
                .containsExactly(Action.RESUBMIT, Action.MARK_SUCCEEDED, Action.MARK_FAILED);
        assertThat(page.items().get(1).allowedActions()).isEmpty();
        assertThat(service.listRefundExceptions("OPEN", new PageQuery(1, 20)).items())
                .isEmpty();
    }
}
