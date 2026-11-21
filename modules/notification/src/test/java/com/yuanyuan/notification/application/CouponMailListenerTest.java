package com.yuanyuan.notification.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.Money;
import com.yuanyuan.events.promotion.CouponIssued;
import com.yuanyuan.notification.api.NotificationSendApi;
import com.yuanyuan.notification.api.RecipientResolver;
import com.yuanyuan.notification.infrastructure.EventTemplateMappingMapper;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** 赔付券退款补发通知（变更 iteration-4 #407）：只对 reason = REFUND_REISSUE 发，邮件与站内信共用金额、有效期、售后单号变量。 */
class CouponMailListenerTest {

    EventTemplateMappingMapper mappings = mock(EventTemplateMappingMapper.class);
    NotificationSendApi sender = mock(NotificationSendApi.class);
    RecipientResolver recipients = mock(RecipientResolver.class);
    CouponMailListener listener = new CouponMailListener(mappings, sender, recipients, "https://shop.test");
    InboxListener inbox = new InboxListener(mappings, sender);

    static CouponIssued issued(String reason, String refNo) {
        return new CouponIssued(
                "e1",
                "77",
                Instant.parse("2026-12-10T18:00:00Z"),
                77L,
                1L,
                42L,
                "COMPENSATION",
                "COMPENSATION",
                "Goodwill credit",
                Money.usd("4.00"),
                null,
                null,
                Instant.parse("2027-03-10T07:59:59Z"),
                true,
                reason,
                refNo,
                null);
    }

    @Test
    void refundReissueSendsTransactionalMailWithAmountValidityAndLink() {
        when(mappings.templates("CouponIssued", "BUYER")).thenReturn(List.of(CouponMailListener.TEMPLATE));
        when(recipients.resolve(42L))
                .thenReturn(Optional.of(new RecipientResolver.Recipient(42L, "buyer@example.test", null, "en-US")));
        listener.on(issued(CouponIssued.REFUND_REISSUE, "AS9"));
        ArgumentCaptor<NotificationSendApi.SendNowCommand> c =
                ArgumentCaptor.forClass(NotificationSendApi.SendNowCommand.class);
        verify(sender).sendForEvent(c.capture());
        assertThat(c.getValue().requestId()).isEqualTo("COUPON_REFUND_REISSUED:77");
        assertThat(c.getValue().templateCode()).isEqualTo("COUPON_REFUND_REISSUED");
        assertThat(c.getValue().channel()).isEqualTo("EMAIL");
        assertThat(c.getValue().variables())
                .containsOnlyKeys("amount", "validTo", "aftersaleNo", "couponsUrl")
                .containsEntry("amount", "$4.00")
                .containsEntry("validTo", "Mar 9, 2027")
                .containsEntry("aftersaleNo", "AS9")
                .containsEntry("couponsUrl", "https://shop.test/account/coupons");
    }

    @Test
    void otherCouponsDisabledMappingAndMissingRecipientSendNothing() {
        when(mappings.templates("CouponIssued", "BUYER")).thenReturn(List.of(CouponMailListener.TEMPLATE));
        listener.on(issued(null, null)); // 普通发券（领取、客服赔付）不走本模板
        when(recipients.resolve(42L)).thenReturn(Optional.empty());
        listener.on(issued(CouponIssued.REFUND_REISSUE, "AS9"));
        when(mappings.templates("CouponIssued", "BUYER")).thenReturn(List.of());
        listener.on(issued(CouponIssued.REFUND_REISSUE, "AS9"));
        verify(sender, never()).sendForEvent(any());
    }

    @Test
    void inboxMessageOnlyForRefundReissue() {
        when(mappings.inboxEnabled("CouponIssued", "BUYER", CouponMailListener.TEMPLATE))
                .thenReturn(1);
        when(sender.sendForEvent(any())).thenReturn(new NotificationSendApi.SendResult("M1", "SENT"));
        inbox.on(issued(null, null));
        verify(sender, never()).sendForEvent(any());
        inbox.on(issued(CouponIssued.REFUND_REISSUE, "AS9"));
        ArgumentCaptor<NotificationSendApi.SendNowCommand> c =
                ArgumentCaptor.forClass(NotificationSendApi.SendNowCommand.class);
        verify(sender).sendForEvent(c.capture());
        assertThat(c.getValue().channel()).isEqualTo("INBOX");
        assertThat(c.getValue().requestId()).isEqualTo("INBOX:COUPON_REFUND_REISSUED:77");
        assertThat(c.getValue().variables())
                .containsEntry("link", "/account/coupons")
                .containsEntry("amount", "$4.00");
    }
}
