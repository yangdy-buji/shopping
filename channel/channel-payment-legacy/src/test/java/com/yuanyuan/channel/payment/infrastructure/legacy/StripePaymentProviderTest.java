package com.yuanyuan.channel.payment.infrastructure.legacy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.stripe.exception.ApiConnectionException;
import com.stripe.exception.ApiException;
import com.stripe.exception.AuthenticationException;
import com.stripe.exception.InvalidRequestException;
import com.stripe.exception.PermissionException;
import com.stripe.exception.RateLimitException;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelCreatePaymentCommand;
import com.yuanyuan.channel.payment.api.ChannelPaymentError;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;

/** 验签（自签样本）、渠道错误翻译、未配置密钥时的行为；不访问网络。 */
class StripePaymentProviderTest {

    static final String SECRET = "whsec_unit_test";

    static StripePaymentProvider provider(String apiKey, String secret) {
        return new StripePaymentProvider(
                new StripeProperties(apiKey, "http://127.0.0.1:1", secret, 100, 100, 0, 300, null));
    }

    static String sign(String payload, long ts, String secret) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return "t=" + ts + ",v1="
                + HexFormat.of().formatHex(mac.doFinal((ts + "." + payload).getBytes(StandardCharsets.UTF_8)));
    }

    static final String PAYLOAD = "{\"id\":\"evt_1\",\"type\":\"payment_intent.succeeded\",\"created\":1767225600,"
            + "\"data\":{\"object\":{\"id\":\"pi_1\",\"amount\":100,\"amount_received\":100,\"currency\":\"usd\"}}}";

    @Test
    void verifiesSignatureAndParses() throws Exception {
        StripePaymentProvider p = provider("sk_test_1", SECRET);
        long now = Instant.now().getEpochSecond();
        var w = p.parseWebhook(
                Map.of("stripe-signature", sign(PAYLOAD, now, SECRET)), PAYLOAD.getBytes(StandardCharsets.UTF_8));
        assertThat(w.channelEventId()).isEqualTo("evt_1");
        assertThat(w.event().channelPaymentId()).isEqualTo("pi_1");
        assertThat(p.code()).isEqualTo("stripe");
    }

    @Test
    void rejectsBadMissingStaleSignaturesAndMissingSecret() throws Exception {
        StripePaymentProvider p = provider("sk_test_1", SECRET);
        byte[] body = PAYLOAD.getBytes(StandardCharsets.UTF_8);
        long now = Instant.now().getEpochSecond();
        assertSignatureInvalid(
                () -> p.parseWebhook(Map.of("stripe-signature", sign(PAYLOAD, now, "whsec_other")), body));
        assertSignatureInvalid(() -> p.parseWebhook(Map.of(), body));
        assertSignatureInvalid(() -> p.parseWebhook(null, null));
        assertSignatureInvalid(() ->
                p.parseWebhook(Map.of("stripe-signature", sign(PAYLOAD, now - 3600, SECRET)), body));
        assertSignatureInvalid(() ->
                provider("sk_test_1", "").parseWebhook(Map.of("stripe-signature", sign(PAYLOAD, now, SECRET)), body));
        String notJson = "not json";
        assertSignatureInvalid(() -> p.parseWebhook(
                Map.of("stripe-signature", sign(notJson, now, SECRET)), notJson.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void missingApiKeyIsChannelUnavailable() {
        StripePaymentProvider p = provider("", SECRET);
        assertThatThrownBy(() -> p.createPayment(new ChannelCreatePaymentCommand(
                        "stripe", "TXN1", "PAY1", Money.usd("1.00"), null, null, null, null, null, null, null, null)))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).code())
                .isEqualTo(ChannelPaymentError.CHANNEL_PAYMENT_UNAVAILABLE.code());
        assertThatThrownBy(() -> p.inspect(" "))
                .extracting(e -> ((BizException) e).code())
                .isEqualTo(ChannelPaymentError.CHANNEL_PAYMENT_TOKEN_INVALID.code());
    }

    @Test
    void unreachableChannelIsUnavailable() {
        StripePaymentProvider p = provider("sk_test_1", SECRET);
        assertThatThrownBy(() -> p.queryPayment("pi_1"))
                .extracting(e -> ((BizException) e).code())
                .isEqualTo(ChannelPaymentError.CHANNEL_PAYMENT_UNAVAILABLE.code());
    }

    @Test
    void translatesStripeErrors() {
        assertThat(StripePaymentProvider.translate(new InvalidRequestException(
                                "x", null, "req", "payment_intent_unexpected_state", 400, null))
                        .code())
                .isEqualTo(ChannelPaymentError.CHANNEL_PAYMENT_STATE.code());
        assertThat(StripePaymentProvider.translate(
                                new InvalidRequestException("x", null, "req", "resource_missing", 404, null))
                        .code())
                .isEqualTo(ChannelPaymentError.CHANNEL_PAYMENT_TOKEN_INVALID.code());
        assertThat(StripePaymentProvider.translate(new InvalidRequestException("x", null, "req", "other", 400, null))
                        .code())
                .isEqualTo(ChannelPaymentError.CHANNEL_PAYMENT_STATE.code());
        assertThat(StripePaymentProvider.translate(new ApiConnectionException("down"))
                        .code())
                .isEqualTo(ChannelPaymentError.CHANNEL_PAYMENT_UNAVAILABLE.code());
        assertThat(StripePaymentProvider.translate(new ApiException("5xx", "req", "api_error", 500, null))
                        .code())
                .isEqualTo(ChannelPaymentError.CHANNEL_PAYMENT_UNAVAILABLE.code());
    }

    /** review 跟进 B（变更 iteration-4 #184）：已全额退款、鉴权失败、限流各自独立的错误码。 */
    @Test
    void translatesAlreadyRefundedAuthAndRateLimit() {
        assertThat(StripePaymentProvider.translate(
                                new InvalidRequestException("x", null, "req", "charge_already_refunded", 400, null))
                        .code())
                .isEqualTo(ChannelPaymentError.CHANNEL_PAYMENT_ALREADY_REFUNDED.code());
        assertThat(StripePaymentProvider.translate(new AuthenticationException("bad key", "req", null, 401))
                        .code())
                .isEqualTo(ChannelPaymentError.CHANNEL_PAYMENT_AUTH_FAILED.code());
        assertThat(StripePaymentProvider.translate(new PermissionException("no", "req", null, 403))
                        .code())
                .isEqualTo(ChannelPaymentError.CHANNEL_PAYMENT_AUTH_FAILED.code());
        assertThat(StripePaymentProvider.translate(
                                new RateLimitException("slow down", null, "req", "rate_limit", 429, null))
                        .code())
                .isEqualTo(ChannelPaymentError.CHANNEL_PAYMENT_RATE_LIMITED.code());
        assertThat(ChannelPaymentError.CHANNEL_PAYMENT_RATE_LIMITED.category())
                .isEqualTo(com.yuanyuan.common.ErrorCategory.UNAVAILABLE);
    }

    /** 渠道错误计数：鉴权失败与限流按 kind 计入 shop_payment_channel_errors_total。 */
    @Test
    void countsChannelErrorsByKind() {
        var registry = new io.micrometer.core.instrument.simple.SimpleMeterRegistry();
        StripePaymentProvider p = new StripePaymentProvider(
                new StripeProperties("", "http://127.0.0.1:1", SECRET, 100, 100, 0, 300, null), registry);
        // 未配置 key：调用即报不可用（不经 Stripe 异常，不计数）
        assertThatThrownBy(() -> p.queryPayment("pi_1")).isInstanceOf(BizException.class);
        StripePaymentProvider live = new StripePaymentProvider(
                new StripeProperties("sk_test_x", "http://127.0.0.1:1", SECRET, 100, 100, 0, 300, null), registry);
        assertThatThrownBy(() -> live.queryPayment("pi_1"))
                .extracting(e -> ((BizException) e).code())
                .isEqualTo(ChannelPaymentError.CHANNEL_PAYMENT_UNAVAILABLE.code());
        assertThat(registry.counter("shop_payment_channel_errors", "provider", "stripe", "kind", "unavailable")
                        .count())
                .isEqualTo(1.0);
    }

    static void assertSignatureInvalid(org.assertj.core.api.ThrowableAssert.ThrowingCallable c) {
        assertThatThrownBy(c)
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).code())
                .isEqualTo(ChannelPaymentError.CHANNEL_PAYMENT_WEBHOOK_SIGNATURE_INVALID.code());
    }
}
