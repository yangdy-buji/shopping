package com.yuanyuan.plugin.paymentwechatpay;

import com.yuanyuan.common.Money;
import com.yuanyuan.spi.payment.CreatePaymentRequest;
import com.yuanyuan.spi.payment.MethodType;
import com.yuanyuan.spi.payment.PaymentSplit;
import com.yuanyuan.spi.payment.RefundRequest;
import com.yuanyuan.spi.payment.SplitRef;
import com.yuanyuan.spi.payment.WebhookRequest;
import com.yuanyuan.spi.tck.payment.PaymentProviderTck;
import com.yuanyuan.spi.tck.payment.RecordingHttpServer.Request;
import com.yuanyuan.spi.tck.payment.RecordingHttpServer.Response;
import java.nio.charset.StandardCharsets;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.JsonNode;

/** 平台收付通提供方的契约测试（iteration-5 #1070）。 */
class WechatEcommerceTckTest extends PaymentProviderTck {

    private static final Money TEN = Money.of("10.00", WechatPayMapping.CNY);

    @Override
    protected String providerCode() {
        return "wechatpay-ecommerce";
    }

    @Override
    protected Map<String, String> settings(String baseUrl) {
        return Map.of(
                "base-url", baseUrl,
                "mchid", "1900000001",
                "appid", "wx-tck-app",
                "merchant-serial-no", "SERIAL-TCK",
                "notify-url", "https://api.example.test/webhooks/payment/wechatpay-ecommerce/main",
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
    protected String idempotencyHeader() {
        return "X-Unused";
    }

    @Override
    protected String idempotencyKey(Request r) {
        if (r.body() == null || r.body().isBlank()) {
            return null;
        }
        JsonNode n = WechatPayPaymentProvider.JSON.readTree(r.body());
        return n.has("out_refund_no")
                ? n.path("out_refund_no").asString()
                : n.path("combine_out_trade_no").asString(null);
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
                TEN,
                EnumSet.of(MethodType.WECHAT_PAY),
                null,
                null,
                null,
                null,
                null,
                "P-TCK-1",
                Map.of(),
                "o-tck-openid",
                "miniprogram",
                null,
                List.of(new PaymentSplit("TXN-TCK-1_01", "1900000109", TEN, Money.zero(WechatPayMapping.CNY))));
    }

    @Override
    protected RefundRequest refundRequest() {
        return new RefundRequest(
                "ATT-TCK-1",
                "R-TCK-1",
                "PAYTCK1",
                "PAYTCK1",
                Money.of("1.00", WechatPayMapping.CNY),
                "requested",
                Map.of(),
                new SplitRef("PAYTCK1", "PAYTCK1_01", "1900000109"));
    }

    @Override
    protected Response respond(Request r, Scenario s) {
        String p = r.pathOnly();
        return switch (s) {
            case OK -> ok(p);
            case DECLINED -> Response.json(combine("PAYERROR"));
            case ALREADY_REFUNDED -> p.endsWith("/refunds/apply") ? error(400, "INVALID_REQUEST") : ok(p);
            case NOT_FOUND -> error(404, "ORDER_NOT_EXIST");
            case BAD_STATE -> error(400, "ORDER_CLOSED");
            case AUTH_FAILED -> error(401, "SIGN_ERROR");
            case RATE_LIMITED -> error(429, "FREQUENCY_LIMITED");
            case SERVER_ERROR -> error(500, "SYSTEM_ERROR");
        };
    }

    private static Response ok(String p) {
        if (p.equals("/v3/combine-transactions/jsapi")) {
            return Response.json("{\"prepay_id\":\"wx-prepay-tck\"}");
        }
        if (p.startsWith("/v3/combine-transactions/out-trade-no/")) {
            return Response.json(combine("SUCCESS"));
        }
        return Response.json("{\"refund_id\":\"1\",\"out_refund_no\":\"ATT-TCK-1\"}");
    }

    private static String combine(String state) {
        return "{\"combine_out_trade_no\":\"PAYTCK1\",\"sub_orders\":[{\"mchid\":\"1900000001\",\"sub_mchid\":\"1900000109\","
                + "\"out_trade_no\":\"PAYTCK1_01\",\"transaction_id\":\"4200000001\",\"trade_state\":\"" + state
                + "\",\"amount\":{\"total_amount\":1000,\"payer_amount\":1000,\"currency\":\"CNY\"}}]}";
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
                "{\"id\":\"EV-1\",\"event_type\":\"TRANSACTION.SUCCESS\"}".getBytes(StandardCharsets.UTF_8));
    }
}
