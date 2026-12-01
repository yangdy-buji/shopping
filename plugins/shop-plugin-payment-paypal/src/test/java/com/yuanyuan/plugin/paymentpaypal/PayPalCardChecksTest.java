package com.yuanyuan.plugin.paymentpaypal;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.spi.payment.CardChecks;
import com.yuanyuan.spi.payment.CardChecks.Check;
import com.yuanyuan.spi.payment.CardChecks.ThreeDs;
import com.yuanyuan.spi.payment.PaymentDetails;
import org.junit.jupiter.api.Test;

/** PayPal 卡校验映射（变更 iteration-5 #805）：capture.processor_response 的 AVS / CVV 码与 payment_source.card.authentication_result。 */
class PayPalCardChecksTest {

    /** 卡作为付款来源（Advanced Card）：样例字段按 PayPal Orders v2 文档。 */
    static final String CARD_CAPTURED = """
            {"id":"8YB24384NB5371413","intent":"CAPTURE","status":"COMPLETED",
             "payment_source":{"card":{"last_digits":"1111","brand":"VISA","type":"CREDIT",
               "authentication_result":{"liability_shift":"YES",
                 "three_d_secure":{"enrollment_status":"Y","authentication_status":"Y"}}}},
             "purchase_units":[{"amount":{"currency_code":"USD","value":"25.00"},"payments":{"captures":[
               {"id":"2GG279541U471931P","status":"COMPLETED","amount":{"currency_code":"USD","value":"25.00"},
                "processor_response":{"avs_code":"A","cvv_code":"M","response_code":"0000"}}]}}]}
            """;

    @Test
    void cardCaptureReadsAvsCvvAndThreeDs() {
        PaymentDetails q = PayPalJson.queryResult(PayPalJson.parse(CARD_CAPTURED));
        CardChecks c = q.cardChecks();
        assertThat(c.avs()).isEqualTo(Check.PARTIAL);
        assertThat(c.addressLine()).isEqualTo(Check.MATCH);
        assertThat(c.postalCode()).isEqualTo(Check.NO_MATCH);
        assertThat(c.avsRaw()).isEqualTo("A");
        assertThat(c.cvc()).isEqualTo(Check.MATCH);
        assertThat(c.cvcRaw()).isEqualTo("M");
        assertThat(c.threeDs()).isEqualTo(ThreeDs.AUTHENTICATED);
        assertThat(c.liabilityShift()).isTrue();
        assertThat(c.threeDsRaw()).isEqualTo("liability_shift=YES;authentication_status=Y;enrollment_status=Y");
        assertThat(c.toString()).doesNotContain("1111");
    }

    /** PayPal 钱包付款（本项目一期的形态）：没有 processor_response 与 authentication_result，卡校验为空。 */
    @Test
    void walletPaymentHasNoCardChecks() {
        assertThat(PayPalJson.queryResult(PayPalJson.parse(PayPalJsonTest.COMPLETED))
                        .cardChecks())
                .isNull();
    }

    /** 只有 AVS / CVV（无 3DS），以及 POSSIBLE 等扣款前预判不下责任转移结论。 */
    @Test
    void partialFieldsAndUndecidedLiability() {
        CardChecks onlyCodes = PayPalJson.cardChecks(PayPalJson.parse("""
                {"purchase_units":[{"payments":{"captures":[{"id":"C1","status":"COMPLETED",
                  "processor_response":{"avs_code":"U","cvv_code":"P"}}]}}]}
                """));
        assertThat(onlyCodes.avs()).isEqualTo(Check.UNAVAILABLE);
        assertThat(onlyCodes.cvc()).isEqualTo(Check.UNCHECKED);
        assertThat(onlyCodes.threeDs()).isNull();
        assertThat(onlyCodes.liabilityShift()).isNull();

        CardChecks possible = PayPalJson.cardChecks(PayPalJson.parse("""
                {"payment_source":{"card":{"authentication_result":{"liability_shift":"POSSIBLE",
                  "three_d_secure":{"authentication_status":"A"}}}}}
                """));
        assertThat(possible.threeDs()).isEqualTo(ThreeDs.ATTEMPTED);
        assertThat(possible.liabilityShift()).isNull();
        assertThat(possible.avs()).isNull();
        assertThat(possible.cvc()).isNull();
    }

    @Test
    void avsCodesSplitIntoAddressAndPostal() {
        assertThat(PayPalJson.avs("Y")).containsExactly(Check.MATCH, Check.MATCH, Check.MATCH);
        assertThat(PayPalJson.avs("Z")).containsExactly(Check.PARTIAL, Check.NO_MATCH, Check.MATCH);
        assertThat(PayPalJson.avs("P")).containsExactly(Check.PARTIAL, Check.UNAVAILABLE, Check.MATCH);
        assertThat(PayPalJson.avs("N")).containsExactly(Check.NO_MATCH, Check.NO_MATCH, Check.NO_MATCH);
        assertThat(PayPalJson.avs("G")).containsExactly(Check.UNAVAILABLE, Check.UNAVAILABLE, Check.UNAVAILABLE);
        assertThat(PayPalJson.avs(null)).containsOnlyNulls();
        assertThat(PayPalJson.cvv("N")).isEqualTo(Check.NO_MATCH);
        assertThat(PayPalJson.cvv("X")).isEqualTo(Check.UNAVAILABLE);
        assertThat(PayPalJson.threeDs("N")).isEqualTo(ThreeDs.FAILED);
        assertThat(PayPalJson.threeDs("U")).isEqualTo(ThreeDs.NOT_PERFORMED);
    }
}
