package com.yuanyuan.notification.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.channel.messaging.api.MessageChannel;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.events.cs.CaseReplied;
import com.yuanyuan.notification.api.NotificationSendApi;
import com.yuanyuan.notification.infrastructure.EventTemplateMappingMapper;
import com.yuanyuan.notification.infrastructure.InboxMapper;
import com.yuanyuan.notification.infrastructure.InboxMessageRow;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** 站内信（变更 iteration-4 #311–#313）：投递写表与链接白名单、事件映射门控、地址哈希按收件人身份。 */
class InboxTest {

    @Test
    void delivererWritesRowWithSafeLink() {
        InboxMapper mapper = mock(InboxMapper.class);
        IdGenerator ids = mock(IdGenerator.class);
        when(ids.nextId()).thenReturn(42L);
        InboxDeliverer d =
                new InboxDeliverer(mapper, ids, Clock.fixed(Instant.parse("2026-12-01T00:00:00Z"), ZoneOffset.UTC));
        d.deliver(new ChannelDeliverer.Delivery(
                MessageChannel.INBOX, "M1", "BUYER", 7, null, "Title", "Body", "TRANSACTIONAL", "/orders/S1"));
        ArgumentCaptor<InboxMessageRow> row = ArgumentCaptor.forClass(InboxMessageRow.class);
        verify(mapper).insertIgnore(row.capture());
        assertThat(row.getValue().messageNo).isEqualTo("M1");
        assertThat(row.getValue().recipientId).isEqualTo(7L);
        assertThat(row.getValue().link).isEqualTo("/orders/S1");
        assertThat(InboxDeliverer.safeLink("//evil.test/x")).isEmpty();
        assertThat(InboxDeliverer.safeLink("https://evil.test")).isEmpty();
        assertThat(InboxDeliverer.safeLink("/\\evil")).isEmpty();
        assertThat(InboxDeliverer.safeLink(null)).isEmpty();
    }

    @Test
    void listenerSendsOnlyWhenMappingHasInbox() {
        EventTemplateMappingMapper mappings = mock(EventTemplateMappingMapper.class);
        NotificationSendApi sender = mock(NotificationSendApi.class);
        when(sender.sendForEvent(any())).thenReturn(new NotificationSendApi.SendResult("M1", "SENT"));
        InboxListener l = new InboxListener(mappings, sender);
        CaseReplied e = new CaseReplied("e1", "CS1", Instant.now(), "CS1", "BUYER", 9, "WEB", 77, "self.vsmall.2c");

        when(mappings.inboxEnabled(eq("CaseReplied"), eq("BUYER"), anyString())).thenReturn(0);
        l.on(e);
        verify(sender, never()).sendForEvent(any());

        when(mappings.inboxEnabled(eq("CaseReplied"), eq("BUYER"), anyString())).thenReturn(1);
        l.on(e);
        ArgumentCaptor<NotificationSendApi.SendNowCommand> cmd =
                ArgumentCaptor.forClass(NotificationSendApi.SendNowCommand.class);
        verify(sender).sendForEvent(cmd.capture());
        assertThat(cmd.getValue().channel()).isEqualTo("INBOX");
        assertThat(cmd.getValue().recipientId()).isEqualTo(9L);
        assertThat(cmd.getValue().variables()).containsEntry("link", "/account/cases/CS1");
    }

    @Test
    void aftersaleStatusTextOnlyForBuyerFacingNodes() {
        assertThat(InboxListener.aftersaleStatus("WAIT_BUYER_RETURN")).contains("send the item back");
        assertThat(InboxListener.aftersaleStatus("INTERCEPTING")).isNull();
        assertThat(InboxListener.closeReason("PAY_TIMEOUT", false)).contains("in time");
        assertThat(InboxListener.closeReason("BUYER_CANCEL", true)).contains("refunded");
    }

    @Test
    void inboxAddressHashIsStableForRecipient() {
        assertThat(NotificationSendService.addressHash(MessageChannel.INBOX, "BUYER:9"))
                .isEqualTo(NotificationSendService.addressHash(MessageChannel.INBOX, " BUYER:9 "));
    }
}
