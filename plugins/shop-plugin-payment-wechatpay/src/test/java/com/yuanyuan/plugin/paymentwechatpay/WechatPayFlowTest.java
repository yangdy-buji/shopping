package com.yuanyuan.plugin.paymentwechatpay;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.yuanyuan.common.Money;
import com.yuanyuan.spi.BizContext;
import com.yuanyuan.spi.CallBudget;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.ConnectionRef;
import com.yuanyuan.spi.Deadline;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.payment.CreatePaymentRequest;
import com.yuanyuan.spi.payment.EventType;
import com.yuanyuan.spi.payment.FrontAction;
import com.yuanyuan.spi.payment.MethodType;
import com.yuanyuan.spi.payment.ParsedWebhook;
import com.yuanyuan.spi.payment.PaymentDetails;
import com.yuanyuan.spi.payment.PaymentOutcome;
import com.yuanyuan.spi.payment.PaymentReasons;
import com.yuanyuan.spi.payment.PaymentStatus;
import com.yuanyuan.spi.payment.RefundOutcome;
import com.yuanyuan.spi.payment.RefundRequest;
import com.yuanyuan.spi.payment.SettlementBatch;
import com.yuanyuan.spi.payment.WebhookRequest;
import com.yuanyuan.spi.tck.payment.TckCallContexts;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Currency;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** 对进程内签名桩的端到端：请求签名、应答验签、JSAPI 参数包、关单、退款、回调解密、跨北京日账单。 */
class WechatPayFlowTest {

    static final Currency CNY = Currency.getInstance("CNY");

    private StubWechatPay stub;
    private final WechatPayPaymentProvider provider = new WechatPayPaymentProvider();

    @BeforeEach
    void start() throws Exception {
        stub = new StubWechatPay();
    }

    @AfterEach
    void stop() {
        stub.close();
    }

    private Map<String, String> settings() {
        Map<String, String> m = new HashMap<>();
        m.put("base-url", stub.baseUrl());
        m.put("mchid", "1900000001");
        m.put("appid", "wx-app");
        m.put("merchant-serial-no", "SERIAL-1");
        m.put("notify-url", "https://api.example.test/webhooks/payment/wechatpay/wechatpay-main");
        m.put("wechatpay-public-key-id", StubWechatPay.SERIAL);
        return m;
    }

    private static Map<String, String> creds() {
        return Map.of(
                "merchantPrivateKey", TestKeys.privatePem(TestKeys.MERCHANT),
                "apiV3Key", TestKeys.API_V3_KEY,
                "wechatpayPublicKey", TestKeys.publicPem(TestKeys.PLATFORM));
    }

    private CallContext ctx() {
        return TckCallContexts.of(creds(), settings());
    }

    private CallContext ctxAt(Instant now) {
        Clock clock = Clock.fixed(now, ZoneOffset.UTC);
        Map<String, String> c = creds();
        return new CallContext(
                BizContext.of("vsshop.2c"),
                new ConnectionRef("wechatpay-main", "", ConnectionRef.Environment.SANDBOX),
                name -> Optional.ofNullable(c.get(name)),
                new TckCallContexts.MapTokenCache(),
                CallBudget.unlimited(),
                settings(),
                Deadline.after(clock, Duration.ofMinutes(1)),
                clock);
    }

    private static CreatePaymentRequest create(String openid) {
        return create(openid, openid == null ? "web" : "miniprogram");
    }

    private static CreatePaymentRequest create(String openid, String clientType) {
        return new CreatePaymentRequest(
                "TXN1234567890",
                "PAY1",
                Money.of("12.34", CNY),
                EnumSet.of(MethodType.WECHAT_PAY),
                null,
                null,
                null,
                null,
                null,
                "P20261203001",
                Map.of(),
                openid,
                clientType);
    }

    /** cn-#128：平台给了商品描述就原样发（微信小程序购物订单展示它），不用缺省文案。 */
    @Test
    void createSendsTheGoodsDescriptionFromThePlatform() {
        stub.responder = r -> new StubWechatPay.Res(200, "{\"prepay_id\":\"wx1\"}");
        CreatePaymentRequest req = new CreatePaymentRequest(
                "TXN1234567891",
                "PAY1",
                Money.of("0.10", CNY),
                EnumSet.of(MethodType.WECHAT_PAY),
                null,
                null,
                null,
                null,
                "精选好物礼盒 尝鲜装 ×1",
                "P20261203001",
                Map.of(),
                "o-buyer-openid",
                "miniprogram");

        provider.payments().orElseThrow().create(ctx(), req);

        JsonNode body =
                WechatPayPaymentProvider.JSON.readTree(stub.requests.getFirst().body());
        assertThat(body.path("description").asString()).isEqualTo("精选好物礼盒 尝鲜装 ×1");
    }

    @Test
    void jsapiCreateSignsTheRequestAndReturnsAVerifiablePayPackage() {
        stub.responder = r -> new StubWechatPay.Res(200, "{\"prepay_id\":\"wx201410272009395522657a690389285100\"}");
        PaymentOutcome o = provider.payments().orElseThrow().create(ctx(), create("o-buyer-openid"));

        assertThat(o).isInstanceOf(PaymentOutcome.AwaitingMethod.class);
        assertThat(o.channelPaymentId()).isEqualTo("TXN1234567890");
        StubWechatPay.Req req = stub.requests.getFirst();
        assertThat(req.signatureOk()).isTrue();
        assertThat(req.pathAndQuery()).isEqualTo("/v3/pay/transactions/jsapi");
        JsonNode body = WechatPayPaymentProvider.JSON.readTree(req.body());
        assertThat(body.path("amount").path("total").asLong()).isEqualTo(1234);
        assertThat(body.path("amount").path("currency").asString()).isEqualTo("CNY");
        assertThat(body.path("payer").path("openid").asString()).isEqualTo("o-buyer-openid");
        assertThat(body.path("out_trade_no").asString()).isEqualTo("TXN1234567890");
        assertThat(body.path("description").asString()).isEqualTo("订单支付 P20261203001");

        assertThat(o.frontAction().type()).isEqualTo(FrontAction.Type.WECHAT_JSAPI);
        assertThat(o.frontAction().toString()).doesNotContain("prepay_id");
        JsonNode p = WechatPayPaymentProvider.JSON.readTree(o.frontAction().value());
        assertThat(p.path("package").asString()).isEqualTo("prepay_id=wx201410272009395522657a690389285100");
        assertThat(p.path("signType").asString()).isEqualTo("RSA");
        String msg = "wx-app\n" + p.path("timeStamp").asString() + "\n"
                + p.path("nonceStr").asString() + "\n" + p.path("package").asString() + "\n";
        assertThat(WechatPayCrypto.verify(
                        TestKeys.MERCHANT.getPublic(), msg, p.path("paySign").asString()))
                .isTrue();
    }

    @Test
    void officialAccountJsapiUsesTheOfficialAccountAppId() {
        stub.responder = r -> new StubWechatPay.Res(200, "{\"prepay_id\":\"wx-oa-prepay\"}");
        Map<String, String> settings = settings();
        settings.put("oa-appid", "wx-oa");
        CallContext ctx = TckCallContexts.of(creds(), settings);

        PaymentOutcome o = provider.payments().orElseThrow().create(ctx, create("o-oa-openid", "wechat-h5"));

        JsonNode body =
                WechatPayPaymentProvider.JSON.readTree(stub.requests.getFirst().body());
        assertThat(body.path("appid").asString()).isEqualTo("wx-oa");
        assertThat(body.path("payer").path("openid").asString()).isEqualTo("o-oa-openid");
        JsonNode p = WechatPayPaymentProvider.JSON.readTree(o.frontAction().value());
        assertThat(p.path("appId").asString()).isEqualTo("wx-oa");
        String msg = "wx-oa\n" + p.path("timeStamp").asString() + "\n"
                + p.path("nonceStr").asString() + "\n" + p.path("package").asString() + "\n";
        assertThat(WechatPayCrypto.verify(
                        TestKeys.MERCHANT.getPublic(), msg, p.path("paySign").asString()))
                .isTrue();
    }

    @Test
    void officialAccountJsapiWithoutOaAppIdIsRejectedBeforeCallingWechat() {
        SpiException e = catchThrowableOfType(
                SpiException.class,
                () -> provider.payments().orElseThrow().create(ctx(), create("o-oa-openid", "wechat-h5")));
        assertThat(e).isNotNull();
        assertThat(e.getMessage()).contains("oa-appid");
        assertThat(stub.requests).isEmpty();
    }

    @Test
    void withoutOpenidItIsANativeQrCode() {
        stub.responder = r -> new StubWechatPay.Res(200, "{\"code_url\":\"weixin://wxpay/bizpayurl?pr=abc\"}");
        PaymentOutcome o = provider.payments().orElseThrow().create(ctx(), create(null));
        assertThat(stub.requests.getFirst().pathAndQuery()).isEqualTo("/v3/pay/transactions/native");
        assertThat(WechatPayPaymentProvider.JSON
                        .readTree(stub.requests.getFirst().body())
                        .has("payer"))
                .isFalse();
        assertThat(o.frontAction())
                .isEqualTo(new FrontAction(FrontAction.Type.QR_CODE, "weixin://wxpay/bizpayurl?pr=abc"));
    }

    private static CreatePaymentRequest mobileBrowser(String ip) {
        return new CreatePaymentRequest(
                "TXN1234567890",
                "PAY1",
                Money.of("12.34", CNY),
                EnumSet.of(MethodType.WECHAT_PAY),
                null,
                null,
                null,
                null,
                null,
                "P20261203001",
                Map.of(),
                null,
                "h5",
                ip);
    }

    private CallContext h5Ctx(String returnUrl) {
        Map<String, String> settings = settings();
        settings.put("h5-enabled", "true");
        if (returnUrl != null) {
            settings.put("return-url", returnUrl);
        }
        return TckCallContexts.of(creds(), settings);
    }

    @Test
    void mobileBrowserPaysThroughH5WithThePayerIpAndComesBackToTheResultPage() {
        String h5Url = "https://wx.tenpay.com/cgi-bin/mmpayweb-bin/checkmweb?prepay_id=wx1&package=123";
        stub.responder = r -> new StubWechatPay.Res(200, "{\"h5_url\":\"" + h5Url + "\"}");
        CallContext ctx = h5Ctx("https://www.example.test/checkout/result?parent={parent}");

        PaymentOutcome o = provider.payments().orElseThrow().create(ctx, mobileBrowser("203.0.113.9"));

        StubWechatPay.Req req = stub.requests.getFirst();
        assertThat(req.signatureOk()).isTrue();
        assertThat(req.pathAndQuery()).isEqualTo("/v3/pay/transactions/h5");
        JsonNode body = WechatPayPaymentProvider.JSON.readTree(req.body());
        assertThat(body.path("scene_info").path("payer_client_ip").asString()).isEqualTo("203.0.113.9");
        assertThat(body.path("scene_info").path("h5_info").path("type").asString())
                .isEqualTo("Wap");
        assertThat(body.has("payer")).isFalse();
        assertThat(o.frontAction().type()).isEqualTo(FrontAction.Type.REDIRECT_URL);
        assertThat(o.frontAction().value())
                .isEqualTo(h5Url
                        + "&redirect_url=https%3A%2F%2Fwww.example.test%2Fcheckout%2Fresult%3Fparent%3DP20261203001");
        assertThat(provider.clientConfig(ctx)).containsEntry("h5Enabled", "true");
    }

    @Test
    void h5UrlIsUsedAsIsWithoutAReturnUrl() {
        stub.responder = r -> new StubWechatPay.Res(200, "{\"h5_url\":\"https://wx.tenpay.com/x?prepay_id=wx1\"}");
        PaymentOutcome o = provider.payments().orElseThrow().create(h5Ctx(null), mobileBrowser("2001:db8::1"));
        assertThat(o.frontAction().value()).isEqualTo("https://wx.tenpay.com/x?prepay_id=wx1");
    }

    @Test
    void h5IsRejectedBeforeCallingWechatWhenNotEnabledOrWithoutThePayerIp() {
        SpiException off = catchThrowableOfType(
                SpiException.class,
                () -> provider.payments().orElseThrow().create(ctx(), mobileBrowser("203.0.113.9")));
        assertThat(off).isNotNull();
        SpiException noIp = catchThrowableOfType(
                SpiException.class, () -> provider.payments().orElseThrow().create(h5Ctx(null), mobileBrowser(" ")));
        assertThat(noIp.reasonCode()).contains(PaymentReasons.STATE);
        assertThat(stub.requests).isEmpty();
    }

    @Test
    void onlyRenminbiIsAccepted() {
        CreatePaymentRequest usd = new CreatePaymentRequest(
                "TXN1234567890",
                "PAY1",
                Money.usd("1.00"),
                EnumSet.of(MethodType.WECHAT_PAY),
                null,
                null,
                null,
                null,
                null,
                null,
                Map.of());
        SpiException e = catchThrowableOfType(
                SpiException.class, () -> provider.payments().orElseThrow().create(ctx(), usd));
        assertThat(e.reasonCode()).contains(PaymentReasons.STATE);
        assertThat(stub.requests).isEmpty();
    }

    @Test
    void aForgedResponseSignatureIsAnUnknownOutcome() {
        stub.responder = r -> new StubWechatPay.Res(200, "{\"code_url\":\"weixin://x\"}");
        stub.tamperSignature = true;
        SpiException e = catchThrowableOfType(
                SpiException.class, () -> provider.payments().orElseThrow().create(ctx(), create(null)));
        assertThat(e.kind()).isEqualTo(SpiException.Kind.UNKNOWN_OUTCOME);
    }

    @Test
    void queryMapsTradeStateAndPayer() {
        stub.responder = r -> new StubWechatPay.Res(
                200,
                "{\"out_trade_no\":\"TXN1234567890\",\"transaction_id\":\"4200000001\",\"trade_state\":\"SUCCESS\","
                        + "\"payer\":{\"openid\":\"o-buyer\"},\"amount\":{\"total\":1234,\"payer_total\":1234,\"currency\":\"CNY\"}}");
        PaymentDetails d = provider.payments().orElseThrow().query(ctx(), "TXN1234567890");
        assertThat(stub.requests.getFirst().pathAndQuery())
                .isEqualTo("/v3/pay/transactions/out-trade-no/TXN1234567890?mchid=1900000001");
        assertThat(d.status()).isEqualTo(PaymentStatus.SUCCEEDED);
        assertThat(d.amountReceived()).isEqualTo(Money.of("12.34", CNY));
        assertThat(d.channelChargeId()).isEqualTo("4200000001");
        assertThat(d.paymentMethod().method()).isEqualTo(MethodType.WECHAT_PAY);
        assertThat(d.paymentMethod().fingerprint()).isEqualTo("wechat:o-buyer");
    }

    @Test
    void pathInjectionInTheOrderNumberIsRejectedBeforeSending() {
        SpiException e = catchThrowableOfType(
                SpiException.class, () -> provider.payments().orElseThrow().query(ctx(), "../v3/refund"));
        assertThat(e.reasonCode()).contains(PaymentReasons.TOKEN_INVALID);
        assertThat(stub.requests).isEmpty();
    }

    @Test
    void cancelClosesAnUnpaidOrderButNeverAPaidOne() {
        stub.responder = r -> r.pathAndQuery().endsWith("/close")
                ? new StubWechatPay.Res(204, null)
                : new StubWechatPay.Res(
                        200,
                        "{\"out_trade_no\":\"TXN1234567890\",\"trade_state\":\"NOTPAY\",\"amount\":{\"total\":1234}}");
        provider.payments().orElseThrow().cancel(ctx(), "TXN1234567890");
        assertThat(stub.requests).hasSize(2);
        assertThat(stub.requests.get(1).pathAndQuery())
                .isEqualTo("/v3/pay/transactions/out-trade-no/TXN1234567890/close");
        assertThat(stub.requests.get(1).body()).isEqualTo("{\"mchid\":\"1900000001\"}");

        stub.requests.clear();
        stub.responder = r -> new StubWechatPay.Res(
                200,
                "{\"out_trade_no\":\"TXN1234567890\",\"transaction_id\":\"42\",\"trade_state\":\"SUCCESS\",\"amount\":{\"total\":1234}}");
        SpiException e = catchThrowableOfType(
                SpiException.class, () -> provider.payments().orElseThrow().cancel(ctx(), "TXN1234567890"));
        assertThat(e.reasonCode()).contains(PaymentReasons.STATE);
        assertThat(stub.requests).hasSize(1);
    }

    @Test
    void refundSendsTheOriginalTotalFromAQuery() {
        stub.responder = r -> r.method().equals("GET")
                ? new StubWechatPay.Res(
                        200,
                        "{\"out_trade_no\":\"TXN1234567890\",\"trade_state\":\"SUCCESS\",\"amount\":{\"total\":1234}}")
                : new StubWechatPay.Res(
                        200,
                        "{\"refund_id\":\"5030\",\"out_refund_no\":\"RA1\",\"status\":\"SUCCESS\",\"amount\":{\"refund\":500}}");
        RefundOutcome o = provider.refunds()
                .orElseThrow()
                .refund(
                        ctx(),
                        new RefundRequest("RA1", "RF1", "TXN1234567890", "42", Money.of("5.00", CNY), "退货", Map.of()));
        assertThat(o).isEqualTo(new RefundOutcome.Succeeded("RA1", Money.of("5.00", CNY)));
        JsonNode body =
                WechatPayPaymentProvider.JSON.readTree(stub.requests.get(1).body());
        assertThat(body.path("amount").path("refund").asLong()).isEqualTo(500);
        assertThat(body.path("amount").path("total").asLong()).isEqualTo(1234);
        assertThat(body.path("out_refund_no").asString()).isEqualTo("RA1");
        assertThat(body.path("reason").asString()).isEqualTo("退货");
    }

    @Test
    void merchantBalanceShortIsRetryableNotAnAuthFailure() {
        stub.responder = r -> r.method().equals("GET")
                ? new StubWechatPay.Res(200, "{\"trade_state\":\"SUCCESS\",\"amount\":{\"total\":1234}}")
                : new StubWechatPay.Res(403, "{\"code\":\"NOT_ENOUGH\",\"message\":\"余额不足\"}");
        SpiException e = catchThrowableOfType(
                SpiException.class,
                () -> provider.refunds()
                        .orElseThrow()
                        .refund(
                                ctx(),
                                new RefundRequest(
                                        "RA1", "RF1", "TXN1234567890", "42", Money.of("5.00", CNY), null, Map.of())));
        assertThat(e.kind()).isEqualTo(SpiException.Kind.RETRYABLE);
    }

    // ---------------------------------------------------------------- 回调

    private static WebhookRequest webhook(String type, String resourceJson, long ts, String serial) throws Exception {
        String nonce = "fdasflkja484w";
        String ad = "transaction";
        String cipher = WechatPayCrypto.encrypt(TestKeys.API_V3_KEY, ad, nonce, resourceJson);
        String body =
                "{\"id\":\"EV-2026\",\"create_time\":\"2026-12-03T10:00:00+08:00\",\"resource_type\":\"encrypt-resource\","
                        + "\"event_type\":\"" + type
                        + "\",\"summary\":\"支付成功\",\"resource\":{\"original_type\":\"transaction\","
                        + "\"algorithm\":\"AEAD_AES_256_GCM\",\"ciphertext\":\"" + cipher + "\",\"associated_data\":\""
                        + ad
                        + "\",\"nonce\":\"" + nonce + "\"}}";
        String hdrNonce = "hdr-nonce";
        String sig = WechatPayCrypto.sign(
                TestKeys.PLATFORM.getPrivate(), WechatPayCrypto.responseMessage(String.valueOf(ts), hdrNonce, body));
        return new WebhookRequest(
                Map.of(
                        "wechatpay-timestamp", String.valueOf(ts),
                        "wechatpay-nonce", hdrNonce,
                        "wechatpay-signature", sig,
                        "wechatpay-serial", serial),
                body.getBytes(StandardCharsets.UTF_8));
    }

    static final String PAID = "{\"mchid\":\"1900000001\",\"appid\":\"wx-app\",\"out_trade_no\":\"TXN1234567890\","
            + "\"transaction_id\":\"4200000001\",\"trade_state\":\"SUCCESS\",\"success_time\":\"2026-12-03T10:00:05+08:00\","
            + "\"payer\":{\"openid\":\"o-buyer\"},\"amount\":{\"total\":1234,\"payer_total\":1234,\"currency\":\"CNY\"}}";

    @Test
    void aSignedPaymentCallbackIsDecryptedIntoPaymentSucceeded() throws Exception {
        long now = Instant.now().getEpochSecond();
        ParsedWebhook w =
                provider.webhooks().parse(ctx(), webhook("TRANSACTION.SUCCESS", PAID, now, StubWechatPay.SERIAL));
        assertThat(w.channelEventId()).isEqualTo("EV-2026");
        assertThat(w.event().type()).isEqualTo(EventType.PAYMENT_SUCCEEDED);
        assertThat(w.event().channelPaymentId()).isEqualTo("TXN1234567890");
        assertThat(w.event().channelChargeId()).isEqualTo("4200000001");
        assertThat(w.event().amount()).isEqualTo(Money.of("12.34", CNY));
        assertThat(w.event().occurredAt()).isEqualTo(Instant.parse("2026-12-03T02:00:05Z"));
    }

    @Test
    void refundCallbacksMapToRefundEventsKeyedByOutRefundNo() throws Exception {
        long now = Instant.now().getEpochSecond();
        String refund = "{\"mchid\":\"1900000001\",\"out_trade_no\":\"TXN1234567890\",\"transaction_id\":\"42\","
                + "\"out_refund_no\":\"RA1\",\"refund_id\":\"5030\",\"refund_status\":\"ABNORMAL\",\"amount\":{\"total\":1234,\"refund\":500}}";
        ParsedWebhook w =
                provider.webhooks().parse(ctx(), webhook("REFUND.ABNORMAL", refund, now, StubWechatPay.SERIAL));
        assertThat(w.event().type()).isEqualTo(EventType.REFUND_FAILED);
        assertThat(w.event().channelRefundId()).isEqualTo("RA1");
        assertThat(w.event().channelFailCode()).isEqualTo("ABNORMAL");
        assertThat(w.event().amount()).isEqualTo(Money.of("5.00", CNY));
    }

    @Test
    void staleForeignOrTamperedCallbacksAreRejected() throws Exception {
        long now = Instant.now().getEpochSecond();
        assertRejected(webhook("TRANSACTION.SUCCESS", PAID, now - 301, StubWechatPay.SERIAL));
        assertRejected(webhook("TRANSACTION.SUCCESS", PAID, now, "PUB_KEY_ID_OTHER"));
        assertRejected(
                webhook("TRANSACTION.SUCCESS", PAID.replace("1900000001", "1900000999"), now, StubWechatPay.SERIAL));
        WebhookRequest ok = webhook("TRANSACTION.SUCCESS", PAID, now, StubWechatPay.SERIAL);
        String tampered = new String(ok.body(), StandardCharsets.UTF_8).replace("\"EV-2026\"", "\"EV-2027\"");
        assertRejected(new WebhookRequest(ok.headers(), tampered.getBytes(StandardCharsets.UTF_8)));
    }

    private void assertRejected(WebhookRequest r) {
        SpiException e = catchThrowableOfType(
                SpiException.class, () -> provider.webhooks().parse(ctx(), r));
        assertThat(e).isNotNull();
        assertThat(e.reasonCode()).contains(PaymentReasons.WEBHOOK_SIGNATURE_INVALID);
    }

    // ---------------------------------------------------------------- 对账

    static String bill(String... rows) {
        StringBuilder b =
                new StringBuilder("﻿交易时间,公众账号ID,商户号,特约商户号,设备号,微信订单号,商户订单号,用户标识,交易类型,交易状态,付款银行,货币种类,应结订单金额,代金券金额,"
                        + "微信退款单号,商户退款单号,退款金额,充值券退款金额,退款类型,退款状态,商品名称,商户数据包,手续费,费率,订单金额,申请退款金额,费率备注\r\n");
        for (String r : rows) {
            b.append(r).append("\r\n");
        }
        b.append("总交易单数,应结订单总金额,退款总金额,充值券退款总金额,手续费总金额,订单总金额,申请退款总金额\r\n`1,`12.34,`0.00,`0.00,`0.07,`12.34,`0.00\r\n");
        return b.toString();
    }

    static String charge(String time, String txnId, String outTradeNo, String amount, String fee) {
        return "`" + time + ",`wx-app,`1900000001,`0,`,`" + txnId + ",`" + outTradeNo
                + ",`o-x,`JSAPI,`SUCCESS,`OTHERS,`CNY,`" + amount + ",`0.00,`0,`0,`0.00,`0.00,`,`,`商品,`,`" + fee
                + ",`0.60%,`" + amount + ",`0.00,`";
    }

    static String refundRow(
            String time, String txnId, String outTradeNo, String outRefundNo, String amount, String fee) {
        return "`" + time + ",`wx-app,`1900000001,`0,`,`" + txnId + ",`" + outTradeNo
                + ",`o-x,`JSAPI,`REFUND,`OTHERS,`CNY,`0.00,`0.00,`5030,`" + outRefundNo + ",`" + amount
                + ",`0.00,`ORIGINAL,`SUCCESS,`商品,`,`" + fee + ",`0.60%,`0.00,`" + amount + ",`";
    }

    @Test
    void aUtcDaySpansTwoBeijingBillsFilteredByTradeTime() {
        String d3 = bill(
                charge("2026-12-03 07:59:59", "T0", "TXN0", "1.00", "0.01"), // 12-02T23:59:59Z：不属于 12-03
                charge("2026-12-03 08:00:00", "T1", "TXN1", "12.34", "0.07"),
                refundRow("2026-12-03 20:00:00", "T1", "TXN1", "RA1", "5.00", "-0.03"));
        String d4 = bill(
                charge("2026-12-04 07:59:59", "T2", "TXN2", "2.00", "0.01"), // 12-03T23:59:59Z：属于 12-03
                charge("2026-12-04 08:00:00", "T3", "TXN3", "3.00", "0.02"));
        stub.responder = r -> {
            String pq = r.pathAndQuery();
            if (pq.startsWith("/v3/bill/tradebill?bill_date=2026-12-03")) {
                return meta("d3", d3);
            }
            if (pq.startsWith("/v3/bill/tradebill?bill_date=2026-12-04")) {
                return meta("d4", d4);
            }
            if (pq.equals("/v3/billdownload/file?token=d3")) {
                return new StubWechatPay.Res(200, d3);
            }
            if (pq.equals("/v3/billdownload/file?token=d4")) {
                return new StubWechatPay.Res(200, d4);
            }
            return new StubWechatPay.Res(404, "{}");
        };
        SettlementBatch b = provider.reconciliation()
                .orElseThrow()
                .fetchSettlement(ctxAt(Instant.parse("2026-12-05T06:00:00Z")), LocalDate.of(2026, 12, 3));

        assertThat(b.lines())
                .extracting(l -> l.type() + ":" + l.channelRef() + ":"
                        + l.gross().toPlainString() + ":" + l.fee().toPlainString())
                .containsExactly("CHARGE:T1:12.34:0.07", "REFUND:RA1:-5.00:-0.03", "CHARGE:T2:2.00:0.01");
        assertThat(b.lines().getFirst().channelPaymentId()).isEqualTo("TXN1");
        assertThat(b.lines().getFirst().net()).isEqualTo(Money.of("12.27", CNY));
        assertThat(stub.requests).allMatch(StubWechatPay.Req::signatureOk);
    }

    private StubWechatPay.Res meta(String token, String file) {
        String hash = WechatPayCrypto.sha1Hex(file.getBytes(StandardCharsets.UTF_8));
        return new StubWechatPay.Res(
                200,
                "{\"hash_type\":\"SHA1\",\"hash_value\":\"" + hash
                        + "\",\"download_url\":\"https://api.mch.weixin.qq.com" + "/v3/billdownload/file?token=" + token
                        + "\"}");
    }

    @Test
    void aMissingBillIsRetryableUntilItShouldExistThenEmpty() {
        stub.responder = r -> new StubWechatPay.Res(400, "{\"code\":\"NO_STATEMENT_EXIST\",\"message\":\"账单文件不存在\"}");
        LocalDate day = LocalDate.of(2026, 12, 3);
        // 12-04 的账单在北京 12-05 10 点后生成（加 30 分钟余量 = 12-05T02:30Z）
        SpiException early = catchThrowableOfType(
                SpiException.class,
                () -> provider.reconciliation()
                        .orElseThrow()
                        .fetchSettlement(ctxAt(Instant.parse("2026-12-05T02:29:00Z")), day));
        assertThat(early.kind()).isEqualTo(SpiException.Kind.RETRYABLE);
        SettlementBatch b = provider.reconciliation()
                .orElseThrow()
                .fetchSettlement(ctxAt(Instant.parse("2026-12-05T02:30:00Z")), day);
        assertThat(b.lines()).isEmpty();
    }

    @Test
    void aBillWhoseHashDoesNotMatchIsRetried() {
        stub.responder = r -> r.pathAndQuery().startsWith("/v3/bill/tradebill")
                ? new StubWechatPay.Res(
                        200,
                        "{\"hash_type\":\"SHA1\",\"hash_value\":\"deadbeef\",\"download_url\":\"https://x/v3/billdownload/file?token=t\"}")
                : new StubWechatPay.Res(200, bill());
        SpiException e = catchThrowableOfType(
                SpiException.class,
                () -> provider.reconciliation()
                        .orElseThrow()
                        .fetchSettlement(ctxAt(Instant.parse("2026-12-05T06:00:00Z")), LocalDate.of(2026, 12, 3)));
        assertThat(e.kind()).isEqualTo(SpiException.Kind.RETRYABLE);
    }
}
