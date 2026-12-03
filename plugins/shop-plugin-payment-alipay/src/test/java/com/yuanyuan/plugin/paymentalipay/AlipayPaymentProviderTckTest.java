package com.yuanyuan.plugin.paymentalipay;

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

/**
 * 支付宝包的契约测试：继承支付 TCK，按经典网关的应答形态扮演渠道（应答一律 HTTP 200，看 code / sub_code；应答验签在 {@link AlipayFlowTest} 里测）。
 * 建单只在本地签跳转地址、交易不存在按等待付款、没有付款失败状态（{@link #createCallsChannel()} 等三个钩子）。
 */
class AlipayPaymentProviderTckTest extends PaymentProviderTck {

    static final Currency CNY = Currency.getInstance("CNY");

    @Override
    protected Map<String, String> settings(String baseUrl) {
        return Map.of(
                "gateway-url", baseUrl + "/gateway.do",
                "app-id", "2021000000000001",
                "notify-url", "https://api.example.test/webhooks/payment/alipay/alipay-main",
                "return-url", "https://www.example.test/checkout/result?parent={parent}",
                "verify-responses", "false");
    }

    @Override
    protected Map<String, String> credentials() {
        return Map.of(
                "appPrivateKey", TestKeys.privatePem(TestKeys.APP),
                "alipayPublicKey", TestKeys.publicPem(TestKeys.ALIPAY));
    }

    @Override
    protected String idempotencyHeader() {
        return "X-Unused";
    }

    /** 幂等键在 biz_content 里：退款取 out_request_no，其余取 out_trade_no。 */
    @Override
    protected String idempotencyKey(Request r) {
        if (r.body() == null || r.body().isBlank()) {
            return null;
        }
        String biz = AlipayCrypto.parseForm(r.body().getBytes(StandardCharsets.UTF_8))
                .get("biz_content");
        if (biz == null) {
            return null;
        }
        JsonNode n = AlipayPaymentProvider.JSON.readTree(biz);
        if (n.has("out_request_no")) {
            return n.path("out_request_no").asString();
        }
        return n.has("out_trade_no") ? n.path("out_trade_no").asString() : null;
    }

    @Override
    protected boolean hasConfirmStep() {
        return false;
    }

    @Override
    protected boolean createCallsChannel() {
        return false;
    }

    @Override
    protected boolean unknownPaymentIsAwaiting() {
        return true;
    }

    @Override
    protected boolean reportsDeclines() {
        return false;
    }

    @Override
    protected CreatePaymentRequest createRequest() {
        return new CreatePaymentRequest(
                "TXN-TCK-1",
                "PAY-TCK-1",
                Money.of("10.00", CNY),
                EnumSet.of(MethodType.ALIPAY),
                null,
                null,
                null,
                null,
                null,
                "P-TCK-1",
                Map.of(),
                null,
                "web");
    }

    @Override
    protected RefundRequest refundRequest() {
        return new RefundRequest(
                "ATT-TCK-1", "R-TCK-1", "PAYTCK1", "CHGTCK1", Money.of("1.00", CNY), "requested", Map.of());
    }

    @Override
    protected Response respond(Request r, Scenario s) {
        String method = AlipayCrypto.parseForm(r.body().getBytes(StandardCharsets.UTF_8))
                .getOrDefault("method", "");
        boolean refund = method.equals("alipay.trade.refund");
        return switch (s) {
            case OK, DECLINED -> ok(method);
            case ALREADY_REFUNDED -> refund ? error(method, "40004", "ACQ.TRADE_STATUS_ERROR") : ok(method);
            case NOT_FOUND -> error(method, "40004", "ACQ.TRADE_NOT_EXIST");
            case BAD_STATE -> error(method, "40004", "ACQ.TRADE_HAS_CLOSE");
            case AUTH_FAILED -> error(method, "40002", "isv.invalid-signature");
            case RATE_LIMITED -> error(method, "20000", "isp.call-limited");
            case SERVER_ERROR -> error(method, "20000", "isp.unknow-error");
        };
    }

    private static Response ok(String method) {
        return switch (method) {
            case "alipay.trade.query" -> wrap(method, order("TRADE_SUCCESS"));
            case "alipay.trade.refund" ->
                wrap(
                        method,
                        "{\"code\":\"10000\",\"msg\":\"Success\",\"out_trade_no\":\"PAYTCK1\",\"trade_no\":\"2026T1\","
                                + "\"fund_change\":\"Y\",\"refund_fee\":\"1.00\"}");
            default -> wrap(method, "{\"code\":\"10000\",\"msg\":\"Success\"}");
        };
    }

    static String order(String status) {
        return "{\"code\":\"10000\",\"msg\":\"Success\",\"out_trade_no\":\"PAYTCK1\",\"trade_no\":\"2026T1\","
                + "\"trade_status\":\"" + status + "\",\"total_amount\":\"10.00\"}";
    }

    private static Response error(String method, String code, String sub) {
        return wrap(
                method, "{\"code\":\"" + code + "\",\"msg\":\"tck\",\"sub_code\":\"" + sub + "\",\"sub_msg\":\"tck\"}");
    }

    private static Response wrap(String method, String node) {
        return Response.json("{\"" + method.replace('.', '_') + "_response\":" + node + "}");
    }

    @Override
    protected WebhookRequest badlySignedWebhook() {
        return new WebhookRequest(
                Map.of("content-type", "application/x-www-form-urlencoded"),
                ("notify_type=trade_status_sync&app_id=2021000000000001&out_trade_no=PAYTCK1&trade_status=TRADE_SUCCESS"
                                + "&total_amount=10.00&sign_type=RSA2&sign=YmFk")
                        .getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void packageIsTheNonCriticalAlipayConnector() {
        assertThat(packageUnderTest().code()).isEqualTo("payment-alipay");
        assertThat(packageUnderTest().critical()).isFalse();
        assertThat(provider().descriptor().code()).isEqualTo("alipay");
        assertThat(provider().clientConfig(ctx())).isEmpty();
        assertThat(provider().disputes()).isEmpty();
        assertThat(provider().wallet()).isEmpty();
    }
}
