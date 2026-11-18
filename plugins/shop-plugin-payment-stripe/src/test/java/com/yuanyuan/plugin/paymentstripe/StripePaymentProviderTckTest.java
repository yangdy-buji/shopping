package com.yuanyuan.plugin.paymentstripe;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.spi.payment.WebhookRequest;
import com.yuanyuan.spi.tck.payment.PaymentProviderTck;
import com.yuanyuan.spi.tck.payment.RecordingHttpServer.Request;
import com.yuanyuan.spi.tck.payment.RecordingHttpServer.Response;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Stripe 包的契约测试：继承支付 TCK，按 Stripe 的应答形态扮演渠道。 */
class StripePaymentProviderTckTest extends PaymentProviderTck {

    @Override
    protected Map<String, String> settings(String baseUrl) {
        return Map.of("base-url", baseUrl, "max-network-retries", "0");
    }

    @Override
    protected Map<String, String> credentials() {
        return Map.of("apiKey", "sk_test_tck", "webhookSecret", "whsec_tck");
    }

    @Override
    protected String idempotencyHeader() {
        return "Idempotency-Key";
    }

    @Override
    protected Response respond(Request r, Scenario s) {
        return switch (s) {
            case OK -> ok(r);
            case DECLINED ->
                Response.json(
                        402,
                        "{\"error\":{\"type\":\"card_error\",\"code\":\"card_declined\",\"decline_code\":\"insufficient_funds\","
                                + "\"message\":\"declined\"}}");
            case ALREADY_REFUNDED -> error(400, "invalid_request_error", "charge_already_refunded");
            case NOT_FOUND -> error(404, "invalid_request_error", "resource_missing");
            case BAD_STATE -> error(400, "invalid_request_error", "parameter_invalid_empty");
            case AUTH_FAILED -> error(401, "invalid_request_error", null);
            case RATE_LIMITED -> error(429, "invalid_request_error", "rate_limit");
            case SERVER_ERROR -> error(500, "api_error", null);
        };
    }

    private static Response ok(Request r) {
        String p = r.pathOnly();
        if (p.startsWith("/v1/payment_intents")) {
            return Response.json(
                    "{\"id\":\"pi_tck\",\"object\":\"payment_intent\",\"status\":\"requires_payment_method\","
                            + "\"amount\":1000,\"currency\":\"usd\",\"client_secret\":\"pi_tck_secret\"}");
        }
        if (p.startsWith("/v1/refunds")) {
            return Response.json("{\"id\":\"re_tck\",\"object\":\"refund\",\"status\":\"succeeded\",\"amount\":100,"
                    + "\"currency\":\"usd\"}");
        }
        if (p.startsWith("/v1/disputes")) {
            return Response.json(
                    "{\"id\":\"dp_tck\",\"object\":\"dispute\",\"status\":\"needs_response\",\"amount\":1000,"
                            + "\"currency\":\"usd\",\"charge\":\"ch_tck\"}");
        }
        return Response.json("{\"id\":\"obj_tck\"}");
    }

    private static Response error(int status, String type, String code) {
        return Response.json(
                status,
                "{\"error\":{\"type\":\"" + type + "\"" + (code == null ? "" : ",\"code\":\"" + code + "\"")
                        + ",\"message\":\"tck\"}}");
    }

    @Override
    protected WebhookRequest badlySignedWebhook() {
        return new WebhookRequest(
                Map.of("stripe-signature", "t=1,v1=deadbeef"),
                "{\"id\":\"evt_1\",\"type\":\"payment_intent.succeeded\"}".getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void packageIsTheCriticalStripeConnector() {
        assertThat(packageUnderTest().code()).isEqualTo("payment-stripe");
        assertThat(packageUnderTest().type()).isEqualTo("connector");
        assertThat(packageUnderTest().critical()).isTrue();
        assertThat(provider().descriptor().code()).isEqualTo("stripe");
    }
}
