package com.yuanyuan.notification.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.yuanyuan.events.trade.OrderRecallRefundRequired;
import com.yuanyuan.notification.api.NotificationSendApi;
import com.yuanyuan.notification.api.RecipientResolver;
import com.yuanyuan.notification.infrastructure.EventTemplateMappingMapper;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class RecallMailListenerTest {

    @Test
    void variablesCarryOnlyOrderRecallAndLink() {
        OrderRecallRefundRequired e = new OrderRecallRefundRequired(
                "e1",
                "O1",
                Instant.now(),
                7,
                1,
                List.of(9L),
                List.of(10L),
                "PRODUCT_RECALL",
                "RC1",
                "REPLACE",
                "Heater",
                "self.vsmall.2c");
        Map<String, String> v = RecallMailListener.variables(e, "https://www.example.com");
        assertThat(v)
                .containsEntry("orderNo", "O1")
                .containsEntry("recallTitle", "Heater")
                .containsEntry("remedyText", "a free replacement")
                .containsEntry("recallUrl", "https://www.example.com/recalls/RC1")
                .hasSize(5);
        assertThat(RecallMailListener.remedyText("REFUND")).isEqualTo("a full refund");
        assertThat(RecallMailListener.remedyText("REPAIR")).isEqualTo("a free repair");
        assertThat(RecallMailListener.remedyText(null)).isEqualTo("a refund");
    }

    /** 邮件与站内信各判各的：只开站内信时不查收件人、不发邮件（变更 iteration-5 #260）。 */
    @Test
    void inboxOnlyMappingStillSendsTheInboxMessage() {
        EventTemplateMappingMapper mappings = mock(EventTemplateMappingMapper.class);
        NotificationSendApi sender = mock(NotificationSendApi.class);
        RecipientResolver recipients = mock(RecipientResolver.class);
        when(mappings.templates(RecallMailListener.EVENT, "BUYER")).thenReturn(List.of());
        when(mappings.inboxEnabled(RecallMailListener.EVENT, "BUYER", RecallMailListener.TEMPLATE))
                .thenReturn(1);
        RecallMailListener listener = new RecallMailListener(mappings, sender, recipients, "https://www.example.com");

        listener.on(new OrderRecallRefundRequired(
                "e3",
                "O3",
                Instant.now(),
                7,
                1,
                List.of(9L),
                List.of(10L),
                "PRODUCT_RECALL",
                "RC1",
                "REFUND",
                "Heater",
                "self.vsmall.2c"));

        ArgumentCaptor<NotificationSendApi.SendNowCommand> sent =
                ArgumentCaptor.forClass(NotificationSendApi.SendNowCommand.class);
        verify(sender).sendForEvent(sent.capture());
        assertThat(sent.getValue().channel()).isEqualTo("INBOX");
        verifyNoInteractions(recipients);
    }

    @Test
    void legacyBlockEventHasNoRecallFields() {
        OrderRecallRefundRequired e = new OrderRecallRefundRequired(
                "e2",
                "O2",
                Instant.now(),
                7,
                1,
                List.of(),
                List.of(),
                "PRODUCT_BLOCKED",
                null,
                null,
                null,
                "self.vsmall.2c");
        assertThat(e.recallNo()).isNull();
        assertThat(e.remedy()).isNull();
    }
}
