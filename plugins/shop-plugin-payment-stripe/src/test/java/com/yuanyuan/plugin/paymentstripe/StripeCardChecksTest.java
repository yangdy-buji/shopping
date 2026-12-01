package com.yuanyuan.plugin.paymentstripe;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.spi.payment.CardChecks;
import com.yuanyuan.spi.payment.CardChecks.Check;
import com.yuanyuan.spi.payment.CardChecks.ThreeDs;
import com.yuanyuan.spi.payment.PaymentStatus;
import org.junit.jupiter.api.Test;

/** Stripe 卡校验映射（变更 iteration-5 #805）：latest_charge.payment_method_details.card.checks / three_d_secure 与 outcome。 */
class StripeCardChecksTest {

    static String pi(String status, String charge) {
        return "{\"id\":\"pi_1\",\"status\":\"" + status + "\",\"currency\":\"usd\",\"amount\":2500,"
                + "\"amount_received\":2500,\"latest_charge\":" + charge + "}";
    }

    @Test
    void succeededChargeReadsChecksThreeDsAndRisk() {
        var q = StripeJson.queryResult(
                StripeJson.parse(
                        pi(
                                "succeeded",
                                "{\"id\":\"ch_1\",\"balance_transaction\":{\"id\":\"txn_1\",\"fee\":103,\"currency\":\"usd\"},"
                                        + "\"outcome\":{\"network_status\":\"approved_by_network\",\"risk_level\":\"normal\",\"risk_score\":32},"
                                        + "\"payment_method_details\":{\"type\":\"card\",\"card\":{\"brand\":\"visa\",\"last4\":\"3155\","
                                        + "\"checks\":{\"address_line1_check\":\"pass\",\"address_postal_code_check\":\"fail\",\"cvc_check\":\"pass\"},"
                                        + "\"three_d_secure\":{\"authentication_flow\":\"challenge\",\"result\":\"authenticated\","
                                        + "\"result_reason\":null,\"version\":\"2.2.0\",\"electronic_commerce_indicator\":\"05\"}}}}")));
        assertThat(q.status()).isEqualTo(PaymentStatus.SUCCEEDED);
        CardChecks c = q.cardChecks();
        assertThat(c.addressLine()).isEqualTo(Check.MATCH);
        assertThat(c.postalCode()).isEqualTo(Check.NO_MATCH);
        assertThat(c.avs()).isEqualTo(Check.PARTIAL);
        assertThat(c.avsRaw()).isEqualTo("line1=pass;postal=fail");
        assertThat(c.cvc()).isEqualTo(Check.MATCH);
        assertThat(c.cvcRaw()).isEqualTo("pass");
        assertThat(c.threeDs()).isEqualTo(ThreeDs.AUTHENTICATED);
        assertThat(c.liabilityShift()).isTrue();
        assertThat(c.threeDsVersion()).isEqualTo("2.2.0");
        assertThat(c.threeDsRaw()).isEqualTo("result=authenticated;flow=challenge;eci=05");
        assertThat(c.riskLevel()).isEqualTo("normal");
        assertThat(c.riskScore()).isEqualTo(32);
        // 其余字段照旧
        assertThat(q.fee()).isNotNull();
        assertThat(q.channelChargeId()).isEqualTo("ch_1");
    }

    /** 未填账单地址（checks 为空）、没有 3DS：地址与邮编 UNCHECKED，3DS 未进行、不转移责任。 */
    @Test
    void missingChecksAndNoThreeDs() {
        CardChecks c = StripeJson.cardChecks(
                StripeJson.parse("{\"id\":\"ch_2\",\"payment_method_details\":{\"type\":\"card\",\"card\":{\"checks\":"
                        + "{\"address_line1_check\":null,\"address_postal_code_check\":null,\"cvc_check\":\"unchecked\"},"
                        + "\"three_d_secure\":null}}}"));
        assertThat(c.avs()).isEqualTo(Check.UNCHECKED);
        assertThat(c.avsRaw()).isNull();
        assertThat(c.cvc()).isEqualTo(Check.UNCHECKED);
        assertThat(c.threeDs()).isEqualTo(ThreeDs.NOT_PERFORMED);
        assertThat(c.liabilityShift()).isFalse();
        assertThat(c.riskLevel()).isNull();
    }

    /** 失败扣款（3DS 失败、CVC 不符）也能读出；attempt_acknowledged 记已尝试并转移责任。 */
    @Test
    void failedChargeAndAttemptedThreeDs() {
        var failed = StripeJson.queryResult(StripeJson.parse("{\"id\":\"pi_2\",\"status\":\"requires_payment_method\","
                + "\"amount\":2500,\"last_payment_error\":{\"type\":\"card_error\",\"code\":\"incorrect_cvc\"},"
                + "\"latest_charge\":{\"id\":\"ch_3\",\"balance_transaction\":null,"
                + "\"outcome\":{\"risk_level\":\"elevated\",\"risk_score\":71},"
                + "\"payment_method_details\":{\"type\":\"card\",\"card\":{\"checks\":{\"cvc_check\":\"fail\","
                + "\"address_line1_check\":\"unavailable\",\"address_postal_code_check\":\"unavailable\"},"
                + "\"three_d_secure\":{\"result\":\"failed\",\"version\":\"2.1.0\"}}}}}"));
        assertThat(failed.status()).isEqualTo(PaymentStatus.FAILED);
        assertThat(failed.cardChecks().cvc()).isEqualTo(Check.NO_MATCH);
        assertThat(failed.cardChecks().avs()).isEqualTo(Check.UNAVAILABLE);
        assertThat(failed.cardChecks().threeDs()).isEqualTo(ThreeDs.FAILED);
        assertThat(failed.cardChecks().liabilityShift()).isFalse();

        assertThat(StripeJson.threeDs("attempt_acknowledged")).isEqualTo(ThreeDs.ATTEMPTED);
        assertThat(StripeJson.threeDs("exempted")).isEqualTo(ThreeDs.NOT_PERFORMED);
        assertThat(StripeJson.threeDs("processing_error")).isEqualTo(ThreeDs.FAILED);
    }

    /** latest_charge 未展开（只有 id）或不是卡：没有卡校验。 */
    @Test
    void unexpandedChargeOrNonCardHasNoChecks() {
        assertThat(StripeJson.queryResult(StripeJson.parse(pi("processing", "\"ch_9\"")))
                        .cardChecks())
                .isNull();
        assertThat(StripeJson.queryResult(StripeJson.parse(pi(
                                "succeeded",
                                "{\"id\":\"ch_8\",\"payment_method_details\":{\"type\":\"us_bank_account\","
                                        + "\"us_bank_account\":{}}}")))
                        .cardChecks())
                .isNull();
    }
}
