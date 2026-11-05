package com.yuanyuan.notification.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.yuanyuan.channel.messaging.api.ChannelTemporaryException;
import com.yuanyuan.channel.messaging.api.MessageChannel;
import com.yuanyuan.channel.messaging.api.MessageDispatcher;
import com.yuanyuan.channel.messaging.api.MessagingError;
import com.yuanyuan.channel.messaging.api.OutboundMessage;
import com.yuanyuan.channel.messaging.api.SendReceipt;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.notification.api.NotificationError;
import com.yuanyuan.notification.api.NotificationSendApi.SendNowCommand;
import com.yuanyuan.notification.api.NotificationSendApi.SendResult;
import com.yuanyuan.notification.infrastructure.NotificationTemplateMapper;
import com.yuanyuan.notification.infrastructure.NotificationTemplateRow;
import com.yuanyuan.notification.infrastructure.SendLogMapper;
import com.yuanyuan.notification.infrastructure.SendLogRow;
import com.yuanyuan.notification.infrastructure.SuppressionMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** 发送日志幂等与事务边界（review 跟进 C，变更 iteration-4 #190）。 */
class NotificationSendServiceTest {

    static final Instant NOW = Instant.parse("2026-11-02T10:00:00Z");
    static final LocalDateTime NOW_UTC = LocalDateTime.ofInstant(NOW, ZoneOffset.UTC);

    NotificationTemplateMapper templates = mock(NotificationTemplateMapper.class);
    SendLogMapper logs = mock(SendLogMapper.class);
    SuppressionMapper suppression = mock(SuppressionMapper.class);
    MessageDispatcher email = mock(MessageDispatcher.class);
    SendPolicy policy = mock(SendPolicy.class);
    final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    final SyncRetryPayloads payloads = mock(SyncRetryPayloads.class);

    NotificationSendService service = new NotificationSendService(
            templates,
            logs,
            suppression,
            policy,
            mock(com.yuanyuan.notification.infrastructure.EventTemplateMappingMapper.class),
            List.of(new ExternalChannelDeliverer(email)),
            Clock.fixed(NOW, ZoneOffset.UTC),
            mock(PlatformTransactionManager.class),
            new NotificationSendMetrics(meters),
            payloads);

    SendNowCommand cmd = new SendNowCommand("R1", "AUTH_OTP", "EMAIL", "BUYER", 7L, "a@example.com", Map.of());

    @BeforeEach
    void setUp() {
        when(policy.evaluate(any(), any(), any(), any())).thenReturn(SendPolicy.Verdict.ALLOW);
        NotificationTemplateRow tpl = new NotificationTemplateRow();
        tpl.version = 3;
        tpl.subject = "s";
        tpl.body = "b";
        when(templates.selectList(any())).thenReturn(List.of(tpl));
        when(email.dispatch(any())).thenReturn(new SendReceipt(MessageChannel.EMAIL, "test", "<1@test>"));
        when(logs.update(any(), any())).thenReturn(1);
    }

    @AfterEach
    void clearSync() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
        TransactionSynchronizationManager.setActualTransactionActive(false);
    }

    @Test
    void firstSendClaimsThenSendsAndRecordsSent() {
        SendResult r = service.sendNow(cmd);
        assertThat(r.status()).isEqualTo("SENT");
        verify(logs).insert(any(SendLogRow.class));
        verify(email).dispatch(any());
        verify(logs).update(any(), any());
    }

    @Test
    void existingResultIsReturnedWithoutSending() {
        when(logs.selectOne(any())).thenReturn(row("SENT", NOW_UTC, 0));
        assertThat(service.sendNow(cmd).status()).isEqualTo("SENT");
        when(logs.selectOne(any())).thenReturn(row("FAILED", NOW_UTC, 0));
        assertThat(service.sendNow(cmd).status()).isEqualTo("FAILED");
        verify(email, never()).dispatch(any());
    }

    @Test
    void freshPendingIsInFlightAndNotSentAgain() {
        when(logs.selectOne(any())).thenReturn(row("PENDING", NOW_UTC.minusSeconds(30), 0));
        assertThat(service.sendNow(cmd).status()).isEqualTo("PENDING");
        verify(email, never()).dispatch(any());
        verify(logs, never()).update(any(), any());
    }

    @Test
    void stalePendingIsReclaimedAndResent() {
        when(logs.selectOne(any())).thenReturn(row("PENDING", NOW_UTC.minusMinutes(10), 1));
        assertThat(service.sendNow(cmd).status()).isEqualTo("SENT");
        verify(email).dispatch(any());
        verify(logs, times(2)).update(any(), any()); // 占用 + 回写
    }

    @Test
    void stalePendingLostToAConcurrentReclaimIsNotSent() {
        when(logs.selectOne(any())).thenReturn(row("PENDING", NOW_UTC.minusMinutes(10), 1));
        when(logs.update(any(), any())).thenReturn(0);
        assertThat(service.sendNow(cmd).status()).isEqualTo("PENDING");
        verify(email, never()).dispatch(any());
    }

    @Test
    void exhaustedAttemptsBecomeFailed() {
        when(logs.selectOne(any()))
                .thenReturn(row("PENDING", NOW_UTC.minusHours(2), NotificationSendService.MAX_ATTEMPTS - 1));
        assertThat(service.sendNow(cmd).status()).isEqualTo("FAILED");
        verify(email, never()).dispatch(any());
        assertThat(failed("retry_exhausted")).isEqualTo(1.0);
    }

    double failed(String reason) {
        return meters.get("shop.notification.send.failed")
                .tag("reason", reason)
                .counter()
                .count();
    }

    // ---------------------------------------------------------------- 重投（变更 iteration-5 #302）

    @Test
    void backoffDoublesFromTwoMinutesUpToAnHour() {
        assertThat(java.util.stream.IntStream.range(0, NotificationSendService.MAX_ATTEMPTS - 1)
                        .mapToLong(i -> NotificationSendService.backoff(i).toMinutes())
                        .boxed()
                        .toList())
                .containsExactly(2L, 4L, 8L, 16L, 32L, 60L, 60L);
        assertThat(NotificationSendService.backoff(40)).isEqualTo(NotificationSendService.MAX_BACKOFF);
    }

    @Test
    void forEventTemporaryFailurePropagatesAndKeepsTheClaim() {
        when(email.dispatch(any()))
                .thenThrow(new ChannelTemporaryException(MessagingError.CHANNEL_EMAIL_UNAVAILABLE, "smtp 421"));
        assertThatThrownBy(() -> service.sendForEvent(cmd)).isInstanceOf(ChannelTemporaryException.class);
        verify(logs, never()).update(any(), any());
        assertThat(failed("sync_temporary")).isZero();
    }

    /** 回归：没到期时若正常返回，监听器结束、事件被标记完成，邮件永远停在 PENDING（修复前只重试 1 次就断链）。 */
    @Test
    void forEventNotYetDueKeepsTheEventIncomplete() {
        when(logs.selectOne(any())).thenReturn(row("PENDING", NOW_UTC.minusMinutes(3), 1));
        assertThatThrownBy(() -> service.sendForEvent(cmd)).isInstanceOf(NotificationRetryLaterException.class);
        verify(email, never()).dispatch(any());
        verify(logs, never()).update(any(), any());
    }

    @Test
    void forEventLostReclaimKeepsTheEventIncomplete() {
        when(logs.selectOne(any())).thenReturn(row("PENDING", NOW_UTC.minusMinutes(10), 1));
        when(logs.update(any(), any())).thenReturn(0);
        assertThatThrownBy(() -> service.sendForEvent(cmd)).isInstanceOf(NotificationRetryLaterException.class);
        verify(email, never()).dispatch(any());
    }

    /** 回归：同一请求号的两个事件并发（OrderPaid 与 PaySucceeded），后到的等先到的结果，事件正常完成，不多等一轮补投。 */
    @Test
    void forEventWaitsForAConcurrentSenderAndReturnsItsResult() {
        when(logs.selectOne(any()))
                .thenReturn(row("PENDING", NOW_UTC.minusSeconds(1), 0))
                .thenReturn(row("PENDING", NOW_UTC.minusSeconds(1), 0))
                .thenReturn(row("SENT", NOW_UTC, 0));
        assertThat(service.sendForEvent(cmd).status()).isEqualTo("SENT");
        verify(email, never()).dispatch(any());
    }

    @Test
    void forEventGivesUpWaitingWhenTheOtherSenderHasNoResult() {
        service.inFlightWait = java.time.Duration.ofMillis(300);
        when(logs.selectOne(any())).thenReturn(row("PENDING", NOW_UTC.minusNanos(1_000_000), 0));
        assertThatThrownBy(() -> service.sendForEvent(cmd)).isInstanceOf(NotificationRetryLaterException.class);
        verify(email, never()).dispatch(any());
    }

    @Test
    void forEventDueIsResentOnce() {
        when(logs.selectOne(any())).thenReturn(row("PENDING", NOW_UTC.minusMinutes(5), 1));
        assertThat(service.sendForEvent(cmd).status()).isEqualTo("SENT");
        verify(email).dispatch(any());
    }

    @Test
    void forEventExhaustedEndsNormallySoTheEventCompletes() {
        when(logs.selectOne(any()))
                .thenReturn(row("PENDING", NOW_UTC.minusHours(2), NotificationSendService.MAX_ATTEMPTS - 1));
        assertThat(service.sendForEvent(cmd).status()).isEqualTo("FAILED");
        verify(email, never()).dispatch(any());
        assertThat(failed("retry_exhausted")).isEqualTo(1.0);
    }

    @Test
    void forEventFinishedRowIsReturnedWithoutSending() {
        when(logs.selectOne(any())).thenReturn(row("SENT", NOW_UTC.minusMinutes(1), 0));
        assertThat(service.sendForEvent(cmd).status()).isEqualTo("SENT");
        verify(email, never()).dispatch(any());
    }

    @Test
    void forEventInsideATransactionFallsBackToAfterCommit() {
        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);
        assertThat(service.sendForEvent(cmd).status()).isEqualTo("PENDING");
        verify(email, never()).dispatch(any());
    }

    @Test
    void syncTemporaryFailureIsRecordedAsFailedAndCounted() {
        when(email.dispatch(any()))
                .thenThrow(new ChannelTemporaryException(MessagingError.CHANNEL_EMAIL_UNAVAILABLE, "smtp 421"));
        assertThat(service.sendNow(cmd).status()).isEqualTo("FAILED");
        verify(logs).update(any(), any());
        assertThat(failed("sync_temporary")).isEqualTo(1.0);
    }

    @Test
    void channelRejectionIsTerminalButTransientFailurePropagatesAndKeepsTheClaim() {
        when(email.dispatch(any())).thenThrow(new BizException(CommonError.COMMON_INVALID_ARGUMENT));
        assertThat(service.sendNow(cmd).status()).isEqualTo("FAILED");

        org.mockito.Mockito.doThrow(new IllegalStateException("timeout"))
                .when(email)
                .dispatch(any());
        assertThatThrownBy(() -> service.sendNow(
                        new SendNowCommand("R2", "AUTH_OTP", "EMAIL", "BUYER", 7L, "a@example.com", Map.of())))
                .isInstanceOf(IllegalStateException.class);
        verify(logs, times(1)).update(any(), any()); // 只有第一封回写了 FAILED，第二封保持 PENDING
    }

    @Test
    void insideATransactionSendsOnlyAfterCommitAndOnlyOnce() {
        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);
        assertThat(service.sendNow(cmd).status()).isEqualTo("PENDING");
        verify(email, never()).dispatch(any());
        verify(logs, never()).insert(any(SendLogRow.class));

        List<TransactionSynchronization> syncs = TransactionSynchronizationManager.getSynchronizations();
        TransactionSynchronizationManager.clearSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(false);
        syncs.forEach(TransactionSynchronization::afterCommit);
        syncs.forEach(s -> s.afterCompletion(TransactionSynchronization.STATUS_COMMITTED));
        verify(email, times(1)).dispatch(any());
    }

    @Test
    void insideARolledBackTransactionNothingIsSent() {
        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);
        service.sendNow(cmd);
        List<TransactionSynchronization> syncs = TransactionSynchronizationManager.getSynchronizations();
        TransactionSynchronizationManager.clearSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(false);
        syncs.forEach(s -> s.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));
        verify(email, never()).dispatch(any());
        verify(logs, never()).insert(any(SendLogRow.class));
    }

    @Test
    void registeredDuringAfterCommitStillSendsOnCompletion() {
        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);
        service.sendNow(cmd);
        List<TransactionSynchronization> syncs = TransactionSynchronizationManager.getSynchronizations();
        TransactionSynchronizationManager.clearSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(false);
        // 在别的回调的 afterCommit 阶段登记：只收到 afterCompletion
        syncs.forEach(s -> s.afterCompletion(TransactionSynchronization.STATUS_COMMITTED));
        verify(email, times(1)).dispatch(any());
    }

    // ---------------------------------------------------------------- 渠道分派（消息渠道 SPI，变更 iteration-4 #222）

    @Test
    void emailIsDispatchedThroughTheMessagingRouterWithItsChannel() {
        service.sendNow(cmd);
        ArgumentCaptor<OutboundMessage> m = ArgumentCaptor.forClass(OutboundMessage.class);
        verify(email).dispatch(m.capture());
        assertThat(m.getValue().channel()).isEqualTo(MessageChannel.EMAIL);
        assertThat(m.getValue().to()).isEqualTo("a@example.com");
        assertThat(m.getValue().subject()).isEqualTo("s");
        assertThat(m.getValue().textBody()).isEqualTo("b");
    }

    @Test
    void smsWithoutAProviderIsRecordedAsFailedNotSilentlyDropped() {
        when(email.dispatch(any())).thenThrow(new BizException(MessagingError.CHANNEL_MESSAGING_NO_PROVIDER));
        SendResult r =
                service.sendNow(new SendNowCommand("R3", "AUTH_OTP", "SMS", "BUYER", 7L, "+14155550100", Map.of()));
        assertThat(r.status()).isEqualTo("FAILED");
        ArgumentCaptor<OutboundMessage> m = ArgumentCaptor.forClass(OutboundMessage.class);
        verify(email).dispatch(m.capture());
        assertThat(m.getValue().channel()).isEqualTo(MessageChannel.SMS);
        verify(logs).insert(any(SendLogRow.class));
        assertThat(lastUpdateValues()).contains("FAILED", "CHANNEL_MESSAGING_NO_PROVIDER");
    }

    @Test
    void inboxHasNoDelivererYetAndIsRecordedAsFailed() {
        SendResult r = service.sendNow(new SendNowCommand("R4", "AUTH_OTP", "INBOX", "BUYER", 7L, "", Map.of()));
        assertThat(r.status()).isEqualTo("FAILED");
        verify(email, never()).dispatch(any());
        assertThat(lastUpdateValues()).contains("FAILED", NotificationError.NOTIFY_CHANNEL_NOT_SUPPORTED.code());
    }

    @Test
    void unknownChannelIsRejectedBeforeAnySendLog() {
        assertThatThrownBy(
                        () -> service.sendNow(new SendNowCommand("R5", "AUTH_OTP", "PUSH", "BUYER", 7L, "x", Map.of())))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).code())
                .isEqualTo(NotificationError.NOTIFY_CHANNEL_NOT_SUPPORTED.code());
        verify(logs, never()).insert(any(SendLogRow.class));
        verify(email, never()).dispatch(any());
    }

    @Test
    void addressHashNormalisesEmailButNotOtherChannels() {
        assertThat(NotificationSendService.addressHash(MessageChannel.EMAIL, " A@Example.com "))
                .isEqualTo(NotificationSendService.addressHash(MessageChannel.EMAIL, "a@example.com"));
        assertThat(NotificationSendService.addressHash(MessageChannel.SMS, " +14155550100 "))
                .isEqualTo(NotificationSendService.addressHash(MessageChannel.SMS, "+14155550100"));
    }

    /** 合规关口（变更 iteration-5 #153）：拦截时不调渠道、记终态与错误码。 */
    @Test
    void blockedByPolicyDoesNotReachTheChannel() {
        when(policy.evaluate(any(), any(), any(), any())).thenReturn(SendPolicy.Verdict.suppressed("NOTIFY_X"));
        assertThat(service.deliver(cmd, NotificationSendService.Mode.ONCE).status())
                .isEqualTo("SUPPRESSED");
        verify(email, never()).dispatch(any());
    }

    /** 页脚追加到正文、退订头与营销标记传给渠道。 */
    @Test
    void policyFooterAndHeadersReachTheChannel() {
        NotificationTemplateRow marketing = new NotificationTemplateRow();
        marketing.templateCode = "ABANDONED_CART";
        marketing.channel = "EMAIL";
        marketing.category = "MARKETING";
        marketing.subject = "Cart";
        marketing.body = "Body";
        marketing.version = 1;
        when(templates.selectList(any())).thenReturn(List.of(marketing));
        when(policy.evaluate(any(), any(), any(), any()))
                .thenReturn(new SendPolicy.Verdict(null, null, "Footer", Map.of("List-Unsubscribe", "<u>")));
        when(email.dispatch(any())).thenReturn(new SendReceipt(MessageChannel.EMAIL, "smtp", "<1>"));
        service.deliver(cmd, NotificationSendService.Mode.ONCE);
        ArgumentCaptor<OutboundMessage> sent = ArgumentCaptor.forClass(OutboundMessage.class);
        verify(email).dispatch(sent.capture());
        assertThat(sent.getValue().textBody()).isEqualTo("Body\n\nFooter");
        assertThat(sent.getValue().headers()).containsEntry("List-Unsubscribe", "<u>");
        assertThat(sent.getValue().promotional()).isTrue();
    }

    @Test
    void overlappingDeliverersAreRejectedAtStartup() {
        assertThatThrownBy(() -> new NotificationSendService(
                        templates,
                        logs,
                        suppression,
                        policy,
                        mock(com.yuanyuan.notification.infrastructure.EventTemplateMappingMapper.class),
                        List.of(new ExternalChannelDeliverer(email), new ExternalChannelDeliverer(email)),
                        Clock.fixed(NOW, ZoneOffset.UTC),
                        mock(PlatformTransactionManager.class),
                        NotificationSendMetrics.noop(),
                        payloads))
                .isInstanceOf(IllegalStateException.class);
    }

    @SuppressWarnings("unchecked")
    private java.util.Collection<Object> lastUpdateValues() {
        ArgumentCaptor<UpdateWrapper<SendLogRow>> w = ArgumentCaptor.forClass(UpdateWrapper.class);
        verify(logs, org.mockito.Mockito.atLeastOnce()).update(any(), w.capture());
        return w.getValue().getParamNameValuePairs().values();
    }

    private static SendLogRow row(String status, LocalDateTime updatedAt, int retries) {
        SendLogRow r = new SendLogRow();
        r.id = 1L;
        r.messageNo = "M1";
        r.templateCode = "AUTH_OTP";
        r.templateVersion = 3;
        r.status = status;
        r.retryCount = retries;
        r.updatedAt = updatedAt;
        return r;
    }
}
