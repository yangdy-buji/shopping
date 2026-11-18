package com.yuanyuan.plugin.paymentstripe;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.common.Money;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.payment.EventType;
import com.yuanyuan.spi.payment.FailReason;
import com.yuanyuan.spi.payment.MethodType;
import com.yuanyuan.spi.payment.ParsedWebhook;
import com.yuanyuan.spi.payment.PaymentEvent;
import com.yuanyuan.spi.payment.PaymentStatus;
import com.yuanyuan.spi.payment.RefundStatus;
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
        assertThat(StripeJson.status("requires_payment_method")).isEqualTo(PaymentStatus.REQUIRES_PAYMENT_METHOD);
        assertThat(StripeJson.status("requires_confirmation")).isEqualTo(PaymentStatus.REQUIRES_PAYMENT_METHOD);
        assertThat(StripeJson.status("requires_action")).isEqualTo(PaymentStatus.REQUIRES_ACTION);
        assertThat(StripeJson.status("requires_capture")).isEqualTo(PaymentStatus.PROCESSING);
        assertThat(StripeJson.status("succeeded")).isEqualTo(PaymentStatus.SUCCEEDED);
        assertThat(StripeJson.status("canceled")).isEqualTo(PaymentStatus.CANCELED);
        assertThat(StripeJson.status(null)).isEqualTo(PaymentStatus.PROCESSING);
        assertThat(StripeJson.status("weird")).isEqualTo(PaymentStatus.PROCESSING);

        var created = StripeJson.paymentResult(StripeJson.parse(
                "{\"id\":\"pi_1\",\"status\":\"requires_payment_method\",\"client_secret\":\"pi_1_secret_x\"}"));
        assertThat(created.status()).isEqualTo(PaymentStatus.REQUIRES_PAYMENT_METHOD);
        assertThat(created.frontAction().value()).isEqualTo("pi_1_secret_x");
        assertThat(created.failReason()).isNull();

        var declined = StripeJson.paymentResult(
                StripeJson.parse(
                        "{\"id\":\"pi_1\",\"status\":\"requires_payment_method\",\"last_payment_error\":"
                                + "{\"type\":\"card_error\",\"code\":\"card_declined\",\"decline_code\":\"insufficient_funds\"}}"));
        assertThat(declined.status()).isEqualTo(PaymentStatus.FAILED);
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
        assertThat(q.status()).isEqualTo(PaymentStatus.SUCCEEDED);
        assertThat(q.amountReceived()).isEqualTo(Money.usd("25.00"));
        assertThat(q.channelChargeId()).isEqualTo("ch_1");
        assertThat(q.balanceTxnId()).isEqualTo("txn_1");
        assertThat(q.paymentMethod().method()).isEqualTo(MethodType.GOOGLE_PAY);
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

    /** 收款手续费与 Customer（切片 P A18 / A28）：latest_charge.balance_transaction 展开时带 fee。 */
    @Test
    void queryResultReadsFeeAndCustomer() {
        var q = StripeJson.queryResult(
                StripeJson.parse("{\"id\":\"pi_1\",\"status\":\"succeeded\",\"currency\":\"usd\","
                        + "\"amount\":10959,\"amount_received\":10959,\"customer\":\"cus_1\",\"latest_charge\":{\"id\":\"ch_1\","
                        + "\"balance_transaction\":{\"id\":\"txn_1\",\"fee\":348,\"currency\":\"usd\"}}}"));
        assertThat(q.fee()).isEqualTo(Money.usd("3.48"));
        assertThat(q.channelCustomerId()).isEqualTo("cus_1");
        var noFee = StripeJson.queryResult(StripeJson.parse("{\"id\":\"pi_2\",\"status\":\"succeeded\","
                + "\"latest_charge\":{\"id\":\"ch_2\",\"balance_transaction\":\"txn_2\"}}"));
        assertThat(noFee.fee()).isNull();
        assertThat(noFee.balanceTxnId()).isEqualTo("txn_2");
    }

    /** 录制的 Balance Transactions 列表（样例响应，src/test/resources/stripe）：类型映射、来源 ID、带符号金额与手续费。 */
    @Test
    void settlementLinesFromRecordedBalanceTransactions() throws Exception {
        String body;
        try (var in = getClass().getResourceAsStream("/stripe/balance_transactions_2026-11-20.json")) {
            body = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
        var lines = new java.util.ArrayList<com.yuanyuan.spi.payment.SettlementLine>();
        for (var bt : StripeJson.parse(body).path("data")) {
            lines.add(StripeJson.settlementLine(bt));
        }
        assertThat(lines)
                .extracting(l -> l.type())
                .containsExactly("CHARGE", "REFUND", "DISPUTE", "PAYOUT", "ADJUSTMENT");
        var charge = lines.get(0);
        assertThat(charge.channelRef()).isEqualTo("ch_3Sample0001");
        assertThat(charge.channelPaymentId()).isEqualTo("pi_3Sample0001");
        assertThat(charge.balanceTxnId()).isEqualTo("txn_charge_1");
        assertThat(charge.gross()).isEqualTo(Money.usd("109.59"));
        assertThat(charge.fee()).isEqualTo(Money.usd("3.48"));
        assertThat(charge.net()).isEqualTo(Money.usd("106.11"));
        assertThat(charge.occurredAt()).isEqualTo(java.time.Instant.ofEpochSecond(1763640000L));
        assertThat(lines.get(1).gross()).isEqualTo(Money.usd("-10.99"));
        assertThat(lines.get(1).channelRef()).isEqualTo("re_3Sample0002");
        assertThat(lines.get(2).reportingCategory()).isEqualTo("dispute");
        assertThat(lines.get(2).fee()).isEqualTo(Money.usd("15.00"));
        assertThat(lines.get(3).channelRef()).isEqualTo("po_3Sample0004");
        // 没有 source 的余额交易用自身 ID
        assertThat(lines.get(4).channelRef()).isEqualTo("txn_misc_1");
    }

    @Test
    void confirmationTokenPreviewForCardWalletAndBank() {
        var card = StripeJson.confirmationTokenPreview(
                StripeJson.parse(
                        "{\"payment_method_preview\":{\"type\":\"card\","
                                + "\"card\":{\"brand\":\"visa\",\"last4\":\"4242\",\"fingerprint\":\"fpX\",\"wallet\":{\"type\":\"apple_pay\"}}}}"));
        assertThat(card.method()).isEqualTo(MethodType.APPLE_PAY);
        assertThat(card.fingerprint()).isEqualTo("fpX");
        var plain = StripeJson.confirmationTokenPreview(
                StripeJson.parse(
                        "{\"payment_method_preview\":{\"type\":\"card\",\"card\":{\"brand\":\"amex\",\"last4\":\"0005\",\"fingerprint\":\"f\"}}}"));
        assertThat(plain.method()).isEqualTo(MethodType.CARD);
        var bank = StripeJson.confirmationTokenPreview(
                StripeJson.parse(
                        "{\"payment_method_preview\":{\"type\":"
                                + "\"us_bank_account\",\"us_bank_account\":{\"fingerprint\":\"b1\",\"last4\":\"6789\",\"bank_name\":\"B\"}}}"));
        assertThat(bank.method()).isEqualTo(MethodType.US_BANK_ACCOUNT);
        assertThatThrownBy(() -> StripeJson.confirmationTokenPreview(
                        StripeJson.parse("{\"payment_method_preview\":{\"type\":\"klarna\"}}")))
                .isInstanceOf(SpiException.class);
        assertThatThrownBy(() -> StripeJson.confirmationTokenPreview(StripeJson.parse("{}")))
                .isInstanceOf(SpiException.class);
    }

    @Test
    void refundMapping() {
        assertThat(StripeJson.refundStatus("succeeded")).isEqualTo(RefundStatus.SUCCEEDED);
        assertThat(StripeJson.refundStatus("failed")).isEqualTo(RefundStatus.FAILED);
        assertThat(StripeJson.refundStatus("canceled")).isEqualTo(RefundStatus.CANCELED);
        assertThat(StripeJson.refundStatus("pending")).isEqualTo(RefundStatus.PENDING);
        assertThat(StripeJson.refundStatus(null)).isEqualTo(RefundStatus.PENDING);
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
        PaymentEvent ok = event(
                        "payment_intent.succeeded",
                        "{\"id\":\"pi_1\",\"amount\":2500,\"amount_received\":2500,\"currency\":\"usd\",\"latest_charge\":\"ch_1\"}")
                .event();
        assertThat(ok.type()).isEqualTo(EventType.PAYMENT_SUCCEEDED);
        assertThat(ok.amount()).isEqualTo(Money.usd("25.00"));
        assertThat(ok.channelChargeId()).isEqualTo("ch_1");
        assertThat(ok.occurredAt().getEpochSecond()).isEqualTo(1767225600L);

        PaymentEvent failed = event(
                        "payment_intent.payment_failed",
                        "{\"id\":\"pi_1\",\"amount\":2500,\"currency\":\"usd\",\"last_payment_error\":{\"type\":\"card_error\","
                                + "\"code\":\"expired_card\"}}")
                .event();
        assertThat(failed.type()).isEqualTo(EventType.PAYMENT_FAILED);
        assertThat(failed.failReason()).isEqualTo(FailReason.EXPIRED_CARD);
        assertThat(event("payment_intent.requires_action", "{\"id\":\"pi_1\"}")
                        .event()
                        .type())
                .isEqualTo(EventType.PAYMENT_PROCESSING);
        assertThat(event("payment_intent.canceled", "{\"id\":\"pi_1\"}").event().type())
                .isEqualTo(EventType.PAYMENT_CANCELED);
    }

    @Test
    void refundDisputeAndOtherEvents() {
        String refund =
                "{\"id\":\"re_1\",\"status\":\"%s\",\"amount\":100,\"currency\":\"usd\",\"payment_intent\":\"pi_1\","
                        + "\"charge\":\"ch_1\",\"balance_transaction\":\"txn_1\"}";
        assertThat(event("refund.updated", refund.formatted("succeeded"))
                        .event()
                        .type())
                .isEqualTo(EventType.REFUND_SUCCEEDED);
        assertThat(event("charge.refund.updated", refund.formatted("failed"))
                        .event()
                        .type())
                .isEqualTo(EventType.REFUND_FAILED);
        assertThat(event("refund.failed", refund.formatted("pending")).event().type())
                .isEqualTo(EventType.REFUND_FAILED);
        PaymentEvent pending =
                event("refund.created", refund.formatted("pending")).event();
        assertThat(pending.type()).isEqualTo(EventType.REFUND_UPDATED);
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
                .isEqualTo(EventType.EARLY_FRAUD_WARNING);
        assertThat(event("payment_method.automatically_updated", "{\"id\":\"pm_1\"}")
                        .event()
                        .type())
                .isEqualTo(EventType.PAYMENT_METHOD_UPDATED);
        ParsedWebhook ignored = event("customer.created", "{\"id\":\"cus_1\"}");
        assertThat(ignored.event()).isNull();
        assertThat(ignored.rawType()).isEqualTo("customer.created");
        assertThatThrownBy(() -> StripeJson.event(StripeJson.parse("{\"type\":\"x\"}")))
                .isInstanceOf(SpiException.class);
    }

    @Test
    void disputeFieldsFundsAndEarlyFraudWarning() {
        String dispute = "{\"id\":\"dp_2\",\"charge\":{\"id\":\"ch_2\"},\"payment_intent\":\"pi_2\",\"amount\":10959,"
                + "\"currency\":\"usd\",\"reason\":\"product_not_received\",\"status\":\"needs_response\","
                + "\"evidence_details\":{\"due_by\":1767225600},\"balance_transactions\":["
                + "{\"id\":\"txn_a\",\"amount\":-10959,\"fee\":1500,\"currency\":\"usd\"},"
                + "{\"id\":\"txn_b\",\"amount\":10959,\"fee\":-1500},\"txn_unexpanded\"]}";
        PaymentEvent v = event("charge.dispute.created", dispute).event();
        assertThat(v.type()).isEqualTo(EventType.DISPUTE_OPENED);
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

        PaymentEvent efw = event(
                        "radar.early_fraud_warning.created",
                        "{\"id\":\"issfr_1\",\"charge\":\"ch_2\",\"fraud_type\":\"made_with_stolen_card\"}")
                .event();
        assertThat(efw.type()).isEqualTo(EventType.EARLY_FRAUD_WARNING);
        assertThat(efw.warningId()).isEqualTo("issfr_1");
        assertThat(efw.fraudType()).isEqualTo("made_with_stolen_card");
        assertThat(efw.channelChargeId()).isEqualTo("ch_2");
    }
}
