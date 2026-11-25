package com.yuanyuan.notification.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.channel.messaging.api.MessageChannel;
import com.yuanyuan.channel.messaging.api.MessageDispatcher;
import com.yuanyuan.channel.messaging.api.OutboundMessage;
import com.yuanyuan.channel.messaging.api.SendReceipt;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.crypto.AesGcmSecretCipher;
import com.yuanyuan.common.job.JobHeartbeat;
import com.yuanyuan.notification.api.NotificationSendApi.SendNowCommand;
import com.yuanyuan.notification.api.NotificationSendApi.SendOptions;
import com.yuanyuan.notification.api.RecipientResolver;
import com.yuanyuan.notification.infrastructure.EventTemplateMappingMapper;
import com.yuanyuan.notification.infrastructure.NotificationTemplateMapper;
import com.yuanyuan.notification.infrastructure.NotificationTemplateRow;
import com.yuanyuan.notification.infrastructure.SendLogMapper;
import com.yuanyuan.notification.infrastructure.SendLogRow;
import com.yuanyuan.notification.infrastructure.SuppressionMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** 发送选项：业务身份、语言、回信地址（b2b-#20）。 */
class SendOptionsTest {

    static final Instant NOW = Instant.parse("2026-11-24T10:00:00Z");
    static final String B2B = "self.voyageseek.2b";
    static final SendOptions ZH = new SendOptions(B2B, "zh-CN", "partners@voyageseekllc.com");

    final NotificationTemplateMapper templates = mock(NotificationTemplateMapper.class);
    final SendLogMapper logs = mock(SendLogMapper.class);
    final MessageDispatcher email = mock(MessageDispatcher.class);
    final SendPolicy policy = mock(SendPolicy.class);
    final SyncRetryPayloads payloads = mock(SyncRetryPayloads.class);
    final RecipientResolver resolver = mock(RecipientResolver.class);
    final EventTemplateMappingMapper mappings = mock(EventTemplateMappingMapper.class);

    final NotificationSendService service = new NotificationSendService(
            templates,
            logs,
            mock(SuppressionMapper.class),
            policy,
            mappings,
            List.of(new ExternalChannelDeliverer(email)),
            Clock.fixed(NOW, ZoneOffset.UTC),
            mock(PlatformTransactionManager.class),
            new NotificationSendMetrics(new SimpleMeterRegistry()),
            payloads);

    final List<NotificationTemplateRow> stored = new ArrayList<>();

    /** 联系人 id 与买家 id 相同（7）。 */
    final SendNowCommand contact =
            new SendNowCommand("IQ1", "T", "EMAIL", "B2B_CONTACT", 7L, "c@example.test", Map.of("no", "IQ1"));

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        stored.add(template("en-US", "Inquiry {{no}}"));
        stored.add(template("zh-CN", "询盘 {{no}}"));
        when(policy.evaluate(any(), any(), any(), any())).thenReturn(SendPolicy.Verdict.ALLOW);
        when(logs.update(any(), any())).thenReturn(1);
        when(email.dispatch(any())).thenReturn(new SendReceipt(MessageChannel.EMAIL, "smtp", "<1@test>"));
        // 列语言的查询（select locale）返回全部；取模板的查询按条件里的语言过滤
        when(templates.selectList(any())).thenAnswer(inv -> {
            QueryWrapper<NotificationTemplateRow> q = inv.getArgument(0);
            q.getSqlSegment();
            Collection<Object> values = q.getParamNameValuePairs().values();
            return q.getSqlSelect() != null
                    ? stored
                    : stored.stream().filter(t -> values.contains(t.locale)).toList();
        });
        ObjectProvider<RecipientResolver> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(resolver);
        service.setRecipients(provider);
        when(resolver.resolve(7L))
                .thenReturn(Optional.of(new RecipientResolver.Recipient(7L, "buyer@example.test", "", "zh-CN")));
    }

    @AfterEach
    void clearSync() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
        TransactionSynchronizationManager.setActualTransactionActive(false);
    }

    static NotificationTemplateRow template(String locale, String subject) {
        NotificationTemplateRow t = new NotificationTemplateRow();
        t.locale = locale;
        t.version = 1;
        t.category = "TRANSACTIONAL";
        t.subject = subject;
        t.body = "b";
        return t;
    }

    OutboundMessage sent() {
        ArgumentCaptor<OutboundMessage> m = ArgumentCaptor.forClass(OutboundMessage.class);
        verify(email).dispatch(m.capture());
        return m.getValue();
    }

    SendLogRow logged() {
        ArgumentCaptor<SendLogRow> r = ArgumentCaptor.forClass(SendLogRow.class);
        verify(logs).insert(r.capture());
        return r.getValue();
    }

    @Test
    void localeIsUsedDirectlyAndIdentityAndReplyToReachTheChannel() {
        assertThat(service.sendNow(contact, ZH).status()).isEqualTo("SENT");
        OutboundMessage m = sent();
        assertThat(m.subject()).isEqualTo("询盘 IQ1");
        assertThat(m.to()).isEqualTo("c@example.test");
        assertThat(m.bizIdentity()).isEqualTo(B2B);
        assertThat(m.headers()).isEqualTo(Map.of("Reply-To", "partners@voyageseekllc.com"));
        assertThat(logged().templateLocale).isEqualTo("zh-CN");
        verify(resolver, never()).resolve(anyLong());
    }

    @Test
    void anExplicitLocaleWinsOverTheRecipientsOwn() {
        SendNowCommand buyer = new SendNowCommand("R1", "T", "EMAIL", "BUYER", 7L, "b@example.test", Map.of());
        service.sendNow(buyer, SendOptions.of(null, "en-US"));
        assertThat(sent().subject()).isEqualTo("Inquiry ");
        verify(resolver, never()).resolve(anyLong());
    }

    @Test
    void aLocaleWithoutAnActiveVersionFallsBackToEnglish() {
        service.sendNow(contact, SendOptions.of(B2B, "fr-FR"));
        assertThat(sent().subject()).isEqualTo("Inquiry IQ1");
        assertThat(logged().templateLocale).isEqualTo("en-US");
        verify(resolver, never()).resolve(anyLong());
    }

    /** 没给语言也不把联系人 id 当用户 id：同 id 的买家语言是中文，联系人仍是英文。 */
    @Test
    void aContactIsNeverResolvedAsABuyerWithTheSameId() {
        service.sendNow(contact);
        assertThat(sent().subject()).isEqualTo("Inquiry IQ1");
        verify(resolver, never()).resolve(anyLong());
    }

    /** 零售不变：没有选项时按收件人语言选，没有身份与回信头。 */
    @Test
    void withoutOptionsABuyerIsStillResolvedAndNothingIsAdded() {
        service.sendNow(new SendNowCommand("R1", "T", "EMAIL", "BUYER", 7L, "b@example.test", Map.of("no", "R1")));
        OutboundMessage m = sent();
        assertThat(m.subject()).isEqualTo("询盘 R1");
        assertThat(m.bizIdentity()).isNull();
        assertThat(m.headers()).isEmpty();
        verify(resolver).resolve(7L);
    }

    @Test
    void replyToIsAddedToThePolicyHeadersAndOnlyForEmail() {
        when(policy.evaluate(any(), any(), any(), any()))
                .thenReturn(new SendPolicy.Verdict(null, null, null, Map.of("List-Unsubscribe", "<u>")));
        service.sendNow(contact, ZH);
        assertThat(sent().headers())
                .isEqualTo(Map.of("List-Unsubscribe", "<u>", "Reply-To", "partners@voyageseekllc.com"));
    }

    @Test
    void smsHasNoReplyToHeader() {
        service.sendNow(new SendNowCommand("S1", "T", "SMS", "B2B_CONTACT", 7L, "+14155550100", Map.of()), ZH);
        assertThat(sent().headers()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "not-an-email",
                "a@b",
                "a@example.com, b@example.com",
                "Partners <a@example.com>",
                "a@example.com\r\nBcc: x@example.com",
                "a@example.com\nx.com",
                "a@exa mple.com"
            })
    void aReplyToThatIsNotOneBareEmailIsRejectedBeforeAnySendLog(String replyTo) {
        SendOptions bad = new SendOptions(B2B, "en-US", replyTo);
        for (Runnable call :
                List.<Runnable>of(() -> service.sendNow(contact, bad), () -> service.sendForEvent(contact, bad))) {
            assertThatThrownBy(call::run)
                    .isInstanceOf(BizException.class)
                    .extracting(e -> ((BizException) e).code())
                    .isEqualTo(CommonError.COMMON_INVALID_ARGUMENT.code());
        }
        verify(logs, never()).insert(any(SendLogRow.class));
        verify(email, never()).dispatch(any());
    }

    @Test
    void surroundingBlanksAndLineBreaksAreDroppedAndBlankMeansNone() {
        assertThat(new SendOptions(" ", "", "\r\n")).isEqualTo(SendOptions.NONE);
        service.sendNow(contact, new SendOptions(B2B, "en-US", " partners@voyageseekllc.com\r\n"));
        assertThat(sent().headers()).containsEntry("Reply-To", "partners@voyageseekllc.com");
        assertThat(ZH.toString()).doesNotContain("partners@");
    }

    @Test
    void sendForEventCarriesTheOptions() {
        assertThat(service.sendForEvent(contact, ZH).status()).isEqualTo("SENT");
        OutboundMessage m = sent();
        assertThat(m.subject()).isEqualTo("询盘 IQ1");
        assertThat(m.bizIdentity()).isEqualTo(B2B);
        assertThat(m.headers()).containsKey("Reply-To");
    }

    @Test
    void insideATransactionTheOptionsSurviveUntilAfterCommit() {
        when(payloads.eligible(contact)).thenReturn(true);
        when(payloads.save(contact, ZH)).thenReturn(true);
        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);
        assertThat(service.sendForEvent(contact, ZH).status()).isEqualTo("PENDING");
        List<TransactionSynchronization> syncs = TransactionSynchronizationManager.getSynchronizations();
        clearSync();
        syncs.forEach(TransactionSynchronization::afterCommit);
        OutboundMessage m = sent();
        assertThat(m.subject()).isEqualTo("询盘 IQ1");
        assertThat(m.bizIdentity()).isEqualTo(B2B);
        verify(payloads).clear(contact);
    }

    /** 重发沿用占位时选定的语言（那时没有中文版本），身份与回信地址照旧。 */
    @Test
    void aRetryKeepsTheLocaleChosenAtTheFirstClaim() {
        SendLogRow pending = new SendLogRow();
        pending.id = 1L;
        pending.messageNo = "M1";
        pending.templateCode = "T";
        pending.templateVersion = 1;
        pending.templateLocale = "en-US";
        pending.status = "PENDING";
        pending.retryCount = 0;
        pending.updatedAt = LocalDateTime.ofInstant(NOW, ZoneOffset.UTC).minusHours(1);
        when(logs.selectOne(any())).thenReturn(pending);
        when(payloads.maxAttempts("T")).thenReturn(NotificationSendService.MAX_ATTEMPTS);
        assertThat(service.deliverDurable(contact, ZH).status()).isEqualTo("SENT");
        OutboundMessage m = sent();
        assertThat(m.subject()).isEqualTo("Inquiry IQ1");
        assertThat(m.bizIdentity()).isEqualTo(B2B);
        assertThat(m.headers()).containsKey("Reply-To");
    }

    // ---------------------------------------------------------------- 重投载荷

    final AesGcmSecretCipher cipher = new AesGcmSecretCipher(new byte[32]);
    final SyncRetryPayloads store = new SyncRetryPayloads(mock(JdbcClient.class), cipher, Clock.systemUTC());

    SyncRetryPayloads.Stored stored(byte[] plain) {
        return new SyncRetryPayloads.Stored("IQ1", "T", "EMAIL", "B2B_CONTACT", 7L, cipher.encrypt(plain));
    }

    @Test
    void thePayloadCarriesAllThreeOptions() throws Exception {
        SyncRetryPayloads.Stored s = stored(tools.jackson.databind.json.JsonMapper.builder()
                .build()
                .writeValueAsBytes(new SyncRetryPayloads.Plain("c@example.test", Map.of("no", "IQ1"), ZH)));
        assertThat(store.open(s)).isEqualTo(contact);
        assertThat(store.options(s)).contains(ZH);
    }

    @Test
    void anOldPayloadWithoutTheFieldsHasNoOptions() {
        SyncRetryPayloads.Stored s = stored(
                "{\"address\":\"c@example.test\",\"variables\":{\"no\":\"IQ1\"}}".getBytes(StandardCharsets.UTF_8));
        assertThat(store.open(s)).isEqualTo(contact);
        assertThat(store.options(s)).isEmpty();
    }

    /** 登录链接 30 分钟有效，不存令牌、不重投；其他 B2B 邮件照常重投。 */
    @Test
    void theLoginLinkIsTriedOnlyOnce() {
        assertThat(store.eligible(new SendNowCommand(
                        "L1", "B2B_LOGIN_LINK", "EMAIL", "B2B_CONTACT", 7L, "c@example.test", Map.of())))
                .isFalse();
        assertThat(store.eligible(new SendNowCommand(
                        "L1", "B2B_INQUIRY_CONFIRM", "EMAIL", "B2B_CONTACT", 7L, "c@example.test", Map.of())))
                .isTrue();
    }

    @Test
    void theRetryJobPassesTheOptionsOn() {
        SyncRetryPayloads due = mock(SyncRetryPayloads.class);
        NotificationSendService sender = mock(NotificationSendService.class);
        SyncRetryPayloads.Stored s = new SyncRetryPayloads.Stored("IQ1", "T", "EMAIL", "B2B_CONTACT", 7L, new byte[1]);
        when(due.expired(SyncSendRetryJob.BATCH)).thenReturn(List.of());
        when(due.due(SyncSendRetryJob.BATCH)).thenReturn(List.of(s));
        when(due.open(s)).thenReturn(contact);
        when(due.options(s)).thenReturn(Optional.of(ZH));
        new SyncSendRetryJob(due, sender, mock(JobHeartbeat.class)).run();
        verify(sender).deliverDurable(contact, ZH);
        verify(sender, never()).deliverDurable(any());
    }
}
