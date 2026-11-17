package com.yuanyuan.plugin.paymentpaypal;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.spi.payment.WebhookRequest;
import com.yuanyuan.spi.tck.payment.PaymentProviderTck;
import com.yuanyuan.spi.tck.payment.RecordingHttpServer.Request;
import com.yuanyuan.spi.tck.payment.RecordingHttpServer.Response;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** PayPal 包的契约测试：继承支付 TCK，按 PayPal REST 的应答形态扮演渠道。 */
class PayPalPaymentProviderTckTest extends PaymentProviderTck {

    static final String ORDER_CAPTURED =
            "{\"id\":\"PAYTCK1\",\"status\":\"COMPLETED\",\"purchase_units\":[{\"reference_id\":"
                    + "\"default\",\"amount\":{\"currency_code\":\"USD\",\"value\":\"10.00\"},\"payments\":{\"captures\":[{\"id\":"
                    + "\"CHGTCK1\",\"status\":\"COMPLETED\",\"amount\":{\"currency_code\":\"USD\",\"value\":\"10.00\"}}]}}]}";

    @Override
    protected Map<String, String> settings(String baseUrl) {
        return Map.of("base-url", baseUrl, "client-id", "tck-client", "webhook-verification", "api");
    }

    @Override
    protected Map<String, String> credentials() {
        return Map.of("clientSecret", "tck-secret", "webhookId", "WH-TCK");
    }

    @Override
    protected String idempotencyHeader() {
        return "PayPal-Request-Id";
    }

    @Override
    protected Response respond(Request r, Scenario s) {
        if (r.pathOnly().equals("/v1/oauth2/token")) {
            return Response.json("{\"access_token\":\"tok-tck\",\"expires_in\":32400}");
        }
        return switch (s) {
            case OK -> ok(r);
            case DECLINED -> issue(422, "INSTRUMENT_DECLINED");
            case ALREADY_REFUNDED -> issue(422, "CAPTURE_FULLY_REFUNDED");
            case NOT_FOUND -> issue(404, "RESOURCE_NOT_FOUND");
            case BAD_STATE -> issue(422, "ORDER_NOT_APPROVED");
            case AUTH_FAILED -> Response.json(401, "{\"error\":\"invalid_token\"}");
            case RATE_LIMITED -> issue(429, "RATE_LIMIT_REACHED");
            case SERVER_ERROR -> issue(500, "INTERNAL_SERVER_ERROR");
        };
    }

    private static Response ok(Request r) {
        String p = r.pathOnly();
        if (p.equals("/v1/notifications/verify-webhook-signature")) {
            return Response.json("{\"verification_status\":\"FAILURE\"}");
        }
        if (p.equals("/v2/checkout/orders")) {
            return Response.json("{\"id\":\"ORDTCK\",\"status\":\"CREATED\",\"purchase_units\":[{\"amount\":{"
                    + "\"currency_code\":\"USD\",\"value\":\"10.00\"},\"custom_id\":\"bind\"}],\"links\":[{\"rel\":\"approve\","
                    + "\"href\":\"https://www.sandbox.paypal.com/checkoutnow?token=ORDTCK\"}]}");
        }
        if (p.startsWith("/v2/checkout/orders/")) {
            return Response.json(ORDER_CAPTURED);
        }
        if (p.startsWith("/v2/payments/captures/")) {
            return Response.json(
                    201,
                    "{\"id\":\"RFTCK\",\"status\":\"COMPLETED\",\"amount\":{\"currency_code\":\"USD\","
                            + "\"value\":\"1.00\"}}");
        }
        if (p.endsWith("/provide-evidence")) {
            return new Response(204, null, null);
        }
        if (p.startsWith("/v1/customer/disputes/")) {
            return Response.json("{\"dispute_id\":\"DPTCK1\",\"status\":\"UNDER_REVIEW\",\"dispute_amount\":{"
                    + "\"currency_code\":\"USD\",\"value\":\"10.00\"}}");
        }
        return Response.json("{}");
    }

    private static Response issue(int status, String issue) {
        return Response.json(status, "{\"name\":\"ERR\",\"details\":[{\"issue\":\"" + issue + "\"}]}");
    }

    @Override
    protected WebhookRequest badlySignedWebhook() {
        return new WebhookRequest(
                Map.of(
                        "paypal-transmission-sig", "bad",
                        "paypal-transmission-id", "t1",
                        "paypal-transmission-time", "2026-11-17T00:00:00Z",
                        "paypal-auth-algo", "SHA256withRSA",
                        "paypal-cert-url", "https://api.sandbox.paypal.com/cert.pem"),
                "{\"id\":\"WH-1\",\"event_type\":\"PAYMENT.CAPTURE.COMPLETED\",\"resource\":{}}"
                        .getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void packageIsTheCriticalPayPalConnector() {
        assertThat(packageUnderTest().code()).isEqualTo("payment-paypal");
        assertThat(packageUnderTest().critical()).isTrue();
        assertThat(provider().descriptor().code()).isEqualTo("paypal");
        assertThat(provider().clientConfig(ctx()))
                .containsEntry("clientId", "tck-client")
                .containsEntry("environment", "mock");
    }
}
