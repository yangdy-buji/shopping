package com.yuanyuan.spi.payment;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.common.Money;
import com.yuanyuan.spi.SpiContract;
import java.util.Map;
import org.junit.jupiter.api.Test;

class PaymentModelTest {

    @Test
    void contractIsAnnotatedWithItsCapability() {
        SpiContract spec = PaymentProvider.class.getAnnotation(SpiContract.class);
        assertThat(spec.capability()).isEqualTo("payment");
        // 契约 1.1（中国站 cn-#7）：只加枚举值与有缺省值的字段；1.2（cn-#36）：加有缺省实现的发货信息端口；1.3（cn-#87）：加付款人 IP
        assertThat(spec.version()).isEqualTo("1.3");
    }

    @Test
    void createRequestKeepsTheOlderShapesAndNeverPrintsThePayerIp() {
        CreatePaymentRequest v11 = new CreatePaymentRequest(
                "TXN1", "PAY1", Money.usd("1.00"), null, null, null, null, null, null, "P1", Map.of(), "o-1", "h5");
        assertThat(v11.clientType()).isEqualTo("h5");
        assertThat(v11.payerClientIp()).isNull();
        CreatePaymentRequest v13 = new CreatePaymentRequest(
                "TXN1",
                "PAY1",
                Money.usd("1.00"),
                null,
                null,
                null,
                null,
                null,
                null,
                "P1",
                Map.of(),
                null,
                "h5",
                "203.0.113.9");
        assertThat(v13.payerClientIp()).isEqualTo("203.0.113.9");
        assertThat(v13.toString()).doesNotContain("203.0.113.9");
    }

    @Test
    void paymentOutcomeKeepsFailureDetailsOnlyWhenFailed() {
        FrontAction secret = new FrontAction(FrontAction.Type.CLIENT_SECRET, "pi_1_secret");
        for (PaymentStatus s : PaymentStatus.values()) {
            PaymentOutcome o = PaymentOutcome.of(s, "pi_1", secret, "card_declined", FailReason.CARD_DECLINED);
            assertThat(o.status()).isEqualTo(s);
            assertThat(o.channelPaymentId()).isEqualTo("pi_1");
            assertThat(o.frontAction()).isEqualTo(secret);
        }
        assertThat(PaymentOutcome.of(PaymentStatus.FAILED, "pi_1", null, "card_declined", FailReason.CARD_DECLINED))
                .isEqualTo(new PaymentOutcome.Failed(
                        "pi_1", FrontAction.none(), "card_declined", FailReason.CARD_DECLINED));
        assertThat(PaymentOutcome.of(PaymentStatus.SUCCEEDED, "pi_1", null, null, null))
                .isInstanceOf(PaymentOutcome.Succeeded.class);
    }

    @Test
    void refundOutcomeKeepsFailCodeOnFailedAndCanceled() {
        Money m = Money.usd("1.00");
        assertThat(RefundOutcome.of(RefundStatus.FAILED, "re_1", m, "expired").channelFailCode())
                .isEqualTo("expired");
        assertThat(RefundOutcome.of(RefundStatus.CANCELED, "re_1", m, "x").channelFailCode())
                .isEqualTo("x");
        assertThat(RefundOutcome.of(RefundStatus.PENDING, "re_1", m, "x").channelFailCode())
                .isNull();
        for (RefundStatus s : RefundStatus.values()) {
            assertThat(RefundOutcome.of(s, "re_1", m, null).status()).isEqualTo(s);
        }
    }

    @Test
    void toStringsDoNotLeakCardDetailsSecretsOrEvidence() {
        MethodPreview card = new MethodPreview("pm_1", MethodType.CARD, "fp_secret", "visa", "4242", 12, 2030, "US");
        assertThat(card.toString()).contains("4242", "visa").doesNotContain("fp_secret", "2030", "12", "US");
        assertThat(new ConfirmRequest("T1", "pi_1", "ctoken_secret").toString()).doesNotContain("ctoken_secret");
        assertThat(new FrontAction(FrontAction.Type.CLIENT_SECRET, "pi_secret").toString())
                .doesNotContain("pi_secret");
        assertThat(new DisputeEvidence("dp_1", "S1", Map.of("customer_email_address", "a@b.test"), true).toString())
                .contains("customer_email_address")
                .doesNotContain("a@b.test");
        assertThat(new WebhookRequest(Map.of("x", "y"), "{\"email\":\"a@b.test\"}".getBytes()).toString())
                .doesNotContain("a@b.test");
    }

    @Test
    void webhookBodyIsCopied() {
        byte[] raw = {1, 2, 3};
        WebhookRequest r = new WebhookRequest(null, raw);
        raw[0] = 9;
        assertThat(r.body()).containsExactly(1, 2, 3);
        assertThat(r.headers()).isEmpty();
    }
}
