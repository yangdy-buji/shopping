package com.yuanyuan.notification.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.Money;
import com.yuanyuan.events.aftersale.AftersaleCreated;
import com.yuanyuan.notification.api.NotificationSendApi;
import com.yuanyuan.notification.api.RecipientResolver;
import com.yuanyuan.notification.infrastructure.EventTemplateMappingMapper;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** 退回发件人邮件（变更 iteration-4 #392）：只对 RETURN_TO_SENDER 系统单发，变量只有单号与链接；映射停用或无收件人不发。 */
class AftersaleMailListenerTest {

    EventTemplateMappingMapper mappings = mock(EventTemplateMappingMapper.class);
    NotificationSendApi sender = mock(NotificationSendApi.class);
    RecipientResolver recipients = mock(RecipientResolver.class);
    AftersaleMailListener listener = new AftersaleMailListener(mappings, sender, recipients, "https://shop.test");

    static AftersaleCreated created(String trigger, long userId) {
        return new AftersaleCreated(
                "e1",
                "AS1",
                Instant.parse("2026-12-10T18:00:00Z"),
                "AS1",
                "S1",
                "P1",
                userId,
                1,
                "REFUND_ONLY_SHIPPED",
                "SYSTEM",
                trigger,
                "RETURN_TO_SENDER",
                Money.usd("10.00"),
                List.of(9L),
                null,
                "self.vsmall.2c");
    }

    @Test
    void returnToSenderMailCarriesOnlyNumbersAndLink() {
        when(mappings.templates("AftersaleCreated", "BUYER")).thenReturn(List.of(AftersaleMailListener.TEMPLATE));
        when(recipients.resolve(42L))
                .thenReturn(Optional.of(new RecipientResolver.Recipient(42L, "buyer@example.test", null, "en-US")));
        listener.on(created("RETURN_TO_SENDER", 42));
        ArgumentCaptor<NotificationSendApi.SendNowCommand> c =
                ArgumentCaptor.forClass(NotificationSendApi.SendNowCommand.class);
        verify(sender).sendForEvent(c.capture());
        assertThat(c.getValue().requestId()).isEqualTo("AFTERSALE_RETURNED_TO_SENDER:AS1");
        assertThat(c.getValue().variables())
                .containsOnlyKeys("orderNo", "aftersaleNo", "returnUrl")
                .containsEntry("returnUrl", "https://shop.test/returns/AS1");
    }

    @Test
    void otherTriggersDisabledMappingAndMissingRecipientSendNothing() {
        when(mappings.templates("AftersaleCreated", "BUYER")).thenReturn(List.of(AftersaleMailListener.TEMPLATE));
        listener.on(created("PACKAGE_LOST", 42));
        listener.on(created(null, 42));
        listener.on(created("RETURN_TO_SENDER", 0));
        when(recipients.resolve(43L)).thenReturn(Optional.empty());
        listener.on(created("RETURN_TO_SENDER", 43));
        when(mappings.templates("AftersaleCreated", "BUYER")).thenReturn(List.of());
        listener.on(created("RETURN_TO_SENDER", 42));
        verify(sender, never()).sendForEvent(any());
    }
}
