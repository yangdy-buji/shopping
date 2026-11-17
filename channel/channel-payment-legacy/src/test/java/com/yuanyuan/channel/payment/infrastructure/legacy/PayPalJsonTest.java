package com.yuanyuan.channel.payment.infrastructure.legacy;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelEventView;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelPaymentQueryResult;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.SettlementLineView;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.WalletOrderView;
import com.yuanyuan.channel.payment.api.ChannelStatus;
import com.yuanyuan.channel.payment.api.FailReason;
import com.yuanyuan.channel.payment.api.PaymentMethodType;
import com.yuanyuan.channel.payment.api.RefundChannelStatus;
import com.yuanyuan.channel.payment.api.StandardEventType;
import com.yuanyuan.common.Money;
import org.junit.jupiter.api.Test;

/** PayPal JSON 映射（迭代 5 切片 5E）：样本字段与 paypal-mock / PayPal 文档一致。 */
class PayPalJsonTest {

    static final String APPROVED = """
            {"id":"5O190127TN364715T","intent":"CAPTURE","status":"APPROVED",
             "purchase_units":[{"reference_id":"default","amount":{"currency_code":"USD","value":"100.00"},"custom_id":"bind-1"}],
             "payer":{"name":{"given_name":"Mock","surname":"Buyer"},"email_address":"sb-x@personal.example.com","payer_id":"QYR5Z8XDVJNXQ","address":{"country_code":"US"}},
             "links":[{"href":"https://api-m.paypal.com/v2/checkout/orders/5O190127TN364715T","rel":"self","method":"GET"}]}
            """;

    static final String CREATED = """
            {"id":"5O190127TN364715T","intent":"CAPTURE","status":"CREATED",
             "purchase_units":[{"amount":{"currency_code":"USD","value":"100.00"},"custom_id":"bind-1"}],
             "links":[{"href":"https://www.paypal.com/checkoutnow?token=5O190127TN364715T","rel":"approve","method":"GET"}]}
            """;

    static final String COMPLETED = """
            {"id":"5O190127TN364715T","intent":"CAPTURE","status":"COMPLETED",
             "purchase_units":[{"amount":{"currency_code":"USD","value":"100.00"},"payments":{"captures":[
               {"id":"3C679366HH908993F","status":"COMPLETED","amount":{"currency_code":"USD","value":"100.00"},
                "seller_receivable_breakdown":{"gross_amount":{"currency_code":"USD","value":"100.00"},"paypal_fee":{"currency_code":"USD","value":"3.98"},"net_amount":{"currency_code":"USD","value":"96.02"}}}]}}],
             "payer":{"payer_id":"QYR5Z8XDVJNXQ"}}
            """;

    @Test
    void walletOrderReadsApprovalAmountBindingAndPayerWithoutPersonalData() {
        WalletOrderView created = PayPalJson.walletOrder(PayPalJson.parse(CREATED));
        assertThat(created.approved()).isFalse();
        assertThat(created.approveUrl()).isEqualTo("https://www.paypal.com/checkoutnow?token=5O190127TN364715T");
        assertThat(created.payer()).isNull();

        WalletOrderView approved = PayPalJson.walletOrder(PayPalJson.parse(APPROVED));
        assertThat(approved.approved()).isTrue();
        assertThat(approved.amount()).isEqualTo(Money.usd("100.00"));
        assertThat(approved.payerBinding()).isEqualTo("bind-1");
        assertThat(approved.payer().fingerprint()).isEqualTo("paypal:QYR5Z8XDVJNXQ");
        assertThat(approved.payer().method()).isEqualTo(PaymentMethodType.PAYPAL);
        assertThat(approved.payer().brand()).isEqualTo("paypal");
        assertThat(approved.payer().toString()).doesNotContain("Mock").doesNotContain("example.com");
    }

    @Test
    void orderStatusMapsToChannelStatus() {
        assertThat(PayPalJson.status(PayPalJson.parse(CREATED))).isEqualTo(ChannelStatus.REQUIRES_PAYMENT_METHOD);
        assertThat(PayPalJson.status(PayPalJson.parse(APPROVED))).isEqualTo(ChannelStatus.REQUIRES_PAYMENT_METHOD);
        ChannelPaymentQueryResult q = PayPalJson.queryResult(PayPalJson.parse(COMPLETED));
        assertThat(q.status()).isEqualTo(ChannelStatus.SUCCEEDED);
        assertThat(q.channelChargeId()).isEqualTo("3C679366HH908993F");
        assertThat(q.amountReceived()).isEqualTo(Money.usd("100.00"));
        assertThat(q.fee()).isEqualTo(Money.usd("3.98"));
        assertThat(PayPalJson.captureStatus("PENDING")).isEqualTo(ChannelStatus.PROCESSING);
        assertThat(PayPalJson.captureStatus("DECLINED")).isEqualTo(ChannelStatus.FAILED);
        assertThat(PayPalJson.captureStatus("PARTIALLY_REFUNDED")).isEqualTo(ChannelStatus.SUCCEEDED);
        assertThat(PayPalJson.status(PayPalJson.parse("{\"id\":\"X\",\"status\":\"VOIDED\"}")))
                .isEqualTo(ChannelStatus.CANCELED);
    }

    @Test
    void captureEventsCarryOrderIdChargeIdAndFee() {
        ChannelEventView e = PayPalJson.event(PayPalJson.parse("""
                {"id":"WH-1","event_type":"PAYMENT.CAPTURE.COMPLETED","create_time":"2026-11-20T10:00:00Z","resource_type":"capture",
                 "resource":{"id":"3C679366HH908993F","status":"COMPLETED","amount":{"currency_code":"USD","value":"100.00"},
                  "seller_receivable_breakdown":{"paypal_fee":{"currency_code":"USD","value":"3.98"}},
                  "supplementary_data":{"related_ids":{"order_id":"5O190127TN364715T"}}}}
                """)).event();
        assertThat(e.type()).isEqualTo(StandardEventType.PAYMENT_SUCCEEDED);
        assertThat(e.channelPaymentId()).isEqualTo("5O190127TN364715T");
        assertThat(e.channelChargeId()).isEqualTo("3C679366HH908993F");
        assertThat(e.amount()).isEqualTo(Money.usd("100.00"));
        assertThat(e.fee()).isEqualTo(Money.usd("3.98"));

        ChannelEventView declined = PayPalJson.event(PayPalJson.parse("""
                {"id":"WH-2","event_type":"PAYMENT.CAPTURE.DECLINED","resource":{"id":"C2","status":"DECLINED","amount":{"currency_code":"USD","value":"5.00"},
                 "supplementary_data":{"related_ids":{"order_id":"O2"}}}}
                """)).event();
        assertThat(declined.type()).isEqualTo(StandardEventType.PAYMENT_FAILED);
        assertThat(declined.failReason()).isEqualTo(FailReason.CARD_DECLINED);
    }

    @Test
    void refundEventsUseRefundIdAndCaptureFromUpLink() {
        ChannelEventView e = PayPalJson.event(PayPalJson.parse("""
                {"id":"WH-3","event_type":"PAYMENT.CAPTURE.REFUNDED","resource":{"id":"1JU08902781691411","status":"COMPLETED",
                 "amount":{"currency_code":"USD","value":"20.00"},
                 "links":[{"href":"https://api-m.paypal.com/v2/payments/refunds/1JU08902781691411","rel":"self"},
                          {"href":"https://api-m.paypal.com/v2/payments/captures/3C679366HH908993F","rel":"up"}]}}
                """)).event();
        assertThat(e.type()).isEqualTo(StandardEventType.REFUND_SUCCEEDED);
        assertThat(e.channelRefundId()).isEqualTo("1JU08902781691411");
        assertThat(e.channelChargeId()).isEqualTo("3C679366HH908993F");
        assertThat(PayPalJson.refundResult(PayPalJson.parse("{\"id\":\"R\",\"status\":\"PENDING\"}"))
                        .status())
                .isEqualTo(RefundChannelStatus.PENDING);
    }

    @Test
    void ignoredEventsAreRecordedWithoutStandardEvent() {
        assertThat(PayPalJson.event(
                                PayPalJson.parse(
                                        "{\"id\":\"WH-4\",\"event_type\":\"CHECKOUT.ORDER.APPROVED\",\"resource\":{\"id\":\"O\"}}"))
                        .event())
                .isNull();
        assertThat(PayPalJson.event(
                                PayPalJson.parse(
                                        "{\"id\":\"WH-5\",\"event_type\":\"PAYMENT.CAPTURE.REVERSED\",\"resource\":{\"id\":\"C\"}}"))
                        .event())
                .isNull();
    }

    @Test
    void disputesNormaliseToTheSharedVocabulary() {
        String formal = """
                {"id":"WH-6","event_type":"CUSTOMER.DISPUTE.CREATED","resource":{"dispute_id":"PP-D-123456",
                 "disputed_transactions":[{"seller_transaction_id":"3C679366HH908993F"}],"reason":"UNAUTHORISED",
                 "status":"WAITING_FOR_SELLER_RESPONSE","dispute_amount":{"currency_code":"USD","value":"40.00"},
                 "dispute_life_cycle_stage":"CHARGEBACK","seller_response_due_date":"2026-12-01T00:00:00Z"}}
                """;
        ChannelEventView e = PayPalJson.event(PayPalJson.parse(formal)).event();
        assertThat(e.type()).isEqualTo(StandardEventType.DISPUTE_OPENED);
        assertThat(e.disputeStatus()).isEqualTo("needs_response");
        assertThat(e.channelDisputeId()).isEqualTo("PP-D-123456");
        assertThat(e.channelChargeId()).isEqualTo("3C679366HH908993F");
        assertThat(e.amount()).isEqualTo(Money.usd("40.00"));
        assertThat(e.evidenceDueBy()).isNotNull();

        ChannelEventView inquiry = PayPalJson.event(PayPalJson.parse(formal.replace("CHARGEBACK", "INQUIRY")))
                .event();
        assertThat(inquiry.type()).isEqualTo(StandardEventType.DISPUTE_UPDATED);
        assertThat(inquiry.disputeStatus()).isEqualTo("warning_needs_response");

        ChannelEventView escalated = PayPalJson.event(
                        PayPalJson.parse(formal.replace("DISPUTE.CREATED", "DISPUTE.UPDATED")
                                .replace("WAITING_FOR_SELLER_RESPONSE", "UNDER_REVIEW")))
                .event();
        assertThat(escalated.type()).isEqualTo(StandardEventType.DISPUTE_FUNDS_WITHDRAWN);
        assertThat(escalated.disputeStatus()).isEqualTo("under_review");

        String resolved = formal.replace("DISPUTE.CREATED", "DISPUTE.RESOLVED")
                .replace(
                        "\"WAITING_FOR_SELLER_RESPONSE\"",
                        "\"RESOLVED\",\"dispute_outcome\":{\"outcome_code\":\"%s\"}");
        ChannelEventView won = PayPalJson.event(PayPalJson.parse(resolved.formatted("RESOLVED_SELLER_FAVOUR")))
                .event();
        assertThat(won.type()).isEqualTo(StandardEventType.DISPUTE_CLOSED);
        assertThat(won.disputeStatus()).isEqualTo("won");
        assertThat(PayPalJson.event(PayPalJson.parse(resolved.formatted("RESOLVED_BUYER_FAVOUR")))
                        .event()
                        .disputeStatus())
                .isEqualTo("lost");
        assertThat(PayPalJson.event(PayPalJson.parse(resolved.formatted("ACCEPTED")))
                        .event()
                        .disputeStatus())
                .isEqualTo("lost");
    }

    @Test
    void settlementLinesFlipFeeSignAndMapEventCodes() {
        SettlementLineView charge = PayPalJson.settlementLine(PayPalJson.parse("""
                {"transaction_info":{"transaction_id":"3C679366HH908993F","transaction_event_code":"T0006",
                 "transaction_initiation_date":"2026-11-20T10:00:00+0000","transaction_amount":{"currency_code":"USD","value":"100.00"},
                 "fee_amount":{"currency_code":"USD","value":"-3.98"},"transaction_status":"S"}}
                """));
        assertThat(charge.type()).isEqualTo("CHARGE");
        assertThat(charge.channelRef()).isEqualTo("3C679366HH908993F");
        assertThat(charge.gross()).isEqualTo(Money.usd("100.00"));
        assertThat(charge.fee()).isEqualTo(Money.usd("3.98"));
        assertThat(charge.net()).isEqualTo(Money.usd("96.02"));
        assertThat(charge.occurredAt()).isNotNull();

        SettlementLineView refund = PayPalJson.settlementLine(PayPalJson.parse("""
                {"transaction_info":{"transaction_id":"1JU08902781691411","transaction_event_code":"T1107","paypal_reference_id":"3C679366HH908993F",
                 "transaction_initiation_date":"2026-11-20T11:00:00+0000","transaction_amount":{"currency_code":"USD","value":"-20.00"},
                 "fee_amount":{"currency_code":"USD","value":"0.00"},"transaction_status":"S"}}
                """));
        assertThat(refund.type()).isEqualTo("REFUND");
        assertThat(refund.gross()).isEqualTo(Money.usd("-20.00"));
        assertThat(PayPalJson.lineType("T0400")).isEqualTo("PAYOUT");
        assertThat(PayPalJson.lineType("T1110")).isEqualTo("ADJUSTMENT");
        assertThat(PayPalJson.lineType("T1201")).isEqualTo("ADJUSTMENT");
        assertThat(PayPalJson.settlementLine(PayPalJson.parse("""
                {"transaction_info":{"transaction_id":"P","transaction_event_code":"T0006","transaction_status":"P",
                 "transaction_amount":{"currency_code":"USD","value":"1.00"}}}
                """))).isNull();
    }

    @Test
    void errorIssuesAndAmountsFormat() {
        assertThat(PayPalJson.issue(
                        "{\"name\":\"UNPROCESSABLE_ENTITY\",\"details\":[{\"issue\":\"INSTRUMENT_DECLINED\"}]}"))
                .isEqualTo("INSTRUMENT_DECLINED");
        assertThat(PayPalJson.issue("{\"error\":\"invalid_token\"}")).isEqualTo("invalid_token");
        assertThat(PayPalJson.failReason("INSTRUMENT_DECLINED")).isEqualTo(FailReason.CARD_DECLINED);
        assertThat(PayPalJson.value(Money.usd("5"))).isEqualTo("5.00");
        assertThat(PayPalJson.instant("2026-11-20T10:00:00+0000"))
                .isEqualTo(PayPalJson.instant("2026-11-20T10:00:00Z"));
    }
}
