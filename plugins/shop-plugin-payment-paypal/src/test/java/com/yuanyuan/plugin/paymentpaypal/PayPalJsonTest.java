package com.yuanyuan.plugin.paymentpaypal;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.common.Money;
import com.yuanyuan.spi.payment.EventType;
import com.yuanyuan.spi.payment.FailReason;
import com.yuanyuan.spi.payment.MethodType;
import com.yuanyuan.spi.payment.PaymentDetails;
import com.yuanyuan.spi.payment.PaymentEvent;
import com.yuanyuan.spi.payment.PaymentStatus;
import com.yuanyuan.spi.payment.RefundStatus;
import com.yuanyuan.spi.payment.SettlementLine;
import com.yuanyuan.spi.payment.WalletOrder;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** PayPal JSON 映射（迭代 5 切片 5E；M5 移植自平台 channel-payment 的 PayPalJsonTest，样本与断言不变）：样本字段与 paypal-mock / PayPal 文档一致。 */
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
        WalletOrder created = PayPalJson.walletOrder(PayPalJson.parse(CREATED));
        assertThat(created.approved()).isFalse();
        assertThat(created.approveUrl()).isEqualTo("https://www.paypal.com/checkoutnow?token=5O190127TN364715T");
        assertThat(created.payer()).isNull();

        WalletOrder approved = PayPalJson.walletOrder(PayPalJson.parse(APPROVED));
        assertThat(approved.approved()).isTrue();
        assertThat(approved.amount()).isEqualTo(Money.usd("100.00"));
        assertThat(approved.payerBinding()).isEqualTo("bind-1");
        assertThat(approved.payer().fingerprint()).isEqualTo("paypal:QYR5Z8XDVJNXQ");
        assertThat(approved.payer().method()).isEqualTo(MethodType.PAYPAL);
        assertThat(approved.payer().brand()).isEqualTo("paypal");
        assertThat(approved.payer().toString()).doesNotContain("Mock").doesNotContain("example.com");
    }

    @Test
    void orderStatusMapsToChannelStatus() {
        assertThat(PayPalJson.status(PayPalJson.parse(CREATED))).isEqualTo(PaymentStatus.REQUIRES_PAYMENT_METHOD);
        assertThat(PayPalJson.status(PayPalJson.parse(APPROVED))).isEqualTo(PaymentStatus.REQUIRES_PAYMENT_METHOD);
        PaymentDetails q = PayPalJson.queryResult(PayPalJson.parse(COMPLETED));
        assertThat(q.status()).isEqualTo(PaymentStatus.SUCCEEDED);
        assertThat(q.channelChargeId()).isEqualTo("3C679366HH908993F");
        assertThat(q.amountReceived()).isEqualTo(Money.usd("100.00"));
        assertThat(q.fee()).isEqualTo(Money.usd("3.98"));
        assertThat(PayPalJson.captureStatus("PENDING")).isEqualTo(PaymentStatus.PROCESSING);
        assertThat(PayPalJson.captureStatus("DECLINED")).isEqualTo(PaymentStatus.FAILED);
        assertThat(PayPalJson.captureStatus("PARTIALLY_REFUNDED")).isEqualTo(PaymentStatus.SUCCEEDED);
        assertThat(PayPalJson.status(PayPalJson.parse("{\"id\":\"X\",\"status\":\"VOIDED\"}")))
                .isEqualTo(PaymentStatus.CANCELED);
    }

    @Test
    void captureEventsCarryOrderIdChargeIdAndFee() {
        PaymentEvent e = PayPalJson.event(PayPalJson.parse("""
                {"id":"WH-1","event_type":"PAYMENT.CAPTURE.COMPLETED","create_time":"2026-11-20T10:00:00Z","resource_type":"capture",
                 "resource":{"id":"3C679366HH908993F","status":"COMPLETED","amount":{"currency_code":"USD","value":"100.00"},
                  "seller_receivable_breakdown":{"paypal_fee":{"currency_code":"USD","value":"3.98"}},
                  "supplementary_data":{"related_ids":{"order_id":"5O190127TN364715T"}}}}
                """)).event();
        assertThat(e.type()).isEqualTo(EventType.PAYMENT_SUCCEEDED);
        assertThat(e.channelPaymentId()).isEqualTo("5O190127TN364715T");
        assertThat(e.channelChargeId()).isEqualTo("3C679366HH908993F");
        assertThat(e.amount()).isEqualTo(Money.usd("100.00"));
        assertThat(e.fee()).isEqualTo(Money.usd("3.98"));

        PaymentEvent declined = PayPalJson.event(PayPalJson.parse("""
                {"id":"WH-2","event_type":"PAYMENT.CAPTURE.DECLINED","resource":{"id":"C2","status":"DECLINED","amount":{"currency_code":"USD","value":"5.00"},
                 "supplementary_data":{"related_ids":{"order_id":"O2"}}}}
                """)).event();
        assertThat(declined.type()).isEqualTo(EventType.PAYMENT_FAILED);
        assertThat(declined.failReason()).isEqualTo(FailReason.CARD_DECLINED);
    }

    @Test
    void refundEventsUseRefundIdAndCaptureFromUpLink() {
        PaymentEvent e = PayPalJson.event(PayPalJson.parse("""
                {"id":"WH-3","event_type":"PAYMENT.CAPTURE.REFUNDED","resource":{"id":"1JU08902781691411","status":"COMPLETED",
                 "amount":{"currency_code":"USD","value":"20.00"},
                 "links":[{"href":"https://api-m.paypal.com/v2/payments/refunds/1JU08902781691411","rel":"self"},
                          {"href":"https://api-m.paypal.com/v2/payments/captures/3C679366HH908993F","rel":"up"}]}}
                """)).event();
        assertThat(e.type()).isEqualTo(EventType.REFUND_SUCCEEDED);
        assertThat(e.channelRefundId()).isEqualTo("1JU08902781691411");
        assertThat(e.channelChargeId()).isEqualTo("3C679366HH908993F");
        assertThat(PayPalJson.refundResult(PayPalJson.parse("{\"id\":\"R\",\"status\":\"PENDING\"}"))
                        .status())
                .isEqualTo(RefundStatus.PENDING);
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
        PaymentEvent e = PayPalJson.event(PayPalJson.parse(formal)).event();
        assertThat(e.type()).isEqualTo(EventType.DISPUTE_OPENED);
        assertThat(e.disputeStatus()).isEqualTo("needs_response");
        assertThat(e.channelDisputeId()).isEqualTo("PP-D-123456");
        assertThat(e.channelChargeId()).isEqualTo("3C679366HH908993F");
        assertThat(e.amount()).isEqualTo(Money.usd("40.00"));
        assertThat(e.evidenceDueBy()).isNotNull();

        PaymentEvent inquiry = PayPalJson.event(PayPalJson.parse(formal.replace("CHARGEBACK", "INQUIRY")))
                .event();
        assertThat(inquiry.type()).isEqualTo(EventType.DISPUTE_UPDATED);
        assertThat(inquiry.disputeStatus()).isEqualTo("warning_needs_response");

        PaymentEvent escalated = PayPalJson.event(PayPalJson.parse(formal.replace("DISPUTE.CREATED", "DISPUTE.UPDATED")
                        .replace("WAITING_FOR_SELLER_RESPONSE", "UNDER_REVIEW")))
                .event();
        assertThat(escalated.type()).isEqualTo(EventType.DISPUTE_FUNDS_WITHDRAWN);
        assertThat(escalated.disputeStatus()).isEqualTo("under_review");

        String resolved = formal.replace("DISPUTE.CREATED", "DISPUTE.RESOLVED")
                .replace(
                        "\"WAITING_FOR_SELLER_RESPONSE\"",
                        "\"RESOLVED\",\"dispute_outcome\":{\"outcome_code\":\"%s\"}");
        PaymentEvent won = PayPalJson.event(PayPalJson.parse(resolved.formatted("RESOLVED_SELLER_FAVOUR")))
                .event();
        assertThat(won.type()).isEqualTo(EventType.DISPUTE_CLOSED);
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

    /** 2026-12-04 沙箱裁决核实：冻结（HOLD_*）不记账，结案扣回记 DISPUTE、争议费按争议号 + :fee 记。 */
    @Test
    void disputeFundsRecordSettlementAndFeeButNotHolds() {
        String base = """
                {"id":"WH-7","event_type":"CUSTOMER.DISPUTE.%s","resource":{"dispute_id":"PP-R-HUS-10204127",
                 "disputed_transactions":[{"seller_transaction_id":"55U3882806702744D"}],"reason":"MERCHANDISE_OR_SERVICE_NOT_RECEIVED",
                 "status":"%s","dispute_amount":{"currency_code":"USD","value":"134.45"},"dispute_life_cycle_stage":"CHARGEBACK",
                 "dispute_outcome":{"outcome_code":"%s"},"fund_movements":[%s]}}
                """;
        String hold = "{\"party\":\"SELLER\",\"type\":\"DEBIT\",\"reason\":\"HOLD_PLACED\","
                + "\"amount\":{\"currency_code\":\"USD\",\"value\":\"134.45\"}}";
        String released = hold.replace("DEBIT", "CREDIT").replace("HOLD_PLACED", "HOLD_RELEASED");
        String settlement = hold.replace("HOLD_PLACED", "DISPUTE_SETTLEMENT");
        String buyerCredit = settlement.replace("SELLER", "BUYER").replace("DEBIT", "CREDIT");
        String fee = hold.replace("HOLD_PLACED", "DISPUTE_FEE").replace("134.45", "15.00");

        PaymentEvent escalated = PayPalJson.event(PayPalJson.parse(base.formatted("UPDATED", "UNDER_REVIEW", "", hold)))
                .event();
        assertThat(escalated.disputeFunds()).singleElement().satisfies(f -> {
            assertThat(f.amount().isZero()).isTrue();
            assertThat(f.fee().isZero()).isTrue();
        });

        PaymentEvent lost = PayPalJson.event(PayPalJson.parse(base.formatted(
                        "RESOLVED",
                        "RESOLVED",
                        "RESOLVED_BUYER_FAVOUR",
                        String.join(",", hold, buyerCredit, settlement, fee))))
                .event();
        assertThat(lost.disputeStatus()).isEqualTo("lost");
        assertThat(lost.disputeFunds()).hasSize(2);
        assertThat(lost.disputeFunds().get(0).balanceTxnId()).isEqualTo("PP-R-HUS-10204127");
        assertThat(lost.disputeFunds().get(0).amount()).isEqualTo(Money.usd("-134.45"));
        assertThat(lost.disputeFunds().get(1).balanceTxnId()).isEqualTo("PP-R-HUS-10204127:fee");
        assertThat(lost.disputeFunds().get(1).amount().isZero()).isTrue();
        assertThat(lost.disputeFunds().get(1).fee()).isEqualTo(Money.usd("15.00"));

        PaymentEvent won = PayPalJson.event(PayPalJson.parse(base.formatted(
                        "RESOLVED", "RESOLVED", "RESOLVED_SELLER_FAVOUR", String.join(",", hold, released))))
                .event();
        assertThat(won.disputeStatus()).isEqualTo("won");
        assertThat(won.disputeFunds())
                .singleElement()
                .satisfies(f -> assertThat(f.amount().isZero()).isTrue());
    }

    @Test
    void disputeSettlementLinesMergeReversalAndFeeUnderTheDisputeId() {
        JsonNode reversal = PayPalJson.parse("""
                {"transaction_info":{"transaction_id":"61C82843S1749443X","transaction_event_code":"T1106","paypal_reference_id":"55U3882806702744D",
                 "transaction_initiation_date":"2026-12-04T14:58:35+0000","transaction_amount":{"currency_code":"USD","value":"-134.45"},
                 "transaction_status":"S"}}
                """);
        JsonNode fee = PayPalJson.parse("""
                {"transaction_info":{"transaction_id":"03S11955L5984363D","transaction_event_code":"T0114","paypal_reference_id":"55U3882806702744D",
                 "transaction_initiation_date":"2026-12-04T14:58:34+0000","transaction_amount":{"currency_code":"USD","value":"-15.00"},
                 "transaction_status":"S"}}
                """);
        assertThat(PayPalJson.disputeSettlementCode(reversal)).isEqualTo("T1106");
        assertThat(PayPalJson.disputeSettlementCode(fee)).isEqualTo("T0114");
        assertThat(PayPalJson.referenceId(fee)).isEqualTo("55U3882806702744D");

        SettlementLine l = PayPalJson.disputeLine("PP-R-HUS-10204127", List.of(fee, reversal));
        assertThat(l.type()).isEqualTo("DISPUTE");
        assertThat(l.channelRef()).isEqualTo("PP-R-HUS-10204127");
        assertThat(l.balanceTxnId()).isEqualTo("PP-R-HUS-10204127:fee");
        assertThat(l.gross()).isEqualTo(Money.usd("-134.45"));
        assertThat(l.fee()).isEqualTo(Money.usd("15.00"));
        assertThat(l.net()).isEqualTo(Money.usd("-149.45"));
        assertThat(PayPalJson.disputeLine("PP-R-HUS-10204127", List.of(fee))).isNull();
        // 找不到争议时按普通明细：扣回不再当退款
        assertThat(PayPalJson.lineType("T1106")).isEqualTo("ADJUSTMENT");

        JsonNode list = PayPalJson.parse("""
                {"items":[{"dispute_id":"PP-R-OGF-1","dispute_life_cycle_stage":"INQUIRY","dispute_amount":{"currency_code":"USD","value":"134.45"}},
                          {"dispute_id":"PP-R-HUS-10204127","dispute_life_cycle_stage":"CHARGEBACK","dispute_amount":{"currency_code":"USD","value":"134.45"}}]}
                """);
        assertThat(PayPalJson.pickDispute(list, Money.usd("-134.45"))).isEqualTo("PP-R-HUS-10204127");
        JsonNode two = PayPalJson.parse("""
                {"items":[{"dispute_id":"A","dispute_life_cycle_stage":"CHARGEBACK","dispute_amount":{"currency_code":"USD","value":"10.00"}},
                          {"dispute_id":"B","dispute_life_cycle_stage":"CHARGEBACK","dispute_amount":{"currency_code":"USD","value":"134.45"}}]}
                """);
        assertThat(PayPalJson.pickDispute(two, Money.usd("-134.45"))).isEqualTo("B");
        assertThat(PayPalJson.pickDispute(two, Money.usd("-1.00"))).isNull();
        assertThat(PayPalJson.pickDispute(PayPalJson.parse("{\"items\":[]}"), Money.usd("-1.00")))
                .isNull();
    }

    @Test
    void settlementLinesFlipFeeSignAndMapEventCodes() {
        SettlementLine charge = PayPalJson.settlementLine(PayPalJson.parse("""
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

        SettlementLine refund = PayPalJson.settlementLine(PayPalJson.parse("""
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
