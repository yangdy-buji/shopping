package com.yuanyuan.channel.payment.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelEventView;
import com.yuanyuan.channel.payment.api.ChannelStatus;
import com.yuanyuan.channel.payment.api.FailReason;
import com.yuanyuan.channel.payment.api.PaymentMethodType;
import com.yuanyuan.channel.payment.api.RefundChannelStatus;
import com.yuanyuan.channel.payment.api.StandardEventType;
import com.yuanyuan.channel.payment.domain.PaymentProvider.ParsedWebhook;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import org.junit.jupiter.api.Test;

/** Stripe JSON 映射：录制样本形态的 PaymentIntent、ConfirmationToken、Refund 与事件。 */
class StripeJsonTest {

    static ParsedWebhook event(String type, String object) {
        return StripeJson.event(StripeJson.parse("{\"id\":\"evt_1\",\"type\":\"" + type
                + "\",\"created\":1767225600,\"data\":{\"object\":" + object + "}}"));
    }

    @Test
    void minorUnitsOnlyAtBoundary() {
        assertThat(StripeJson.toMinor(Money.usd("109.59"))).isEqualTo(10959L);
        assertThat(StripeJson.fromMinor(10959, "usd")).isEqualTo(Money.usd("109.59"));
        assertThat(StripeJson.fromMinor(5, null)).isEqualTo(Money.usd("0.05"));
    }

    @Test
    void paymentIntentStatusMapping() {
        assertThat(StripeJson.status("requires_payment_method")).isEqualTo(ChannelStatus.REQUIRES_PAYMENT_METHOD);
        assertThat(StripeJson.status("requires_confirmation")).isEqualTo(ChannelStatus.REQUIRES_PAYMENT_METHOD);
        assertThat(StripeJson.status("requires_action")).isEqualTo(ChannelStatus.REQUIRES_ACTION);
        assertThat(StripeJson.status("requires_capture")).isEqualTo(ChannelStatus.PROCESSING);
        assertThat(StripeJson.status("succeeded")).isEqualTo(ChannelStatus.SUCCEEDED);
        assertThat(StripeJson.status("canceled")).isEqualTo(ChannelStatus.CANCELED);
        assertThat(StripeJson.status(null)).isEqualTo(ChannelStatus.PROCESSING);
        assertThat(StripeJson.status("weird")).isEqualTo(ChannelStatus.PROCESSING);

        var created = StripeJson.paymentResult(StripeJson.parse(
                "{\"id\":\"pi_1\",\"status\":\"requires_payment_method\",\"client_secret\":\"pi_1_secret_x\"}"));
        assertThat(created.status()).isEqualTo(ChannelStatus.REQUIRES_PAYMENT_METHOD);
        assertThat(created.frontAction().value()).isEqualTo("pi_1_secret_x");
        assertThat(created.failReason()).isNull();

        var declined = StripeJson.paymentResult(
                StripeJson.parse(
                        "{\"id\":\"pi_1\",\"status\":\"requires_payment_method\",\"last_payment_error\":"
                                + "{\"type\":\"card_error\",\"code\":\"card_declined\",\"decline_code\":\"insufficient_funds\"}}"));
        assertThat(declined.status()).isEqualTo(ChannelStatus.FAILED);
        assertThat(declined.channelFailCode()).isEqualTo("insufficient_funds");
        assertThat(declined.failReason()).isEqualTo(FailReason.INSUFFICIENT_FUNDS);
        assertThat(declined.frontAction().type().name()).isEqualTo("NONE");
    }

    @Test
    void queryResultReadsExpandedChargeAndPaymentMethod() {
        var q = StripeJson.queryResult(
                StripeJson.parse("{\"id\":\"pi_1\",\"status\":\"succeeded\",\"currency\":\"usd\","
                        + "\"amount\":2500,\"amount_received\":2500,\"latest_charge\":{\"id\":\"ch_1\",\"balance_transaction\":"
                        + "{\"id\":\"txn_1\"}},\"payment_method\":{\"id\":\"pm_1\",\"type\":\"card\",\"card\":{\"brand\":\"visa\","
                        + "\"last4\":\"4242\",\"fingerprint\":\"fp1\",\"exp_month\":12,\"exp_year\":2030,\"country\":\"US\","
                        + "\"wallet\":{\"type\":\"google_pay\"}}}}"));
        assertThat(q.status()).isEqualTo(ChannelStatus.SUCCEEDED);
        assertThat(q.amountReceived()).isEqualTo(Money.usd("25.00"));
        assertThat(q.channelChargeId()).isEqualTo("ch_1");
        assertThat(q.balanceTxnId()).isEqualTo("txn_1");
        assertThat(q.paymentMethod().method()).isEqualTo(PaymentMethodType.GOOGLE_PAY);
        assertThat(q.paymentMethod().channelPaymentMethodId()).isEqualTo("pm_1");
        assertThat(q.failReason()).isNull();

        var plain = StripeJson.queryResult(
                StripeJson.parse(
                        "{\"id\":\"pi_2\",\"status\":\"processing\",\"amount\":100,\"latest_charge\":\"ch_2\",\"payment_method\":\"pm_x\"}"));
        assertThat(plain.channelChargeId()).isEqualTo("ch_2");
        assertThat(plain.balanceTxnId()).isNull();
        assertThat(plain.paymentMethod()).isNull();
        assertThat(plain.amountReceived()).isNull();
    }

    @Test
    void confirmationTokenPreviewForCardWalletAndBank() {
        var card = StripeJson.confirmationTokenPreview(
                StripeJson.parse(
                        "{\"payment_method_preview\":{\"type\":\"card\","
                                + "\"card\":{\"brand\":\"visa\",\"last4\":\"4242\",\"fingerprint\":\"fpX\",\"wallet\":{\"type\":\"apple_pay\"}}}}"));
        assertThat(card.method()).isEqualTo(PaymentMethodType.APPLE_PAY);
        assertThat(card.fingerprint()).isEqualTo("fpX");
        var plain = StripeJson.confirmationTokenPreview(
                StripeJson.parse(
                        "{\"payment_method_preview\":{\"type\":\"card\",\"card\":{\"brand\":\"amex\",\"last4\":\"0005\",\"fingerprint\":\"f\"}}}"));
        assertThat(plain.method()).isEqualTo(PaymentMethodType.CARD);
        var bank = StripeJson.confirmationTokenPreview(
                StripeJson.parse(
                        "{\"payment_method_preview\":{\"type\":"
                                + "\"us_bank_account\",\"us_bank_account\":{\"fingerprint\":\"b1\",\"last4\":\"6789\",\"bank_name\":\"B\"}}}"));
        assertThat(bank.method()).isEqualTo(PaymentMethodType.US_BANK_ACCOUNT);
        assertThatThrownBy(() -> StripeJson.confirmationTokenPreview(
                        StripeJson.parse("{\"payment_method_preview\":{\"type\":\"klarna\"}}")))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() -> StripeJson.confirmationTokenPreview(StripeJson.parse("{}")))
                .isInstanceOf(BizException.class);
    }

    @Test
    void refundMapping() {
        assertThat(StripeJson.refundStatus("succeeded")).isEqualTo(RefundChannelStatus.SUCCEEDED);
        assertThat(StripeJson.refundStatus("failed")).isEqualTo(RefundChannelStatus.FAILED);
        assertThat(StripeJson.refundStatus("canceled")).isEqualTo(RefundChannelStatus.CANCELED);
        assertThat(StripeJson.refundStatus("pending")).isEqualTo(RefundChannelStatus.PENDING);
        assertThat(StripeJson.refundStatus(null)).isEqualTo(RefundChannelStatus.PENDING);
        var r = StripeJson.refundResult(
                StripeJson.parse(
                        "{\"id\":\"re_1\",\"status\":\"failed\",\"amount\":1000,\"currency\":\"usd\",\"failure_reason\":\"expired_or_canceled_card\"}"));
        assertThat(r.amount()).isEqualTo(Money.usd("10.00"));
        assertThat(r.channelFailCode()).isEqualTo("expired_or_canceled_card");
    }

    @Test
    void failReasonMapping() {
        assertThat(StripeJson.failReason("expired_card")).isEqualTo(FailReason.EXPIRED_CARD);
        assertThat(StripeJson.failReason("authentication_required")).isEqualTo(FailReason.AUTH_REQUIRED);
        assertThat(StripeJson.failReason("payment_intent_authentication_failure"))
                .isEqualTo(FailReason.AUTH_FAILED);
        assertThat(StripeJson.failReason("fraudulent")).isEqualTo(FailReason.RISK_BLOCKED);
        assertThat(StripeJson.failReason("incorrect_cvc")).isEqualTo(FailReason.CARD_DECLINED);
        assertThat(StripeJson.failReason("processing_error")).isEqualTo(FailReason.CHANNEL_ERROR);
        assertThat(StripeJson.failReason((String) null)).isEqualTo(FailReason.UNKNOWN);
        assertThat(StripeJson.failReason(StripeJson.parse("{\"type\":\"card_error\",\"code\":\"something_new\"}")))
                .isEqualTo(FailReason.CARD_DECLINED);
        assertThat(StripeJson.failReason(StripeJson.parse("{\"type\":\"api_error\"}")))
                .isEqualTo(FailReason.CHANNEL_ERROR);
        assertThat(StripeJson.failReason(StripeJson.parse("\"x\""))).isNull();
        assertThat(StripeJson.failCode(StripeJson.parse("{\"type\":\"api_error\"}")))
                .isEqualTo("api_error");
        assertThat(StripeJson.failCode(StripeJson.parse("{\"code\":\"c\"}"))).isEqualTo("c");
    }

    @Test
    void paymentEvents() {
        ChannelEventView ok = event(
                        "payment_intent.succeeded",
                        "{\"id\":\"pi_1\",\"amount\":2500,\"amount_received\":2500,\"currency\":\"usd\",\"latest_charge\":\"ch_1\"}")
                .event();
        assertThat(ok.type()).isEqualTo(StandardEventType.PAYMENT_SUCCEEDED);
        assertThat(ok.amount()).isEqualTo(Money.usd("25.00"));
        assertThat(ok.channelChargeId()).isEqualTo("ch_1");
        assertThat(ok.occurredAt().getEpochSecond()).isEqualTo(1767225600L);

        ChannelEventView failed = event(
                        "payment_intent.payment_failed",
                        "{\"id\":\"pi_1\",\"amount\":2500,\"currency\":\"usd\",\"last_payment_error\":{\"type\":\"card_error\","
                                + "\"code\":\"expired_card\"}}")
                .event();
        assertThat(failed.type()).isEqualTo(StandardEventType.PAYMENT_FAILED);
        assertThat(failed.failReason()).isEqualTo(FailReason.EXPIRED_CARD);
        assertThat(event("payment_intent.requires_action", "{\"id\":\"pi_1\"}")
                        .event()
                        .type())
                .isEqualTo(StandardEventType.PAYMENT_PROCESSING);
        assertThat(event("payment_intent.canceled", "{\"id\":\"pi_1\"}").event().type())
                .isEqualTo(StandardEventType.PAYMENT_CANCELED);
    }

    @Test
    void refundDisputeAndOtherEvents() {
        String refund =
                "{\"id\":\"re_1\",\"status\":\"%s\",\"amount\":100,\"currency\":\"usd\",\"payment_intent\":\"pi_1\","
                        + "\"charge\":\"ch_1\",\"balance_transaction\":\"txn_1\"}";
        assertThat(event("refund.updated", refund.formatted("succeeded"))
                        .event()
                        .type())
                .isEqualTo(StandardEventType.REFUND_SUCCEEDED);
        assertThat(event("charge.refund.updated", refund.formatted("failed"))
                        .event()
                        .type())
                .isEqualTo(StandardEventType.REFUND_FAILED);
        assertThat(event("refund.failed", refund.formatted("pending")).event().type())
                .isEqualTo(StandardEventType.REFUND_FAILED);
        ChannelEventView pending =
                event("refund.created", refund.formatted("pending")).event();
        assertThat(pending.type()).isEqualTo(StandardEventType.REFUND_UPDATED);
        assertThat(pending.channelRefundId()).isEqualTo("re_1");
        assertThat(pending.balanceTxnId()).isEqualTo("txn_1");

        String dispute =
                "{\"id\":\"dp_1\",\"charge\":\"ch_1\",\"payment_intent\":\"pi_1\",\"amount\":100,\"currency\":\"usd\","
                        + "\"reason\":\"fraudulent\"}";
        for (String t : new String[] {
            "charge.dispute.created",
            "charge.dispute.updated",
            "charge.dispute.funds_withdrawn",
            "charge.dispute.funds_reinstated",
            "charge.dispute.closed"
        }) {
            assertThat(event(t, dispute).event().channelDisputeId()).isEqualTo("dp_1");
        }
        assertThat(event(
                                "radar.early_fraud_warning.created",
                                "{\"id\":\"issfr_1\",\"charge\":\"ch_1\",\"fraud_type\":\"x\"}")
                        .event()
                        .type())
                .isEqualTo(StandardEventType.EARLY_FRAUD_WARNING);
        assertThat(event("payment_method.automatically_updated", "{\"id\":\"pm_1\"}")
                        .event()
                        .type())
                .isEqualTo(StandardEventType.PAYMENT_METHOD_UPDATED);
        ParsedWebhook ignored = event("customer.created", "{\"id\":\"cus_1\"}");
        assertThat(ignored.event()).isNull();
        assertThat(ignored.rawType()).isEqualTo("customer.created");
        assertThatThrownBy(() -> StripeJson.event(StripeJson.parse("{\"type\":\"x\"}")))
                .isInstanceOf(BizException.class);
    }

    @Test
    void disputeFieldsFundsAndEarlyFraudWarning() {
        String dispute = "{\"id\":\"dp_2\",\"charge\":{\"id\":\"ch_2\"},\"payment_intent\":\"pi_2\",\"amount\":10959,"
                + "\"currency\":\"usd\",\"reason\":\"product_not_received\",\"status\":\"needs_response\","
                + "\"evidence_details\":{\"due_by\":1767225600},\"balance_transactions\":["
                + "{\"id\":\"txn_a\",\"amount\":-10959,\"fee\":1500,\"currency\":\"usd\"},"
                + "{\"id\":\"txn_b\",\"amount\":10959,\"fee\":-1500},\"txn_unexpanded\"]}";
        ChannelEventView v = event("charge.dispute.created", dispute).event();
        assertThat(v.type()).isEqualTo(StandardEventType.DISPUTE_OPENED);
        assertThat(v.channelChargeId()).isEqualTo("ch_2");
        assertThat(v.disputeStatus()).isEqualTo("needs_response");
        assertThat(v.disputeReason()).isEqualTo("product_not_received");
        assertThat(v.evidenceDueBy().getEpochSecond()).isEqualTo(1767225600L);
        assertThat(v.disputeFunds()).hasSize(2);
        assertThat(v.disputeFunds().get(0).amount()).isEqualTo(Money.usd("-109.59"));
        assertThat(v.disputeFunds().get(0).fee()).isEqualTo(Money.usd("15.00"));
        assertThat(v.disputeFunds().get(1).fee()).isEqualTo(Money.usd("-15.00"));
        var q = StripeJson.disputeResult(StripeJson.parse(dispute));
        assertThat(q.status()).isEqualTo("needs_response");
        assertThat(q.channelPaymentId()).isEqualTo("pi_2");
        assertThat(q.funds()).hasSize(2);

        ChannelEventView efw = event(
                        "radar.early_fraud_warning.created",
                        "{\"id\":\"issfr_1\",\"charge\":\"ch_2\",\"fraud_type\":\"made_with_stolen_card\"}")
                .event();
        assertThat(efw.type()).isEqualTo(StandardEventType.EARLY_FRAUD_WARNING);
        assertThat(efw.warningId()).isEqualTo("issfr_1");
        assertThat(efw.fraudType()).isEqualTo("made_with_stolen_card");
        assertThat(efw.channelChargeId()).isEqualTo("ch_2");
    }
}
