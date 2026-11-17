package com.yuanyuan.channel.payment.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.channel.payment.api.ChannelPaymentError;
import com.yuanyuan.common.BizException;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.payment.PaymentReasons;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

/** 错误翻译表（平台 SPI 计划 M5 步骤 3）与指标；模型枚举逐一同名。 */
class PaymentErrorTranslatorTest {

    final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    final PaymentErrorTranslator t = new PaymentErrorTranslator(meters);

    String code(SpiException e) {
        return t.translate("stripe", e).code();
    }

    @Test
    void mapsEveryKindLikeTheLegacyImplementations() {
        assertThat(code(SpiException.retryable("x"))).isEqualTo("CHANNEL_PAYMENT_UNAVAILABLE");
        assertThat(code(SpiException.unknownOutcome("timeout", null))).isEqualTo("CHANNEL_PAYMENT_UNAVAILABLE");
        assertThat(code(SpiException.rateLimited("429", null))).isEqualTo("CHANNEL_PAYMENT_RATE_LIMITED");
        assertThat(code(SpiException.authFailed("401"))).isEqualTo("CHANNEL_PAYMENT_AUTH_FAILED");
        assertThat(code(SpiException.accountSuspended("x"))).isEqualTo("CHANNEL_PAYMENT_AUTH_FAILED");
        assertThat(code(SpiException.invalidRequest(PaymentReasons.TOKEN_INVALID, "x")))
                .isEqualTo("CHANNEL_PAYMENT_TOKEN_INVALID");
        assertThat(code(SpiException.invalidRequest(PaymentReasons.STATE, "x"))).isEqualTo("CHANNEL_PAYMENT_STATE");
        assertThat(code(SpiException.invalidRequest("x"))).isEqualTo("CHANNEL_PAYMENT_STATE");
        assertThat(code(SpiException.invalidRequest(PaymentReasons.WEBHOOK_SIGNATURE_INVALID, "x")))
                .isEqualTo("CHANNEL_PAYMENT_WEBHOOK_SIGNATURE_INVALID");
        assertThat(code(SpiException.businessRejected(PaymentReasons.ALREADY_REFUNDED, "x")))
                .isEqualTo("CHANNEL_PAYMENT_ALREADY_REFUNDED");
        assertThat(code(SpiException.unsupported("wallet"))).isEqualTo("CHANNEL_PAYMENT_PROVIDER_UNKNOWN");
    }

    @Test
    void runtimeRejectionsCarryNotSentAndAreNotCounted() {
        BizException e = t.translate("stripe", SpiException.notSent("circuit open: stripe"));
        assertThat(e.code()).isEqualTo("CHANNEL_PAYMENT_UNAVAILABLE");
        assertThat(ChannelPaymentError.notSent(e)).isTrue();
        assertThat(meters.find("shop_payment_channel_errors").counter()).isNull();
        assertThat(ChannelPaymentError.notSent(t.translate("stripe", SpiException.unknownOutcome("t", null))))
                .isFalse();
    }

    @Test
    void countsChannelErrorsByKind() {
        t.translate("paypal", SpiException.authFailed("x"));
        t.translate("paypal", SpiException.rateLimited("x", null));
        t.translate("paypal", SpiException.unknownOutcome("x", null));
        t.translate("paypal", SpiException.invalidRequest(PaymentReasons.STATE, "x"));
        for (String kind : new String[] {"auth", "rate_limited", "unavailable"}) {
            assertThat(meters.get("shop_payment_channel_errors")
                            .tags("provider", "paypal", "kind", kind)
                            .counter()
                            .count())
                    .isEqualTo(1.0);
        }
    }

    @Test
    void contractEnumsMirrorThePlatformEnums() {
        assertThat(PaymentSpiMappings.enumsAligned()).isTrue();
    }
}
