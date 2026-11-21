package com.yuanyuan.payment.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.yuanyuan.channel.payment.api.ChannelPaymentApi;
import com.yuanyuan.channel.payment.api.ChannelPaymentError;
import com.yuanyuan.common.BizException;
import com.yuanyuan.events.user.PrivacyRequestCreated;
import com.yuanyuan.payment.infrastructure.ChannelEventMapper;
import com.yuanyuan.payment.infrastructure.SavedMethodMapper;
import com.yuanyuan.payment.infrastructure.SavedMethodMapper.CustomerRow;
import com.yuanyuan.payment.infrastructure.SavedMethodMapper.SavedRow;
import com.yuanyuan.user.api.LegalHoldApi;
import com.yuanyuan.user.api.PrivacyTaskApi;
import com.yuanyuan.user.api.PrivacyTaskApi.PrivacyTaskReport;
import com.yuanyuan.user.api.PrivacyTaskApi.TaskAction;
import com.yuanyuan.user.api.PrivacyTaskApi.TaskStatus;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

/**
 * 支付模块的隐私处理器（一期收尾切片 F，变更 iteration-4 #398、#399，检查表 D2）：删除时先在渠道解除已保存的卡、再删本地记录与去标识渠道客户，
 * 解除失败回执 FAILED（本地不动，后台重试可重跑）；法律保留跳过；导出回执已保存的卡张数。
 */
class PaymentPrivacyHandlerTest {

    final SavedMethodMapper rows = mock(SavedMethodMapper.class);
    final ChannelPaymentApi channels = mock(ChannelPaymentApi.class);
    final PrivacyTaskApi tasks = mock(PrivacyTaskApi.class);
    final LegalHoldApi holds = mock(LegalHoldApi.class);
    PaymentPrivacyHandler handler;

    @BeforeEach
    void setUp() {
        PlatformTransactionManager tm = mock(PlatformTransactionManager.class);
        when(tm.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        AtomicLong ids = new AtomicLong(10);
        PaySupport s = new PaySupport(
                ids::incrementAndGet,
                Clock.fixed(Instant.parse("2026-11-23T10:00:00Z"), ZoneOffset.UTC),
                e -> {},
                mock(ChannelEventMapper.class),
                tm);
        handler = new PaymentPrivacyHandler(s, rows, channels, tasks, holds);
    }

    static PrivacyRequestCreated event(String action, long userId, List<String> modules) {
        return new PrivacyRequestCreated(
                "evt1", "PR1", Instant.now(), "PR1", "DELETE", action, userId, null, null, modules, null);
    }

    static SavedRow saved(long id, String status) {
        SavedRow r = new SavedRow();
        r.id = id;
        r.payerType = "BUYER";
        r.userId = 42L;
        r.provider = "stripe";
        r.channelPmId = "pm_" + id;
        r.status = status;
        return r;
    }

    static CustomerRow customer(long id) {
        CustomerRow c = new CustomerRow();
        c.id = id;
        c.userId = 42L;
        c.provider = "stripe";
        c.channelCustomerId = "cus_" + id;
        return c;
    }

    PrivacyTaskReport report() {
        ArgumentCaptor<PrivacyTaskReport> c = ArgumentCaptor.forClass(PrivacyTaskReport.class);
        verify(tasks).reportTask(c.capture());
        return c.getValue();
    }

    @Test
    void deleteDetachesActiveCardsDeletesThemAndDeidentifiesTheCustomer() {
        when(rows.allOf("BUYER", 42L)).thenReturn(List.of(saved(1, "ACTIVE"), saved(2, "DETACHED")));
        when(rows.deleteSaved(anyLong())).thenReturn(1);
        when(rows.customersOf("BUYER", 42L)).thenReturn(List.of(customer(7)));
        when(rows.eraseCustomer(eq(7L), any())).thenReturn(1);

        handler.on(event("DELETE", 42L, List.of("user", "payment")));

        verify(channels).detachPaymentMethod("stripe", "pm_1");
        verify(channels, never()).detachPaymentMethod("stripe", "pm_2");
        verify(rows).deleteSaved(1L);
        verify(rows).deleteSaved(2L);
        verify(rows).eraseCustomer(eq(7L), any());
        PrivacyTaskReport r = report();
        assertThat(r.module()).isEqualTo("payment");
        assertThat(r.action()).isEqualTo(TaskAction.DELETE);
        assertThat(r.status()).isEqualTo(TaskStatus.DONE);
        assertThat(r.affectedRows()).isEqualTo(3);
        assertThat(r.retainedReason()).isEqualTo(PaymentPrivacyHandler.RETAINED);
    }

    @Test
    void aFailedDetachReportsFailedAndKeepsTheLocalRowsForRetry() {
        when(rows.allOf("BUYER", 42L)).thenReturn(List.of(saved(1, "ACTIVE"), saved(3, "ACTIVE")));
        when(rows.deleteSaved(anyLong())).thenReturn(1);
        doThrow(new BizException(ChannelPaymentError.CHANNEL_PAYMENT_UNAVAILABLE))
                .when(channels)
                .detachPaymentMethod("stripe", "pm_1");

        handler.on(event("DELETE", 42L, List.of("payment")));

        verify(rows, never()).deleteSaved(1L);
        verify(rows).deleteSaved(3L);
        verify(rows, never()).eraseCustomer(anyLong(), any());
        PrivacyTaskReport r = report();
        assertThat(r.status()).isEqualTo(TaskStatus.FAILED);
        assertThat(r.error()).contains("1").doesNotContain("pm_1");
    }

    @Test
    void legalHoldKeepsEverything() {
        when(holds.isHeld(LegalHoldApi.SCOPE_USER, "42")).thenReturn(true);
        handler.on(event("DELETE", 42L, List.of("payment")));
        verifyNoInteractions(channels);
        verify(rows, never()).allOf(anyString(), anyLong());
        PrivacyTaskReport r = report();
        assertThat(r.status()).isEqualTo(TaskStatus.DONE);
        assertThat(r.retainedReason()).contains(PaymentPrivacyHandler.HELD);
    }

    @Test
    void exportReportsTheNumberOfSavedCards() {
        when(rows.active("BUYER", 42L)).thenReturn(List.of(saved(1, "ACTIVE"), saved(2, "ACTIVE")));
        handler.on(event("EXPORT", 42L, List.of("payment")));
        PrivacyTaskReport r = report();
        assertThat(r.action()).isEqualTo(TaskAction.EXPORT);
        assertThat(r.status()).isEqualTo(TaskStatus.DONE);
        assertThat(r.affectedRows()).isEqualTo(2);
        verifyNoInteractions(channels);
    }

    @Test
    void guestsAndOtherModulesAreIgnoredOrTriviallyDone() {
        handler.on(event("DELETE", 42L, List.of("user", "cs")));
        verifyNoInteractions(tasks, channels, rows);

        handler.on(event("DELETE", 0L, List.of("payment")));
        verifyNoInteractions(channels, rows);
        PrivacyTaskReport r = report();
        assertThat(r.status()).isEqualTo(TaskStatus.DONE);
        assertThat(r.affectedRows()).isZero();
    }
}
