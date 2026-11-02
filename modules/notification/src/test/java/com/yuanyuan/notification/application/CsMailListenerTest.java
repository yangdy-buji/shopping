package com.yuanyuan.notification.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.event.ConsumedEventGuard;
import com.yuanyuan.events.cs.CaseCreated;
import com.yuanyuan.events.cs.CaseReplied;
import com.yuanyuan.events.cs.CaseResolved;
import com.yuanyuan.notification.api.NotificationSendApi;
import com.yuanyuan.notification.api.RecipientResolver;
import com.yuanyuan.notification.infrastructure.EventTemplateMappingMapper;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** 客服邮件：只发给事件里的买家请求方；CHAT 不发受理回执；撤回不发结案；邮件变量只有工单号与链接。 */
class CsMailListenerTest {

    static final Instant NOW = Instant.parse("2026-12-10T18:00:00Z");

    ConsumedEventGuard guard = mock(ConsumedEventGuard.class);
    EventTemplateMappingMapper mappings = mock(EventTemplateMappingMapper.class);
    NotificationSendApi sender = mock(NotificationSendApi.class);
    RecipientResolver recipients = mock(RecipientResolver.class);
    CsMailListener listener = new CsMailListener(guard, mappings, sender, recipients, "https://shop.test");

    @BeforeEach
    void setUp() {
        when(guard.firstTime(anyString(), anyString())).thenReturn(true);
        when(mappings.templates("CaseCreated", "BUYER")).thenReturn(List.of("CS_CASE_RECEIVED"));
        when(mappings.templates("CaseReplied", "BUYER")).thenReturn(List.of("CS_CASE_REPLIED"));
        when(mappings.templates("CaseResolved", "BUYER")).thenReturn(List.of("CS_CASE_RESOLVED"));
        when(recipients.resolve(42L))
                .thenReturn(Optional.of(new RecipientResolver.Recipient(42L, "buyer@example.test", null, "en-US")));
    }

    static CaseCreated created(String channel, String requesterType) {
        return new CaseCreated("e1", "CS1", NOW, "CS1", "INQUIRY", "OTHER", channel, requesterType, 42, "", 0, "P3");
    }

    @Test
    void receiptForWebInquiryOnly() {
        listener.on(created("WEB", "BUYER"));
        ArgumentCaptor<NotificationSendApi.SendNowCommand> c =
                ArgumentCaptor.forClass(NotificationSendApi.SendNowCommand.class);
        verify(sender).sendNow(c.capture());
        assertThat(c.getValue().templateCode()).isEqualTo("CS_CASE_RECEIVED");
        assertThat(c.getValue().recipientId()).isEqualTo(42L);
        assertThat(c.getValue().requestId()).isEqualTo("CS_CASE_RECEIVED:CS1");
        assertThat(c.getValue().variables())
                .containsOnlyKeys("caseNo", "caseUrl")
                .containsEntry("caseUrl", "https://shop.test/account/cases/CS1");
    }

    @Test
    void noReceiptForChatOrGuest() {
        listener.on(created("CHAT", "BUYER"));
        listener.on(created("WEB", "GUEST"));
        verify(sender, never()).sendNow(any());
    }

    @Test
    void replyMailPerReplyWithoutContent() {
        listener.on(new CaseReplied("e2", "CS1", NOW, "CS1", "BUYER", 42, "WEB", 777));
        ArgumentCaptor<NotificationSendApi.SendNowCommand> c =
                ArgumentCaptor.forClass(NotificationSendApi.SendNowCommand.class);
        verify(sender).sendNow(c.capture());
        assertThat(c.getValue().requestId()).isEqualTo("CS_CASE_REPLIED:777");
        assertThat(c.getValue().variables()).containsOnlyKeys("caseNo", "caseUrl");
        listener.on(new CaseReplied("e3", "CS2", NOW, "CS2", "RIGHTS_HOLDER", 0, "EMAIL", 778));
        verify(sender).sendNow(any());
    }

    @Test
    void resolvedMailSkipsWithdrawnAndDisabledMappingAndMissingRecipient() {
        listener.on(new CaseResolved("e4", "CS1", NOW, "CS1", "INQUIRY", 42, "BUYER", "ANSWERED", 10, 20, false));
        verify(sender).sendNow(any());
        listener.on(new CaseResolved("e5", "CS1", NOW, "CS1", "INQUIRY", 42, "BUYER", "WITHDRAWN", 10, 20, false));
        when(mappings.templates("CaseResolved", "BUYER")).thenReturn(List.of());
        listener.on(new CaseResolved("e6", "CS1", NOW, "CS1", "INQUIRY", 42, "BUYER", "ANSWERED", 10, 20, false));
        when(mappings.templates("CaseResolved", "BUYER")).thenReturn(List.of("CS_CASE_RESOLVED"));
        listener.on(new CaseResolved("e7", "CS9", NOW, "CS9", "INQUIRY", 43, "BUYER", "ANSWERED", 10, 20, false));
        verify(sender).sendNow(any());
    }

    @Test
    void duplicateEventIsIgnored() {
        when(guard.firstTime("dup", "notification.caseCreated")).thenReturn(false);
        listener.on(new CaseCreated("dup", "CS1", NOW, "CS1", "INQUIRY", "OTHER", "WEB", "BUYER", 42, "", 0, "P3"));
        when(guard.firstTime("dup2", "notification.caseReplied")).thenReturn(false);
        listener.on(new CaseReplied("dup2", "CS1", NOW, "CS1", "BUYER", 42, "WEB", 1));
        when(guard.firstTime("dup3", "notification.caseResolved")).thenReturn(false);
        listener.on(new CaseResolved("dup3", "CS1", NOW, "CS1", "INQUIRY", 42, "BUYER", "ANSWERED", 1, 2, false));
        verify(sender, never()).sendNow(any());
    }
}
