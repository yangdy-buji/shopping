package com.yuanyuan.notification.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.yuanyuan.common.Money;
import com.yuanyuan.events.aftersale.AftersaleChoiceRequired;
import com.yuanyuan.events.aftersale.AftersaleRefunded;
import com.yuanyuan.events.aftersale.AftersaleStatusChanged;
import com.yuanyuan.events.fulfillment.LogisticsException;
import com.yuanyuan.events.fulfillment.TrackingNotActivated;
import com.yuanyuan.events.fulfillment.VoucherRedemptionReversed;
import com.yuanyuan.events.payment.PayFailed;
import com.yuanyuan.events.promotion.BudgetAlert;
import com.yuanyuan.events.trade.OrderAddressChanged;
import com.yuanyuan.notification.api.NotificationSendApi;
import com.yuanyuan.notification.api.RecipientResolver;
import com.yuanyuan.notification.infrastructure.EventTemplateMappingMapper;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** 验收修复 B 的通知（变更 iteration-5 #320–#323、#325、#335）：节点、模板、幂等键、变量不含个人信息。 */
class LogisticsMailListenerTest {

    static final Instant NOW = Instant.parse("2026-12-10T18:00:00Z");

    EventTemplateMappingMapper mappings = mock(EventTemplateMappingMapper.class);
    NotificationSendApi sender = mock(NotificationSendApi.class);
    RecipientResolver recipients = mock(RecipientResolver.class);
    LogisticsMailListener listener = new LogisticsMailListener(
            mappings, sender, recipients, "https://shop.test", "https://admin.test", "ops@example.test");
    AftersaleMailListener aftersale = new AftersaleMailListener(mappings, sender, recipients, "https://shop.test");

    @BeforeEach
    void buyer() {
        when(recipients.resolve(42L))
                .thenReturn(Optional.of(new RecipientResolver.Recipient(42L, "buyer@example.test", null, "en-US")));
    }

    private NotificationSendApi.SendNowCommand sent() {
        ArgumentCaptor<NotificationSendApi.SendNowCommand> c =
                ArgumentCaptor.forClass(NotificationSendApi.SendNowCommand.class);
        verify(sender).sendForEvent(c.capture());
        return c.getValue();
    }

    private void mapped(String event, String role, String template) {
        when(mappings.templates(event, role)).thenReturn(List.of(template));
    }

    private static AftersaleRefunded refunded(String type, String trigger, boolean onScan) {
        return new AftersaleRefunded(
                "e1",
                "AS1",
                NOW,
                "AS1",
                "S1",
                "P1",
                42,
                1,
                "RF1",
                Money.usd("25.00"),
                Money.zero(),
                Money.zero(),
                List.of(),
                Money.zero(),
                Money.zero(),
                Money.zero(),
                "SELLER",
                true,
                List.of(),
                List.of(),
                type,
                trigger,
                onScan,
                null,
                false,
                "self.vsmall.2c");
    }

    private static AftersaleStatusChanged status(String to, String method, String trigger) {
        return new AftersaleStatusChanged(
                "e1",
                "AS1",
                NOW,
                "AS1",
                "S1",
                42,
                1,
                "RETURN_REFUND",
                "WAIT_SELLER_AUDIT",
                to,
                List.of(9L),
                NOW,
                method,
                null,
                trigger,
                "self.vsmall.2c",
                List.of());
    }

    @Test
    void returnApprovedOnlyWhenBuyerMustSendTheItemBack() {
        mapped("AftersaleStatusChanged", "BUYER", AftersaleMailListener.RETURN_APPROVED);
        aftersale.on(status("REFUNDING", null, null));
        aftersale.on(status("WAIT_BUYER_RETURN", "RETURNLESS", null));
        verify(sender, never()).sendForEvent(any());
        aftersale.on(status("WAIT_BUYER_RETURN", "PREPAID_LABEL", null));
        NotificationSendApi.SendNowCommand c = sent();
        assertThat(c.requestId()).isEqualTo("RETURN_APPROVED:AS1");
        assertThat(c.variables().get("returnInstructions")).contains("prepaid label");
        assertThat(c.variables().get("returnByLine")).contains("Dec 10, 2026");
    }

    @Test
    void refundMailDistinguishesFirstScanInspectedAndOther() {
        assertThat(AftersaleMailListener.refundNote(refunded("RETURN_REFUND", null, true)))
                .contains("carrier scanned");
        assertThat(AftersaleMailListener.refundNote(refunded("RETURN_REFUND", null, false)))
                .contains("checking your return");
        assertThat(AftersaleMailListener.refundNote(refunded("REFUND_ONLY_SHIPPED", null, false)))
                .isEmpty();
        assertThat(AftersaleMailListener.refundNote(refunded(null, null, false)))
                .isEmpty();

        mapped("AftersaleRefunded", "BUYER", AftersaleMailListener.REFUND_ISSUED);
        aftersale.on(refunded("RETURN_REFUND", null, true));
        assertThat(sent().requestId()).isEqualTo("REFUND_ISSUED:RF1");
    }

    @Test
    void coolingOffCancelUsesOrderCanceled() {
        mapped("AftersaleRefunded", "BUYER", AftersaleMailListener.ORDER_CANCELED);
        aftersale.on(refunded("REFUND_ONLY_UNSHIPPED", "BUYER_CANCEL_IN_COOLING", false));
        NotificationSendApi.SendNowCommand c = sent();
        assertThat(c.templateCode()).isEqualTo("ORDER_CANCELED");
        assertThat(c.variables()).containsEntry("refundAmount", "$25.00");
    }

    @Test
    void lostPackageMailCarriesChoiceLinkAndDeadlineButRtsDoesNot() {
        mapped("AftersaleChoiceRequired", "BUYER", AftersaleMailListener.PACKAGE_LOST_CHOICE);
        aftersale.on(
                new AftersaleChoiceRequired("e", "AS1", NOW, "AS1", "S1", 42, "RTS_CHOICE", NOW, "self.vsmall.2c"));
        verify(sender, never()).sendForEvent(any());
        aftersale.on(
                new AftersaleChoiceRequired("e", "AS1", NOW, "AS1", "S1", 42, "LOST_CHOICE", NOW, "self.vsmall.2c"));
        NotificationSendApi.SendNowCommand c = sent();
        assertThat(c.variables())
                .containsEntry("returnUrl", "https://shop.test/returns/AS1")
                .containsEntry("choiceDeadline", "Dec 10, 2026");
    }

    @Test
    void inboxForSystemSingleIsNotUnderReview() {
        assertThat(InboxListener.awaitsBuyerChoice(status("WAIT_SELLER_AUDIT", null, "PACKAGE_LOST")))
                .isTrue();
        assertThat(InboxListener.awaitsBuyerChoice(status("WAIT_SELLER_AUDIT", null, "RETURN_TO_SENDER")))
                .isTrue();
        assertThat(InboxListener.awaitsBuyerChoice(status("WAIT_SELLER_AUDIT", null, null)))
                .isFalse();
    }

    @Test
    void logisticsIssueOncePerPackage() {
        mapped("LogisticsException", "BUYER", LogisticsMailListener.LOGISTICS_ISSUE);
        listener.on(new LogisticsException("e", "PK1", NOW, "S1", 42, "D1", "PK1", "failure", "x", "self.vsmall.2c"));
        NotificationSendApi.SendNowCommand c = sent();
        assertThat(c.requestId()).isEqualTo("LOGISTICS_ISSUE:PK1");
        assertThat(c.variables()).containsOnlyKeys("orderNo", "orderUrl");
    }

    @Test
    void trackingNotActivatedOnlyWhenSuspectedFake() {
        mapped("TrackingNotActivated", "BUYER", LogisticsMailListener.TRACKING_NOT_ACTIVATED);
        listener.on(new TrackingNotActivated("e", "D1", NOW, "S1", 42, 1, "D1", "REMIND", NOW, "self.vsmall.2c"));
        verify(sender, never()).sendForEvent(any());
        listener.on(
                new TrackingNotActivated("e", "D1", NOW, "S1", 42, 1, "D1", "SUSPECTED_FAKE", NOW, "self.vsmall.2c"));
        assertThat(sent().variables()).containsEntry("refundUrl", "https://shop.test/orders/S1/not-received");
    }

    @Test
    void addressChangeMailHasOnlyStateAndZip3() {
        mapped("OrderAddressChanged", "BUYER", LogisticsMailListener.ORDER_ADDRESS_CHANGED);
        listener.on(new OrderAddressChanged(
                "e",
                "P1",
                NOW,
                "AC1",
                42,
                List.of("S1"),
                2,
                "CA",
                "941",
                false,
                List.of(),
                Money.zero(),
                "BUYER",
                "self.vsmall.2c"));
        NotificationSendApi.SendNowCommand c = sent();
        assertThat(c.requestId()).isEqualTo("ORDER_ADDRESS_CHANGED:AC1");
        assertThat(c.variables())
                .containsOnlyKeys("parentOrderNo", "newState", "newZip3", "orderUrl")
                .containsEntry("newZip3", "941");
    }

    @Test
    void paymentActionRequiredOnlyForAuthRequiredWithOneMailPerOrder() {
        mapped("PayFailed", "BUYER", LogisticsMailListener.PAYMENT_ACTION_REQUIRED);
        listener.on(new PayFailed(
                "e", "P1", NOW, "PAY1", "P1", "NORMAL", "T1", "CARD_DECLINED", false, 1, 42, "self.vsmall.2c"));
        listener.on(new PayFailed(
                "e", "P1", NOW, "PAY1", "P1", "NORMAL", "T1", "AUTH_REQUIRED", true, 1, 42, "self.vsmall.2c"));
        // 旧事件没有 userId：不发
        listener.on(new PayFailed(
                "e", "P1", NOW, "PAY1", "P1", "NORMAL", "T1", "AUTH_REQUIRED", false, 1, 0, "self.vsmall.2c"));
        verify(sender, never()).sendForEvent(any());
        listener.on(new PayFailed(
                "e", "P1", NOW, "PAY1", "P1", "NORMAL", "T1", "AUTH_REQUIRED", false, 1, 42, "self.vsmall.2c"));
        NotificationSendApi.SendNowCommand c = sent();
        assertThat(c.requestId()).isEqualTo("PAYMENT_ACTION_REQUIRED:P1");
        assertThat(c.variables()).containsEntry("payUrl", "https://shop.test/pay?parent=P1");
    }

    @Test
    void abandoned3dsUsesTheSameOneMailPerOrder() {
        mapped("PaymentActionRequired", "BUYER", LogisticsMailListener.PAYMENT_ACTION_REQUIRED);
        listener.on(new com.yuanyuan.events.payment.PaymentActionRequired(
                "e", "P1", NOW, "PAY1", "P1", "T1", 42, "self.vsmall.2c"));
        assertThat(sent().requestId()).isEqualTo("PAYMENT_ACTION_REQUIRED:P1");
    }

    @Test
    void budgetAlertGoesToOpsAndSaysWhatHappensAt100() {
        mapped("BudgetAlert", "OPS", LogisticsMailListener.PROMOTION_ALERT);
        listener.on(new BudgetAlert(
                "e80", "PROMOTION:7", NOW, "PROMOTION", 7, Money.usd("100"), Money.usd("80"), 80, null));
        listener.on(new BudgetAlert(
                "e100", "PROMOTION:7", NOW, "PROMOTION", 7, Money.usd("100"), Money.usd("100"), 100, null));
        ArgumentCaptor<NotificationSendApi.SendNowCommand> c =
                ArgumentCaptor.forClass(NotificationSendApi.SendNowCommand.class);
        verify(sender, times(2)).sendForEvent(c.capture());
        assertThat(c.getAllValues().get(0).address()).isEqualTo("ops@example.test");
        assertThat(c.getAllValues().get(0).variables().get("consequence")).contains("will stop");
        assertThat(c.getAllValues().get(1).variables().get("consequence")).contains("stopped automatically");
        assertThat(c.getAllValues().get(1).requestId()).isEqualTo("PROMOTION_ALERT:e100");
    }

    @Test
    void disabledMappingSendsNothing() {
        when(mappings.templates(any(), any())).thenReturn(List.of());
        listener.on(new LogisticsException("e", "PK1", NOW, "S1", 42, "D1", "PK1", "failure", "x", "self.vsmall.2c"));
        listener.on(new BudgetAlert("e", "P:7", NOW, "PROMOTION", 7, Money.usd("1"), Money.usd("1"), 100, null));
        aftersale.on(status("WAIT_BUYER_RETURN", "PREPAID_LABEL", null));
        verify(sender, never()).sendForEvent(any());
    }

    @Test
    void serviceFeeCopyBranchesForIncludedServices() {
        assertThat(ServiceMailListener.refundSentence(false)).contains("no fee to refund");
        assertThat(ServiceMailListener.refundSentence(true)).contains("will be refunded");
        assertThat(ServiceMailListener.refundSentence(null)).contains("will be refunded");
        assertThat(ServiceMailListener.refundClause(false)).isEmpty();
        assertThat(ServiceMailListener.refundClause(null)).contains("refund the service fee");
    }

    @Test
    void reversalCorrectionMail() {
        VirtualMailListener virtual =
                new VirtualMailListener(mappings, sender, recipients, "https://shop.test", "https://admin.test", "");
        mapped("VoucherRedemptionReversed", "BUYER", VirtualMailListener.VOUCHER_REDEMPTION_REVERSED);
        virtual.on(new VoucherRedemptionReversed(
                "e", "R1", NOW, "V1", "S1", "R1", 1, 9, 42, 3, true, 5, "voucher.self.vsmall.2c"));
        NotificationSendApi.SendNowCommand c = sent();
        assertThat(c.requestId()).isEqualTo("VOUCHER_REDEMPTION_REVERSED:R1");
        assertThat(c.variables()).containsEntry("remainingUses", "3");
    }
}
