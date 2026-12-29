package com.yuanyuan.plugin.paymentwechatpay;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.common.Money;
import com.yuanyuan.spi.payment.CreatePaymentRequest;
import com.yuanyuan.spi.payment.MethodType;
import com.yuanyuan.spi.payment.RefundRequest;
import com.yuanyuan.spi.payment.WebhookRequest;
import com.yuanyuan.spi.tck.payment.PaymentProviderTck;
import com.yuanyuan.spi.tck.payment.RecordingHttpServer.Request;
import com.yuanyuan.spi.tck.payment.RecordingHttpServer.Response;
import java.nio.charset.StandardCharsets;
import java.util.Currency;
import java.util.EnumSet;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** 微信支付包的契约测试：继承支付 TCK，按 APIv3 的应答形态扮演渠道（应答验签在 {@link WechatPayFlowTest} 里测）。 */
class WechatPayPaymentProviderTckTest extends PaymentProviderTck {

    static final Currency CNY = Currency.getInstance("CNY");

    @Override
    protected Map<String, String> settings(String baseUrl) {
        return Map.of(
                "base-url", baseUrl,
                "mchid", "1900000001",
                "appid", "wx-tck-app",
                "merchant-serial-no", "SERIAL-TCK",
                "notify-url", "https://api.example.test/webhooks/payment/wechatpay/wechatpay-main",
                "verify-responses", "false");
    }

    @Override
    protected Map<String, String> credentials() {
        return Map.of(
                "merchantPrivateKey", TestKeys.privatePem(TestKeys.MERCHANT),
                "apiV3Key", TestKeys.API_V3_KEY,
                "wechatpayPublicKey", TestKeys.publicPem(TestKeys.PLATFORM));
    }

    @Override
    protected String providerCode() {
        return "wechatpay";
    }

    @Override
    protected String idempotencyHeader() {
        return "X-Unused";
    }

    /** 幂等键在请求体里：退款取 out_refund_no，建单取 out_trade_no。 */
    @Override
    protected String idempotencyKey(Request r) {
        if (r.body() == null || r.body().isBlank()) {
            return null;
        }
        JsonNode n = WechatPayPaymentProvider.JSON.readTree(r.body());
        if (n.has("out_refund_no")) {
            return n.path("out_refund_no").asString();
        }
        return n.has("out_trade_no") ? n.path("out_trade_no").asString() : null;
    }

    @Override
    protected boolean hasConfirmStep() {
        return false;
    }

    @Override
    protected CreatePaymentRequest createRequest() {
        return new CreatePaymentRequest(
                "TXN-TCK-1",
                "PAY-TCK-1",
                Money.of("10.00", CNY),
                EnumSet.of(MethodType.WECHAT_PAY),
                null,
                null,
                null,
                null,
                null,
                "P-TCK-1",
                Map.of(),
                "o-tck-openid",
                "miniprogram");
    }

    @Override
    protected RefundRequest refundRequest() {
        return new RefundRequest(
                "ATT-TCK-1", "R-TCK-1", "PAYTCK1", "CHGTCK1", Money.of("1.00", CNY), "requested", Map.of());
    }

    @Override
    protected Response respond(Request r, Scenario s) {
        String p = r.pathOnly();
        boolean refund = p.equals("/v3/refund/domestic/refunds");
        boolean orderQuery =
                p.startsWith("/v3/pay/transactions/out-trade-no/") && r.method().equals("GET");
        return switch (s) {
            case OK -> ok(r);
            case DECLINED -> orderQuery ? Response.json(order("PAYERROR")) : ok(r);
            case ALREADY_REFUNDED -> refund ? error(400, "INVALID_REQUEST") : ok(r);
            case NOT_FOUND -> error(404, "ORDER_NOT_EXIST");
            case BAD_STATE -> error(400, "ORDER_CLOSED");
            case AUTH_FAILED -> error(401, "SIGN_ERROR");
            case RATE_LIMITED -> error(429, "FREQUENCY_LIMITED");
            case SERVER_ERROR -> error(500, "SYSTEM_ERROR");
        };
    }

    private static Response ok(Request r) {
        String p = r.pathOnly();
        if (p.equals("/v3/pay/transactions/jsapi")) {
            return Response.json("{\"prepay_id\":\"wx-prepay-tck\"}");
        }
        if (p.equals("/v3/pay/transactions/native")) {
            return Response.json("{\"code_url\":\"weixin://wxpay/bizpayurl?pr=tck\"}");
        }
        if (p.endsWith("/close")) {
            return new Response(204, null, null);
        }
        if (p.startsWith("/v3/pay/transactions/out-trade-no/")) {
            return Response.json(order("SUCCESS"));
        }
        if (p.startsWith("/v3/refund/domestic/refunds")) {
            return Response.json(
                    "{\"refund_id\":\"50300001\",\"out_refund_no\":\"ATT-TCK-1\",\"status\":\"PROCESSING\","
                            + "\"amount\":{\"refund\":100,\"total\":1000,\"currency\":\"CNY\"}}");
        }
        return Response.json("{}");
    }

    static String order(String state) {
        return "{\"out_trade_no\":\"PAYTCK1\",\"transaction_id\":\"4200000001\",\"trade_state\":\"" + state
                + "\",\"amount\":{\"total\":1000,\"payer_total\":1000,\"currency\":\"CNY\"}}";
    }

    private static Response error(int status, String code) {
        return Response.json(status, "{\"code\":\"" + code + "\",\"message\":\"tck\"}");
    }

    @Override
    protected WebhookRequest badlySignedWebhook() {
        return new WebhookRequest(
                Map.of(
                        "wechatpay-timestamp", String.valueOf(System.currentTimeMillis() / 1000),
                        "wechatpay-nonce", "n1",
                        "wechatpay-signature", "YmFk",
                        "wechatpay-serial", "PUB_KEY_ID_TCK"),
                ("{\"id\":\"EV-1\",\"event_type\":\"TRANSACTION.SUCCESS\",\"resource\":{\"algorithm\":\"AEAD_AES_256_GCM\","
                                + "\"ciphertext\":\"x\",\"nonce\":\"n\"}}")
                        .getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void packageIsTheNonCriticalWechatPayConnector() {
        assertThat(packageUnderTest().code()).isEqualTo("payment-wechatpay");
        assertThat(packageUnderTest().critical()).isFalse();
        assertThat(provider().descriptor().code()).isEqualTo("wechatpay");
        assertThat(provider().clientConfig(ctx())).containsExactly(Map.entry("appId", "wx-tck-app"));
        assertThat(provider().disputes()).isEmpty();
        assertThat(provider().wallet()).isEmpty();
    }
}
