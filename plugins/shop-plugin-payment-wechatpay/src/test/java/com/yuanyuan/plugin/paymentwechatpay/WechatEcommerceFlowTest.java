package com.yuanyuan.plugin.paymentwechatpay;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.yuanyuan.common.Money;
import com.yuanyuan.plugin.paymentwechatpay.StubWechatPay.Req;
import com.yuanyuan.plugin.paymentwechatpay.StubWechatPay.Res;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.payment.ApplymentRequest;
import com.yuanyuan.spi.payment.ApplymentStatus;
import com.yuanyuan.spi.payment.CreatePaymentRequest;
import com.yuanyuan.spi.payment.EventType;
import com.yuanyuan.spi.payment.FrontAction;
import com.yuanyuan.spi.payment.MethodType;
import com.yuanyuan.spi.payment.PaymentDetails;
import com.yuanyuan.spi.payment.PaymentEvent;
import com.yuanyuan.spi.payment.PaymentOutcome;
import com.yuanyuan.spi.payment.PaymentSplit;
import com.yuanyuan.spi.payment.PaymentStatus;
import com.yuanyuan.spi.payment.PayoutResult;
import com.yuanyuan.spi.payment.PayoutResult.Outcome;
import com.yuanyuan.spi.payment.RefundOutcome;
import com.yuanyuan.spi.payment.RefundRequest;
import com.yuanyuan.spi.payment.SettlementLine;
import com.yuanyuan.spi.payment.SplitRef;
import com.yuanyuan.spi.payment.SplitSettlementPort;
import com.yuanyuan.spi.payment.WebhookRequest;
import com.yuanyuan.spi.tck.payment.TckCallContexts;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import javax.crypto.Cipher;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** 平台收付通对进程内签名桩的端到端（iteration-5 #1070）：合单下单、查单、关单、分账、回退、退款、进件、通知与账单。 */
class WechatEcommerceFlowTest {

    private static final String QUERY = "/v3/combine-transactions/out-trade-no/TXN100001";
    private static final String SHARING = "/v3/ecommerce/profitsharing/";
    private static final SplitRef FIRST = new SplitRef("TXN100001", "TXN100001_01", "1900000109");

    private StubWechatPay stub;
    private final WechatEcommerceProvider provider = new WechatEcommerceProvider();
    private final Map<String, Res> replies = new HashMap<>();

    @BeforeEach
    void start() throws Exception {
        stub = new StubWechatPay();
        stub.responder = r -> replies.entrySet().stream()
                .filter(e -> (r.method() + " " + r.pathAndQuery()).startsWith(e.getKey()))
                .max((a, b) -> a.getKey().length() - b.getKey().length())
                .map(Map.Entry::getValue)
                .orElse(new Res(404, "{\"code\":\"RESOURCE_NOT_EXISTS\"}"));
        reply("GET " + QUERY, 200, combine("SUCCESS", "SUCCESS"));
    }

    @AfterEach
    void stop() {
        stub.close();
    }

    private void reply(String request, int status, String body) {
        replies.put(request, new Res(status, body));
    }

    private static Money cny(String v) {
        return Money.of(v, WechatPayMapping.CNY);
    }

    private CallContext ctx() {
        Map<String, String> m = new HashMap<>();
        m.put("base-url", stub.baseUrl());
        m.put("mchid", "1900000001");
        m.put("merchant-name", "平台公司");
        m.put("appid", "wx-app");
        m.put("merchant-serial-no", "SERIAL-1");
        m.put("notify-url", "https://api.example.test/webhooks/payment/wechatpay-ecommerce/main");
        m.put("wechatpay-public-key-id", StubWechatPay.SERIAL);
        return TckCallContexts.of(
                Map.of(
                        "merchantPrivateKey", TestKeys.privatePem(TestKeys.MERCHANT),
                        "apiV3Key", TestKeys.API_V3_KEY,
                        "wechatpayPublicKey", TestKeys.publicPem(TestKeys.PLATFORM)),
                m);
    }

    private static String combine(String first, String second) {
        return "{\"combine_appid\":\"wx-app\",\"combine_mchid\":\"1900000001\",\"combine_out_trade_no\":\"TXN100001\","
                + "\"combine_payer_info\":{\"openid\":\"o-1\"},\"sub_orders\":["
                + sub("1900000109", "TXN100001_01", "4200000001", first, 8000) + ","
                + sub("1900000110", "TXN100001_02", "4200000002", second, 2050) + "]}";
    }

    private static String sub(String seller, String no, String txn, String state, int fen) {
        return "{\"mchid\":\"1900000001\",\"sub_mchid\":\"" + seller + "\",\"out_trade_no\":\"" + no
                + "\",\"transaction_id\":\"" + ("NOTPAY".equals(state) ? "" : txn) + "\",\"trade_state\":\"" + state
                + "\",\"success_time\":\"2026-12-29T10:00:00+08:00\",\"amount\":{\"total_amount\":" + fen
                + ",\"currency\":\"CNY\"}}";
    }

    private static CreatePaymentRequest create(String openid, String client, String total, List<PaymentSplit> splits) {
        return new CreatePaymentRequest(
                "TXN100001",
                "PAY1",
                cny(total),
                EnumSet.of(MethodType.WECHAT_PAY),
                null,
                null,
                null,
                null,
                null,
                "P1",
                Map.of(),
                openid,
                client,
                "1.2.3.4",
                splits);
    }

    private static List<PaymentSplit> two() {
        return List.of(
                new PaymentSplit("TXN100001_01", "1900000109", cny("80.00"), cny("5.00")),
                new PaymentSplit("TXN100001_02", "1900000110", cny("20.50"), cny("0")));
    }

    private JsonNode sent(String path) {
        Req r = stub.requests.stream()
                .filter(x -> x.pathAndQuery().equals(path) && !x.body().isEmpty())
                .reduce((a, b) -> b)
                .orElseThrow();
        assertThat(r.signatureOk()).isTrue();
        return WechatPayPaymentProvider.JSON.readTree(r.body());
    }

    @Test
    void combinesOneSubOrderPerSellerWithFrozenFunds() {
        reply("POST /v3/combine-transactions/jsapi", 200, "{\"prepay_id\":\"wx1\"}");
        PaymentOutcome o =
                provider.payments().orElseThrow().create(ctx(), create("o-1", "miniprogram", "100.50", two()));

        assertThat(o.channelPaymentId()).isEqualTo("TXN100001");
        assertThat(o.frontAction().type()).isEqualTo(FrontAction.Type.WECHAT_JSAPI);
        JsonNode b = sent("/v3/combine-transactions/jsapi");
        assertThat(b.path("combine_payer_info").path("openid").asString()).isEqualTo("o-1");
        JsonNode s1 = b.path("sub_orders").path(0);
        assertThat(s1.path("sub_mchid").asString()).isEqualTo("1900000109");
        assertThat(s1.path("amount").path("total_amount").asLong()).isEqualTo(8000);
        assertThat(s1.path("settle_info").path("profit_sharing").asBoolean()).isTrue();
        assertThat(s1.path("settle_info").path("subsidy_amount").asLong()).isEqualTo(500);
        assertThat(b.path("sub_orders").path(1).path("settle_info").has("subsidy_amount"))
                .isFalse();
    }

    @Test
    void scansOnTheDesktopAndRefusesPhonesWithoutH5() {
        reply("POST /v3/combine-transactions/native", 200, "{\"code_url\":\"weixin://x\"}");
        assertThat(provider.payments()
                        .orElseThrow()
                        .create(ctx(), create(null, "web", "100.50", two()))
                        .frontAction()
                        .type())
                .isEqualTo(FrontAction.Type.QR_CODE);
        assertThatThrownBy(() -> provider.payments().orElseThrow().create(ctx(), create(null, "h5", "100.50", two())))
                .isInstanceOf(SpiException.class);
    }

    @Test
    void neverCreatesAPaymentWithoutMatchingSubOrders() {
        var payments = provider.payments().orElseThrow();
        for (CreatePaymentRequest r : List.of(
                create("o-1", "miniprogram", "100.50", List.of()),
                create("o-1", "miniprogram", "100.51", two()),
                create(
                        "o-1",
                        "miniprogram",
                        "1.00",
                        List.of(new PaymentSplit("OTHER_01", "1900000109", cny("1.00"), cny("0")))))) {
            assertThatThrownBy(() -> payments.create(ctx(), r)).isInstanceOf(SpiException.class);
        }
        assertThat(stub.requests).isEmpty();
    }

    @Test
    void queriesTheWholeCombineAsOnePayment() {
        PaymentDetails d = provider.payments().orElseThrow().query(ctx(), "TXN100001");
        assertThat(d.status()).isEqualTo(PaymentStatus.SUCCEEDED);
        assertThat(d.amountReceived()).isEqualTo(cny("100.50"));
        assertThat(d.channelChargeId()).isEqualTo("TXN100001");

        reply("GET " + QUERY, 200, combine("SUCCESS", "NOTPAY"));
        assertThat(provider.payments().orElseThrow().query(ctx(), "TXN100001").status())
                .isEqualTo(PaymentStatus.PROCESSING);
    }

    @Test
    void closesEverySubOrderAndRefusesWhenPaid() {
        assertThatThrownBy(() -> provider.payments().orElseThrow().cancel(ctx(), "TXN100001"))
                .isInstanceOf(SpiException.class);
        reply("GET " + QUERY, 200, combine("NOTPAY", "NOTPAY"));
        reply("POST " + QUERY + "/close", 204, null);
        provider.payments().orElseThrow().cancel(ctx(), "TXN100001");
        assertThat(sent(QUERY + "/close").path("sub_orders").size()).isEqualTo(2);
    }

    @Test
    void sharesFirstThenReleasesTheRestToTheSeller() {
        SplitSettlementPort splits = provider.splitSettlement().orElseThrow();
        reply("GET " + SHARING + "orders/4200000001/amounts", 200, "{\"unsplit_amount\":7952}");
        assertThat(splits.frozen(ctx(), FIRST)).isEqualTo(cny("79.52"));

        reply("POST " + SHARING + "orders", 200, sharing("PROCESSING", "PENDING"));
        reply("POST " + SHARING + "receivers/add", 200, "{}");
        assertThat(splits.settle(ctx(), FIRST, "PS1", cny("8.00")).outcome()).isEqualTo(Outcome.PROCESSING);
        JsonNode b = sent(SHARING + "orders");
        assertThat(b.path("finish").asBoolean()).isFalse();
        assertThat(b.path("receivers").path(0).path("amount").asLong()).isEqualTo(800);
        assertThat(b.path("receivers").path(0).path("receiver_account").asString())
                .isEqualTo("1900000001");
        assertThat(sent(SHARING + "receivers/add").path("name").asString()).isEqualTo("平台公司");

        String find = "GET " + SHARING + "orders?sub_mchid=1900000109&transaction_id=4200000001&out_order_no=PS1";
        reply(find, 200, sharing("FINISHED", "SUCCESS"));
        reply(find + "-F", 404, "{\"code\":\"RESOURCE_NOT_EXISTS\"}");
        reply("POST " + SHARING + "finish-order", 200, "{\"order_id\":\"F1\"}");
        assertThat(splits.settle(ctx(), FIRST, "PS1", cny("8.00")).outcome()).isEqualTo(Outcome.PROCESSING);

        reply(find + "-F", 200, sharing("FINISHED", "SUCCESS"));
        assertThat(splits.settle(ctx(), FIRST, "PS1", cny("8.00")).outcome()).isEqualTo(Outcome.DONE);
    }

    @Test
    void doesNotReleaseTheSellersFundsWhenThePlatformShareFails() {
        SplitSettlementPort splits = provider.splitSettlement().orElseThrow();
        reply("POST " + SHARING + "receivers/add", 403, "{\"code\":\"NO_AUTH\"}");
        reply(
                "POST " + SHARING + "orders",
                200,
                "{\"receivers\":[{\"result\":\"CLOSED\",\"fail_reason\":\"NO_RELATION\"}]}");
        PayoutResult closed = splits.settle(ctx(), FIRST, "PS1", cny("8.00"));
        assertThat(closed.outcome()).isEqualTo(Outcome.REJECTED);
        assertThat(closed.code()).isEqualTo("NO_RELATION");

        reply("POST " + SHARING + "orders", 403, "{\"code\":\"RULE_LIMIT\"}");
        assertThat(splits.settle(ctx(), FIRST, "PS1", cny("60.00")).code()).isEqualTo("RULE_LIMIT");
        reply("POST " + SHARING + "orders", 403, "{\"code\":\"NOT_ENOUGH\"}");
        assertThat(splits.settle(ctx(), FIRST, "PS1", cny("8.00")).outcome()).isEqualTo(Outcome.INSUFFICIENT_BALANCE);
        reply("POST " + SHARING + "orders", 500, "{\"code\":\"SYSTEM_ERROR\"}");
        assertThatThrownBy(() -> splits.settle(ctx(), FIRST, "PS1", cny("8.00")))
                .isInstanceOf(SpiException.class);
        assertThat(stub.requests).noneMatch(r -> r.pathAndQuery().endsWith("finish-order"));
    }

    @Test
    void finishesDirectlyWhenThePlatformTakesNothing() {
        SplitSettlementPort splits = provider.splitSettlement().orElseThrow();
        reply("POST " + SHARING + "finish-order", 403, "{\"code\":\"NOT_ENOUGH\"}");
        assertThat(splits.settle(ctx(), FIRST, "PS1", cny("0")).outcome()).isEqualTo(Outcome.DONE);
        assertThat(stub.requests).noneMatch(r -> r.pathAndQuery().equals(SHARING + "orders"));
    }

    @Test
    void subsidizesAndGivesBack() {
        SplitSettlementPort splits = provider.splitSettlement().orElseThrow();
        reply("POST /v3/ecommerce/subsidies/create", 200, "{\"subsidy_id\":\"S1\",\"result\":\"SUCCESS\"}");
        assertThat(splits.subsidize(ctx(), FIRST, "PB1", cny("5.00"))).isEqualTo(PayoutResult.done("S1"));
        reply("POST /v3/ecommerce/subsidies/create", 200, "{\"result\":\"FAIL\"}");
        assertThat(splits.subsidize(ctx(), FIRST, "PB1", cny("5.00")).outcome()).isEqualTo(Outcome.REJECTED);

        Function<String, PayoutResult> back = result -> {
            reply("POST " + SHARING + "returnorders", 200, "{\"return_no\":\"R1\",\"result\":\"" + result + "\"}");
            return splits.giveBack(ctx(), FIRST, "PS1", "PR1", cny("1.00"));
        };
        assertThat(back.apply("SUCCESS")).isEqualTo(PayoutResult.done("R1"));
        assertThat(back.apply("PROCESSING").outcome()).isEqualTo(Outcome.PROCESSING);
        assertThat(back.apply("FAILED").outcome()).isEqualTo(Outcome.REJECTED);
        assertThat(sent(SHARING + "returnorders").path("return_mchid").asString())
                .isEqualTo("1900000001");
    }

    @Test
    void refundsOneSubOrderFromTheSeller() {
        reply("POST /v3/ecommerce/refunds/apply", 200, "{\"refund_id\":\"50\",\"out_refund_no\":\"RA1\"}");
        RefundRequest r =
                new RefundRequest("RA1", "RF1", "TXN100001", "TXN100001", cny("10.00"), "不想要了", Map.of(), FIRST);
        RefundOutcome o = provider.refunds().orElseThrow().refund(ctx(), r);
        assertThat(o).isEqualTo(new RefundOutcome.Pending("1900000109/RA1", cny("10.00")));
        JsonNode b = sent("/v3/ecommerce/refunds/apply");
        assertThat(b.path("out_trade_no").asString()).isEqualTo("TXN100001_01");
        assertThat(b.path("amount").path("total").asLong()).isEqualTo(8000);

        reply(
                "GET /v3/ecommerce/refunds/out-refund-no/RA1?sub_mchid=1900000109",
                200,
                "{\"status\":\"SUCCESS\",\"amount\":{\"refund\":1000}}");
        assertThat(provider.refunds().orElseThrow().query(ctx(), "1900000109/RA1"))
                .isEqualTo(new RefundOutcome.Succeeded("1900000109/RA1", cny("10.00")));

        assertThatThrownBy(() -> provider.refunds()
                        .orElseThrow()
                        .refund(ctx(), new RefundRequest("RA2", "RF1", "TXN100001", null, cny("1"), "", Map.of())))
                .isInstanceOf(SpiException.class);
        reply("POST /v3/ecommerce/refunds/apply", 403, "{\"code\":\"NOT_ENOUGH\"}");
        SpiException e = catchThrowableOfType(
                SpiException.class, () -> provider.refunds().orElseThrow().refund(ctx(), r));
        assertThat(e.kind()).isEqualTo(SpiException.Kind.RETRYABLE);
    }

    @Test
    void submitsApplymentsWithEncryptedPersonalData() throws Exception {
        var port = provider.sellerApplyments().orElseThrow();
        reply("POST /v3/merchant/media/upload", 200, "{\"media_id\":\"M1\"}");
        assertThat(port.uploadImage(ctx(), "张三身份证.JPG", new byte[] {1, 2, 3})).isEqualTo("M1");
        assertThat(stub.requests.getLast().signatureOk()).isTrue();
        assertThat(stub.requests.getLast().body()).contains("image.jpg").doesNotContain("张三");
        assertThatThrownBy(() -> port.uploadImage(ctx(), "a.gif", new byte[] {1}))
                .isInstanceOf(SpiException.class);

        ApplymentRequest a = new ApplymentRequest(
                "AP1",
                true,
                "测试店",
                new ApplymentRequest.License("M1", "91330000TEST000000", "测试公司", "杭州", "2020-01-01", "长期"),
                new ApplymentRequest.LegalPerson("张三", "ID-NUMBER-1", "M2", "M3", "2020-01-01", "长期"),
                new ApplymentRequest.BankAccount(true, "工商银行", "某支行", "测试公司", "ACCOUNT-1"),
                "PHONE-1",
                "测试店",
                "https://www.example.test");
        reply("POST /v3/ecommerce/applyments/", 200, "{\"applyment_id\":1}");
        assertThat(port.submit(ctx(), a).state()).isEqualTo(ApplymentStatus.State.REVIEWING);
        String raw = stub.requests.getLast().body();
        assertThat(raw).doesNotContain("ID-NUMBER-1", "ACCOUNT-1", "PHONE-1");
        JsonNode b = WechatPayPaymentProvider.JSON.readTree(raw);
        Cipher c = Cipher.getInstance("RSA/ECB/OAEPWithSHA-1AndMGF1Padding");
        c.init(Cipher.DECRYPT_MODE, TestKeys.PLATFORM.getPrivate());
        assertThat(new String(
                        c.doFinal(Base64.getDecoder()
                                .decode(b.path("id_card_info")
                                        .path("id_card_number")
                                        .asString())),
                        StandardCharsets.UTF_8))
                .isEqualTo("ID-NUMBER-1");
        assertThat(b.path("account_info").path("bank_account_type").asString()).isEqualTo("74");
        assertThat(a.toString() + a.legalPerson() + a.bankAccount())
                .doesNotContain("ID-NUMBER-1", "ACCOUNT-1", "PHONE-1", "张三");

        reply("POST /v3/ecommerce/applyments/", 400, "{\"code\":\"RESOURCE_ALREADY_EXISTS\"}");
        assertThat(port.submit(ctx(), a).state()).isEqualTo(ApplymentStatus.State.REVIEWING);
        reply("POST /v3/ecommerce/applyments/", 400, "{\"code\":\"PARAM_ERROR\"}");
        assertThatThrownBy(() -> port.submit(ctx(), a)).isInstanceOf(SpiException.class);
    }

    @Test
    void readsApplymentStates() {
        Function<String, ApplymentStatus> query = json -> {
            reply("GET /v3/ecommerce/applyments/out-request-no/AP1", 200, json);
            return provider.sellerApplyments().orElseThrow().query(ctx(), "AP1");
        };
        assertThat(query.apply("{\"applyment_state\":\"AUDITING\"}").state())
                .isEqualTo(ApplymentStatus.State.REVIEWING);
        ApplymentStatus sign = query.apply(
                "{\"applyment_state\":\"NEED_SIGN\",\"sign_url\":\"https://s\",\"sub_mchid\":\"1900000109\"}");
        assertThat(sign.actionUrl()).isEqualTo("https://s");
        assertThat(sign.channelAccountId()).isNull();
        assertThat(query.apply("{\"applyment_state\":\"FINISH\",\"sub_mchid\":\"1900000109\"}")
                        .channelAccountId())
                .isEqualTo("1900000109");
        ApplymentStatus rejected = query.apply(
                "{\"applyment_state\":\"REJECTED\",\"audit_detail\":[{\"param_name\":\"id_card_copy\",\"reject_reason\":\"图片模糊\"}]}");
        assertThat(rejected.notes()).containsExactly("id_card_copy：图片模糊");
        ApplymentStatus verify = query.apply(
                "{\"applyment_state\":\"ACCOUNT_NEED_VERIFY\",\"legal_validation_url\":\"https://v\",\"account_validation\":"
                        + "{\"pay_amount\":12,\"destination_account_name\":\"财付通\",\"remark\":\"abc\"}}");
        assertThat(verify.state()).isEqualTo(ApplymentStatus.State.NEED_VERIFY);
        assertThat(verify.notes().getFirst()).contains("0.12 元", "abc");
        assertThat(query.apply("{\"applyment_state\":\"FROZEN\"}").state()).isEqualTo(ApplymentStatus.State.DISABLED);
    }

    @Test
    void mapsNotificationsToTheCombine() throws Exception {
        PaymentEvent paid = event("TRANSACTION.SUCCESS", combine("SUCCESS", "SUCCESS"));
        assertThat(paid.type()).isEqualTo(EventType.PAYMENT_SUCCEEDED);
        assertThat(paid.channelPaymentId()).isEqualTo("TXN100001");
        assertThat(paid.amount()).isEqualTo(cny("100.50"));
        assertThat(event("TRANSACTION.SUCCESS", combine("SUCCESS", "NOTPAY"))).isNull();

        PaymentEvent refund = event(
                "REFUND.SUCCESS",
                "{\"sp_mchid\":\"1900000001\",\"sub_mchid\":\"1900000109\",\"out_trade_no\":\"TXN100001_01\","
                        + "\"out_refund_no\":\"RA1\",\"refund_id\":\"50\",\"amount\":{\"refund\":1000}}");
        assertThat(refund.channelRefundId()).isEqualTo("1900000109/RA1");
        assertThat(refund.channelPaymentId()).isEqualTo("TXN100001");
        assertThatThrownBy(() ->
                        event("REFUND.SUCCESS", "{\"sp_mchid\":\"1900000002\",\"out_trade_no\":\"X\",\"amount\":{}}"))
                .isInstanceOf(SpiException.class);
    }

    private PaymentEvent event(String type, String resource) throws Exception {
        String cipher = WechatPayCrypto.encrypt(TestKeys.API_V3_KEY, "transaction", "nonce1234567", resource);
        String body = "{\"id\":\"EV-1\",\"create_time\":\"2026-12-29T10:00:00+08:00\",\"event_type\":\"" + type
                + "\",\"resource\":{\"associated_data\":\"transaction\",\"nonce\":\"nonce1234567\",\"ciphertext\":\""
                + cipher + "\"}}";
        String ts = String.valueOf(System.currentTimeMillis() / 1000);
        return provider.webhooks()
                .parse(
                        ctx(),
                        new WebhookRequest(
                                Map.of(
                                        "wechatpay-timestamp",
                                        ts,
                                        "wechatpay-nonce",
                                        "n",
                                        "wechatpay-serial",
                                        StubWechatPay.SERIAL,
                                        "wechatpay-signature",
                                        WechatPayCrypto.sign(
                                                TestKeys.PLATFORM.getPrivate(),
                                                WechatPayCrypto.responseMessage(ts, "n", body))),
                                body.getBytes(StandardCharsets.UTF_8)))
                .event();
    }

    @Test
    void mergesBillLinesBackIntoOnePayment() {
        String head = "交易时间,特约商户号,微信订单号,商户订单号,交易状态,货币种类,应结订单金额,商户退款单号,退款金额,手续费\n";
        List<SettlementLine> lines = WechatEcommerceMapping.mergeCharges(WechatPayBill.parse(
                head
                        + "`2026-12-29 10:00:00,`1900000109,`4200000001,`TXN100001_01,`SUCCESS,`CNY,`80.00,`0,`0.00,`0.48\n"
                        + "`2026-12-29 10:00:00,`1900000110,`4200000002,`TXN100001_02,`SUCCESS,`CNY,`20.50,`0,`0.00,`0.12\n"
                        + "`2026-12-29 11:00:00,`1900000109,`4200000001,`TXN100001_01,`REFUND,`CNY,`0.00,`RA1,`10.00,`-0.06\n",
                true));
        assertThat(lines).hasSize(2);
        assertThat(lines.get(0).channelRef()).isEqualTo("TXN100001");
        assertThat(lines.get(0).gross()).isEqualTo(cny("100.50"));
        assertThat(lines.get(0).fee()).isEqualTo(cny("0.60"));
        assertThat(lines.get(1).channelRef()).isEqualTo("1900000109/RA1");
        assertThatThrownBy(() -> WechatPayBill.parse(head.replace("特约商户号", "其他"), true))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static String sharing(String status, String result) {
        return "{\"order_id\":\"O1\",\"status\":\"" + status + "\",\"receivers\":[{\"result\":\"" + result + "\"}]}";
    }
}
