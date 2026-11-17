package com.yuanyuan.notification.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.Money;
import com.yuanyuan.events.cs.CompensationApproved;
import com.yuanyuan.notification.api.NotificationSendApi;
import com.yuanyuan.notification.api.RecipientResolver;
import com.yuanyuan.notification.infrastructure.EventTemplateMappingMapper;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** 赔付通过通知（变更 iteration-5 #182）：赔付券说已到账、人工打款说已批准；变量不含个人信息。 */
class CompensationMailListenerTest {

    EventTemplateMappingMapper mappings = mock(EventTemplateMappingMapper.class);
    NotificationSendApi sender = mock(NotificationSendApi.class);
    RecipientResolver recipients = mock(RecipientResolver.class);
    CompensationMailListener listener = new CompensationMailListener(mappings, sender, recipients, "https://shop.test");
    InboxListener inbox = new InboxListener(mappings, sender);

    static CompensationApproved approved(long userId, String method) {
        return new CompensationApproved(
                "e1",
                "CP1",
                Instant.parse("2026-12-10T18:00:00Z"),
                "CP1",
                "GOODWILL",
                userId,
                Money.usd("25.00"),
                "PLATFORM",
                method,
                "self.vsmall.2c");
    }

    NotificationSendApi.SendNowCommand sent() {
        ArgumentCaptor<NotificationSendApi.SendNowCommand> c =
                ArgumentCaptor.forClass(NotificationSendApi.SendNowCommand.class);
        verify(sender).sendForEvent(c.capture());
        return c.getValue();
    }

    void mapped() {
        when(mappings.templates("CompensationApproved", "BUYER"))
                .thenReturn(
                        List.of(CompensationMailListener.COUPON_TEMPLATE, CompensationMailListener.MANUAL_TEMPLATE));
        when(recipients.resolve(42L))
                .thenReturn(Optional.of(new RecipientResolver.Recipient(42L, "buyer@example.test", null, "en-US")));
    }

    @Test
    void couponCompensationSendsTheIssuedMailWithCouponsLink() {
        mapped();
        listener.on(approved(42L, "COUPON"));
        NotificationSendApi.SendNowCommand c = sent();
        assertThat(c.requestId()).isEqualTo("COMPENSATION_COUPON_ISSUED:CP1");
        assertThat(c.templateCode()).isEqualTo("COMPENSATION_COUPON_ISSUED");
        assertThat(c.channel()).isEqualTo("EMAIL");
        assertThat(c.variables())
                .containsOnlyKeys("amount", "compensationNo", "couponsUrl")
                .containsEntry("amount", "$25.00")
                .containsEntry("couponsUrl", "https://shop.test/account/coupons");
    }

    @Test
    void manualPayoutSendsTheApprovedMailWithoutCouponWording() {
        mapped();
        listener.on(approved(42L, "MANUAL_PAYOUT"));
        NotificationSendApi.SendNowCommand c = sent();
        assertThat(c.templateCode()).isEqualTo("COMPENSATION_APPROVED");
        assertThat(c.variables()).containsOnlyKeys("amount", "compensationNo");
    }

    @Test
    void disabledMappingOrMissingRecipientSendsNothing() {
        when(mappings.templates("CompensationApproved", "BUYER")).thenReturn(List.of());
        listener.on(approved(42L, "COUPON"));
        mapped();
        when(recipients.resolve(42L)).thenReturn(Optional.empty());
        listener.on(approved(42L, "COUPON"));
        listener.on(approved(0L, "COUPON"));
        verify(sender, never()).sendForEvent(any());
    }

    @Test
    void inboxMessageLinksToCouponsForCouponCompensation() {
        when(mappings.inboxEnabled("CompensationApproved", "BUYER", "COMPENSATION_COUPON_ISSUED"))
                .thenReturn(1);
        when(sender.sendForEvent(any())).thenReturn(mock(NotificationSendApi.SendResult.class));
        inbox.on(approved(42L, "COUPON"));
        NotificationSendApi.SendNowCommand c = sent();
        assertThat(c.channel()).isEqualTo("INBOX");
        assertThat(c.requestId()).isEqualTo("INBOX:COMPENSATION_COUPON_ISSUED:CP1");
        assertThat(c.variables()).containsEntry("link", "/account/coupons");
    }
}
