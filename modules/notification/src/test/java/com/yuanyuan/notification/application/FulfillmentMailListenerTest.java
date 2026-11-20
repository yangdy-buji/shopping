package com.yuanyuan.notification.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.Quantity;
import com.yuanyuan.events.fulfillment.DelayNoticeSent;
import com.yuanyuan.events.fulfillment.LineQuantity;
import com.yuanyuan.events.fulfillment.PackageLineBrief;
import com.yuanyuan.events.fulfillment.PackageShipped;
import com.yuanyuan.events.fulfillment.ShipmentCancelRequired;
import com.yuanyuan.notification.api.NotificationSendApi;
import com.yuanyuan.notification.api.RecipientResolver;
import com.yuanyuan.notification.infrastructure.EventTemplateMappingMapper;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** 履约邮件：模板选择、变量、映射停用与收件人缺失时不发。 */
class FulfillmentMailListenerTest {

    EventTemplateMappingMapper mappings = mock(EventTemplateMappingMapper.class);
    NotificationSendApi sender = mock(NotificationSendApi.class);
    RecipientResolver recipients = mock(RecipientResolver.class);
    FulfillmentMailListener listener = new FulfillmentMailListener(mappings, sender, recipients, "https://shop.test");

    @BeforeEach
    void setUp() {
        when(recipients.resolve(42L))
                .thenReturn(Optional.of(new RecipientResolver.Recipient(42L, "a@b.test", null, "en-US")));
        when(mappings.templates("PackageShipped", "BUYER")).thenReturn(List.of("ORDER_SHIPPED"));
        when(mappings.templates("DelayNoticeSent", "BUYER"))
                .thenReturn(List.of("SHIPMENT_DELAYED", "SHIPMENT_DELAY_CONSENT_REQUIRED"));
        when(mappings.templates("ShipmentCancelRequired", "BUYER")).thenReturn(List.of("ORDER_AUTO_CANCELED"));
    }

    PackageShipped shipped(long buyer, LocalDate from, LocalDate to, String url) {
        return new PackageShipped(
                "e1",
                "PK1",
                Instant.now(),
                "O1",
                "P1",
                buyer,
                1L,
                "DL1",
                "PK1",
                "USPS",
                "USPS_GROUND_ADVANTAGE",
                "9400",
                url,
                from,
                to,
                Instant.now(),
                List.of(
                        new PackageLineBrief(1, 2, 3, "Widget", Quantity.of(2)),
                        new PackageLineBrief(2, 2, 3, "", Quantity.of(1))),
                "self.vsmall.2c");
    }

    @Test
    void packageShippedSendsOneMailPerPackage() {
        listener.on(shipped(42L, LocalDate.of(2026, 12, 12), LocalDate.of(2026, 12, 14), "https://usps/9400"));
        ArgumentCaptor<NotificationSendApi.SendNowCommand> cmd =
                ArgumentCaptor.forClass(NotificationSendApi.SendNowCommand.class);
        verify(sender).sendForEvent(cmd.capture());
        assertThat(cmd.getValue().requestId()).isEqualTo("ORDER_SHIPPED:PK1");
        assertThat(cmd.getValue().variables())
                .containsEntry("itemsText", "- Widget x 2\n- Item x 1")
                .containsEntry("trackingUrl", "https://usps/9400")
                .containsEntry("estimatedDeliveryLine", "Estimated delivery: Dec 12, 2026 - Dec 14, 2026\n");
        assertThat(FulfillmentMailListener.estimate(LocalDate.of(2026, 12, 12), null))
                .isEqualTo("Estimated delivery: Dec 12, 2026\n");
        assertThat(FulfillmentMailListener.estimate(null, null)).isEmpty();
        assertThat(FulfillmentMailListener.shippedVariables(shipped(42L, null, null, null), "https://shop.test"))
                .containsEntry("trackingUrl", "https://shop.test/orders/O1");
    }

    @Test
    void delayNoticePicksTemplateByConsentRequirement() {
        listener.on(new DelayNoticeSent(
                "e2",
                "DL1",
                Instant.now(),
                "O1",
                42L,
                "DL1",
                1,
                LocalDate.of(2026, 12, 9),
                LocalDate.of(2026, 12, 16),
                false,
                Instant.parse("2026-12-12T08:00:00Z"),
                null,
                "self.vsmall.2c"));
        listener.on(new DelayNoticeSent(
                "e3",
                "DL1",
                Instant.now(),
                "O1",
                42L,
                "DL1",
                2,
                LocalDate.of(2026, 12, 9),
                null,
                true,
                Instant.parse("2026-12-12T08:00:00Z"),
                "tok.en+/",
                "self.vsmall.2c"));
        ArgumentCaptor<NotificationSendApi.SendNowCommand> cmd =
                ArgumentCaptor.forClass(NotificationSendApi.SendNowCommand.class);
        verify(sender, org.mockito.Mockito.times(2)).sendForEvent(cmd.capture());
        assertThat(cmd.getAllValues().get(0).templateCode()).isEqualTo("SHIPMENT_DELAYED");
        assertThat(cmd.getAllValues().get(0).variables()).containsEntry("newShipBy", "Dec 16, 2026");
        assertThat(cmd.getAllValues().get(1).templateCode()).isEqualTo("SHIPMENT_DELAY_CONSENT_REQUIRED");
        assertThat(cmd.getAllValues().get(1).requestId()).isEqualTo("SHIPMENT_DELAY_CONSENT_REQUIRED:DL1:2");
        assertThat(cmd.getAllValues().get(1).variables())
                .containsEntry("newShipByLine", "We are not able to give a new ship date at this time.")
                .containsEntry("consentDeadline", "Dec 12, 2026, 12:00 AM PT")
                .containsEntry("respondUrl", "https://shop.test/delay-response?token=tok.en%2B%2F");
        // 更新前登记的事件没有令牌：回落到订单页
        assertThat(cmd.getAllValues().get(0).variables()).containsEntry("respondUrl", "https://shop.test/orders/O1");
    }

    @Test
    void autoCancelOnlyForTimeoutReasonsAndSkipsWithoutRecipientOrMapping() {
        listener.on(new ShipmentCancelRequired(
                "e4",
                "DL1",
                Instant.now(),
                "O1",
                42L,
                "DL1",
                List.of(new LineQuantity(1, Quantity.of(1))),
                "BUYER_DECLINED",
                "self.vsmall.2c"));
        verify(sender, never()).sendForEvent(any());
        listener.on(new ShipmentCancelRequired(
                "e5", "DL1", Instant.now(), "O1", 7L, "DL1", List.of(), "DELAY_NOT_CONSENTED", "self.vsmall.2c"));
        verify(sender, never()).sendForEvent(any());
        listener.on(new ShipmentCancelRequired(
                "e6", "DL1", Instant.now(), "O1", 42L, "DL1", List.of(), "SELLER_OVERDUE", "self.vsmall.2c"));
        verify(sender).sendForEvent(any());
        when(mappings.templates("PackageShipped", "BUYER")).thenReturn(List.of());
        listener.on(shipped(42L, null, null, null));
        verify(sender).sendForEvent(any());
    }
}
