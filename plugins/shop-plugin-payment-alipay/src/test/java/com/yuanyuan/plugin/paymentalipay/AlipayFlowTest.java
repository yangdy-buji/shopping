package com.yuanyuan.plugin.paymentalipay;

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
import com.yuanyuan.spi.payment.RefundStatus;
import com.yuanyuan.spi.payment.SettlementBatch;
import com.yuanyuan.spi.payment.WebhookRequest;
import com.yuanyuan.spi.tck.payment.TckCallContexts;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Currency;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** 对进程内网关桩的端到端：跳转地址签名、应答验签、查单 / 关单、退款与退款查询、异步通知验签与应答、GBK zip 账单。 */
class AlipayFlowTest {

    static final Currency CNY = Currency.getInstance("CNY");
    static final String APP_ID = "2021000000000001";

    private StubAlipay stub;
    private final AlipayPaymentProvider provider = new AlipayPaymentProvider();

    @BeforeEach
    void start() throws Exception {
        stub = new StubAlipay();
    }

    @AfterEach
    void stop() {
        stub.close();
    }

    private Map<String, String> settings() {
        Map<String, String> m = new HashMap<>();
        m.put("gateway-url", stub.gateway());
        m.put("app-id", APP_ID);
        m.put("seller-id", "2088000000000001");
        m.put("notify-url", "https://api.example.test/webhooks/payment/alipay/alipay-main");
        m.put("return-url", "https://www.example.test/checkout/result?parent={parent}");
        return m;
    }

    private static Map<String, String> creds() {
        // 支付宝开放平台给的是不带 PEM 头的单行 Base64：应用私钥用这种形状，支付宝公钥用 PEM，两种都要能读
        return Map.of(
                "appPrivateKey",
                java.util.Base64.getEncoder()
                        .encodeToString(TestKeys.APP.getPrivate().getEncoded()),
                "alipayPublicKey",
                TestKeys.publicPem(TestKeys.ALIPAY));
    }

    private CallContext ctx() {
        return TckCallContexts.of(creds(), settings());
    }

    private CallContext ctxAt(Instant now) {
        Clock clock = Clock.fixed(now, ZoneOffset.UTC);
        Map<String, String> c = creds();
        return new CallContext(
                BizContext.of("vsshop.2c"),
                new ConnectionRef("alipay-main", "", ConnectionRef.Environment.SANDBOX),
                name -> Optional.ofNullable(c.get(name)),
                new TckCallContexts.MapTokenCache(),
                CallBudget.unlimited(),
                settings(),
                Deadline.after(clock, Duration.ofMinutes(1)),
                clock);
    }

    private static CreatePaymentRequest create(String clientType, String amount, String currency) {
        return new CreatePaymentRequest(
                "TXN1234567890",
                "PAY1",
                Money.of(amount, Currency.getInstance(currency)),
                EnumSet.of(MethodType.ALIPAY),
                null,
                null,
                null,
                null,
                null,
                "P20261203001",
                Map.of(),
                null,
                clientType);
    }

    private static Map<String, String> query(String url) {
        String q = URI.create(url).getRawQuery();
        return AlipayCrypto.parseForm(q.getBytes(StandardCharsets.UTF_8));
    }

    private String subjectOf(String goods) {
        CreatePaymentRequest r = create("web", "12.30", "CNY");
        CreatePaymentRequest req = new CreatePaymentRequest(
                r.txnNo(),
                "PAY1",
                r.amount(),
                EnumSet.of(MethodType.ALIPAY),
                null,
                null,
                null,
                null,
                goods,
                r.transferGroup(),
                Map.of(),
                null,
                "web");
        String url = provider.payments()
                .orElseThrow()
                .create(ctx(), req)
                .frontAction()
                .value();
        return AlipayPaymentProvider.JSON
                .readTree(query(url).get("biz_content"))
                .path("subject")
                .asString();
    }

    /** cn-#133：标题用真实商品名；支付宝不允许的特殊字符换成空格，没有商品名时用缺省文案加父单号。 */
    @Test
    void subjectIsTheGoodsDescriptionWithoutForbiddenCharacters() {
        assertThat(subjectOf("保温杯 白色 ×2；雨伞 ×1")).isEqualTo("保温杯 白色 ×2；雨伞 ×1");
        assertThat(subjectOf("A&B 茶/咖啡=<礼盒>'1' 100% 5.5-6cm(大)😀 ×1")).isEqualTo("A B 茶 咖啡 礼盒 1 100 5.5-6cm(大) ×1");
        assertThat(subjectOf("好".repeat(300))).hasSize(256);
        assertThat(subjectOf("&/=")).endsWith("P20261203001");
        assertThat(subjectOf(null)).endsWith("P20261203001");
    }

    @Test
    void webCreateIsALocallySignedPagePayUrl() {
        PaymentOutcome o = provider.payments()
                .orElseThrow()
                .create(ctxAt(Instant.parse("2026-12-03T02:00:00Z")), create("web", "12.30", "CNY"));
        assertThat(o).isInstanceOf(PaymentOutcome.AwaitingMethod.class);
        assertThat(o.channelPaymentId()).isEqualTo("TXN1234567890");
        assertThat(o.frontAction().type()).isEqualTo(FrontAction.Type.REDIRECT_URL);
        assertThat(o.frontAction().value()).startsWith(stub.gateway() + "?");
        assertThat(stub.requests).as("page pay is built locally").isEmpty();
        Map<String, String> p = query(o.frontAction().value());
        assertThat(p)
                .containsEntry("method", "alipay.trade.page.pay")
                .containsEntry("app_id", APP_ID)
                .containsEntry("sign_type", "RSA2")
                .containsEntry("timestamp", "2026-12-03 10:00:00")
                .containsEntry("notify_url", "https://api.example.test/webhooks/payment/alipay/alipay-main")
                .containsEntry("return_url", "https://www.example.test/checkout/result?parent=P20261203001");
        assertThat(AlipayCrypto.verify(
                        TestKeys.APP.getPublic(), AlipayCrypto.signContent(p, Set.of("sign")), p.get("sign")))
                .as("signed with the app private key")
                .isTrue();
        JsonNode biz = AlipayPaymentProvider.JSON.readTree(p.get("biz_content"));
        assertThat(biz.path("out_trade_no").asString()).isEqualTo("TXN1234567890");
        assertThat(biz.path("total_amount").asString()).isEqualTo("12.30");
        assertThat(biz.path("product_code").asString()).isEqualTo("FAST_INSTANT_TRADE_PAY");
        // 30 分钟后过期（北京时间），被替换的旧地址不能再付
        assertThat(biz.path("time_expire").asString()).isEqualTo("2026-12-03 10:30:00");
    }

    @Test
    void h5IsWapPayAndNativeClientsAreRefused() {
        Map<String, String> p = query(provider.payments()
                .orElseThrow()
                .create(ctx(), create("h5", "1.00", "CNY"))
                .frontAction()
                .value());
        assertThat(p).containsEntry("method", "alipay.trade.wap.pay");
        JsonNode biz = AlipayPaymentProvider.JSON.readTree(p.get("biz_content"));
        assertThat(biz.path("product_code").asString()).isEqualTo("QUICK_WAP_WAY");
        assertThat(biz.path("quit_url").asString()).startsWith("https://www.example.test/checkout/result");
        for (String client : new String[] {"miniprogram", "app"}) {
            SpiException e = catchThrowableOfType(
                    SpiException.class,
                    () -> provider.payments().orElseThrow().create(ctx(), create(client, "1.00", "CNY")));
            assertThat(e.kind()).isEqualTo(SpiException.Kind.INVALID_REQUEST);
            assertThat(e.reasonCode()).contains(PaymentReasons.STATE);
        }
    }

    @Test
    void onlyRenminbiIsAccepted() {
        SpiException e = catchThrowableOfType(
                SpiException.class,
                () -> provider.payments().orElseThrow().create(ctx(), create("web", "1.00", "USD")));
        assertThat(e.reasonCode()).contains(PaymentReasons.STATE);
    }

    @Test
    void queryBeforeTheBuyerOpensTheUrlIsAwaitingAndPaidMapsTheTrade() {
        PaymentDetails none = provider.payments().orElseThrow().query(ctx(), "TXN1234567890");
        assertThat(none.status()).isEqualTo(PaymentStatus.REQUIRES_PAYMENT_METHOD);
        assertThat(stub.requests).singleElement().satisfies(r -> {
            assertThat(r.signatureOk()).isTrue();
            assertThat(r.method()).isEqualTo("alipay.trade.query");
            assertThat(r.biz().path("out_trade_no").asString()).isEqualTo("TXN1234567890");
        });
        stub.responder = r -> order("TRADE_SUCCESS");
        PaymentDetails paid = provider.payments().orElseThrow().query(ctx(), "TXN1234567890");
        assertThat(paid.status()).isEqualTo(PaymentStatus.SUCCEEDED);
        assertThat(paid.amountReceived()).isEqualTo(Money.of("12.30", CNY));
        assertThat(paid.channelChargeId()).isEqualTo("2026120322001");
        assertThat(paid.paymentMethod().method()).isEqualTo(MethodType.ALIPAY);
        stub.responder = r -> order("WAIT_BUYER_PAY");
        assertThat(provider.payments()
                        .orElseThrow()
                        .query(ctx(), "TXN1234567890")
                        .status())
                .isEqualTo(PaymentStatus.REQUIRES_PAYMENT_METHOD);
        stub.responder = r -> order("TRADE_CLOSED");
        assertThat(provider.payments()
                        .orElseThrow()
                        .query(ctx(), "TXN1234567890")
                        .status())
                .isEqualTo(PaymentStatus.CANCELED);
    }

    @Test
    void aForgedResponseSignatureIsAnUnknownOutcome() {
        stub.responder = r -> order("TRADE_SUCCESS");
        stub.tamperSignature = true;
        SpiException e = catchThrowableOfType(
                SpiException.class, () -> provider.payments().orElseThrow().query(ctx(), "TXN1234567890"));
        assertThat(e.kind()).isEqualTo(SpiException.Kind.UNKNOWN_OUTCOME);
    }

    @Test
    void cancelSkipsUnopenedTradesClosesWaitingOnesAndNeverAPaidOne() {
        provider.payments().orElseThrow().cancel(ctx(), "TXN1234567890");
        assertThat(stub.count("alipay.trade.close"))
                .as("nothing to close before the buyer opens the url")
                .isZero();

        stub.responder = r -> r.method().equals("alipay.trade.query") ? order("WAIT_BUYER_PAY") : success("");
        provider.payments().orElseThrow().cancel(ctx(), "TXN1234567890");
        assertThat(stub.count("alipay.trade.close")).isEqualTo(1);

        stub.responder = r -> order("TRADE_SUCCESS");
        SpiException e = catchThrowableOfType(
                SpiException.class, () -> provider.payments().orElseThrow().cancel(ctx(), "TXN1234567890"));
        assertThat(e.reasonCode()).contains(PaymentReasons.STATE);
        assertThat(stub.count("alipay.trade.close")).isEqualTo(1);
    }

    @Test
    void refundWithFundChangeIsDoneAndARepeatIsConfirmedByQuery() {
        stub.responder = r -> success(",\"fund_change\":\"Y\",\"refund_fee\":\"5.00\"");
        RefundOutcome o = provider.refunds().orElseThrow().refund(ctx(), refund("5.00"));
        assertThat(o.status()).isEqualTo(RefundStatus.SUCCEEDED);
        assertThat(o.channelRefundId()).isEqualTo("TXN1234567890:RA0001");
        assertThat(o.amount()).isEqualTo(Money.of("5.00", CNY));
        StubAlipay.Req sent = stub.requests.getLast();
        assertThat(sent.biz().path("out_request_no").asString()).isEqualTo("RA0001");
        assertThat(sent.biz().path("refund_amount").asString()).isEqualTo("5.00");

        // 同一请求号重复提交：fund_change = N，以退款查询为准
        stub.responder = r -> r.method().equals("alipay.trade.refund")
                ? success(",\"fund_change\":\"N\",\"refund_fee\":\"5.00\"")
                : success(
                        ",\"out_request_no\":\"RA0001\",\"refund_amount\":\"5.00\",\"refund_status\":\"REFUND_SUCCESS\"");
        assertThat(provider.refunds()
                        .orElseThrow()
                        .refund(ctx(), refund("5.00"))
                        .status())
                .isEqualTo(RefundStatus.SUCCEEDED);
        assertThat(stub.requests.getLast().biz().path("out_trade_no").asString())
                .isEqualTo("TXN1234567890");

        // 退款查询按组合退款号拆出两个单号；查不到退款记录按处理中
        stub.responder = r -> success("");
        RefundOutcome pending = provider.refunds().orElseThrow().query(ctx(), "TXN1234567890:RA0001");
        assertThat(pending.status()).isEqualTo(RefundStatus.PENDING);
        assertThat(stub.requests.getLast().biz().path("out_request_no").asString())
                .isEqualTo("RA0001");
    }

    @Test
    void balanceShortIsRetryableAndAClosedTradeIsTurnedToManualReview() {
        stub.responder = r -> fail("ACQ.SELLER_BALANCE_NOT_ENOUGH");
        assertThat(catchThrowableOfType(
                                SpiException.class,
                                () -> provider.refunds().orElseThrow().refund(ctx(), refund("1.00")))
                        .kind())
                .isEqualTo(SpiException.Kind.RETRYABLE);
        stub.responder = r -> fail("ACQ.SYSTEM_ERROR");
        assertThat(catchThrowableOfType(
                                SpiException.class,
                                () -> provider.refunds().orElseThrow().refund(ctx(), refund("1.00")))
                        .kind())
                .isEqualTo(SpiException.Kind.UNKNOWN_OUTCOME);
        stub.responder = r -> fail("ACQ.TRADE_STATUS_ERROR");
        SpiException e = catchThrowableOfType(
                SpiException.class, () -> provider.refunds().orElseThrow().refund(ctx(), refund("1.00")));
        assertThat(e.kind()).isEqualTo(SpiException.Kind.BUSINESS_REJECTED);
        assertThat(e.reasonCode()).contains(PaymentReasons.ALREADY_REFUNDED);
    }

    // ---------------------------------------------------------------- 异步通知

    private static byte[] notify(Map<String, String> fields, java.security.PrivateKey key) {
        Map<String, String> p = new LinkedHashMap<>(fields);
        p.put("sign_type", "RSA2");
        p.put("sign", AlipayCrypto.sign(key, AlipayCrypto.signContent(p, Set.of("sign", "sign_type"))));
        return AlipayCrypto.form(p).getBytes(StandardCharsets.UTF_8);
    }

    static Map<String, String> paidNotice() {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("notify_time", "2026-12-03 10:05:00");
        m.put("notify_type", "trade_status_sync");
        m.put("notify_id", "ac05099524730693a8b330c5ecf72da9786");
        m.put("charset", "utf-8");
        m.put("version", "1.0");
        m.put("app_id", APP_ID);
        m.put("seller_id", "2088000000000001");
        m.put("trade_no", "2026120322001");
        m.put("out_trade_no", "TXN1234567890");
        m.put("trade_status", "TRADE_SUCCESS");
        m.put("total_amount", "12.30");
        m.put("subject", "vsshop 订单 P20261203001");
        m.put("gmt_payment", "2026-12-03 10:04:59");
        return m;
    }

    @Test
    void aSignedPaymentNoticeBecomesPaymentSucceededAndIsAcknowledgedWithSuccess() {
        ParsedWebhook w = provider.webhooks()
                .parse(ctx(), new WebhookRequest(Map.of(), notify(paidNotice(), TestKeys.ALIPAY.getPrivate())));
        assertThat(w.ackBody()).isEqualTo("success");
        assertThat(w.channelEventId()).isEqualTo("TXN1234567890:TRADE_SUCCESS");
        assertThat(w.event().type()).isEqualTo(EventType.PAYMENT_SUCCEEDED);
        assertThat(w.event().channelPaymentId()).isEqualTo("TXN1234567890");
        assertThat(w.event().amount()).isEqualTo(Money.of("12.30", CNY));
        assertThat(w.event().occurredAt()).isEqualTo(Instant.parse("2026-12-03T02:04:59Z"));
    }

    @Test
    void refundAndClosedNoticesAreAcknowledgedButNotPublished() {
        Map<String, String> refund = paidNotice();
        refund.put("out_biz_no", "RA0001");
        refund.put("refund_fee", "5.00");
        refund.put("gmt_refund", "2026-12-04 09:00:00.123");
        ParsedWebhook r = provider.webhooks()
                .parse(ctx(), new WebhookRequest(Map.of(), notify(refund, TestKeys.ALIPAY.getPrivate())));
        assertThat(r.event()).isNull();
        assertThat(r.ackBody()).isEqualTo("success");
        assertThat(r.channelEventId()).isEqualTo("TXN1234567890:TRADE_SUCCESS:RA0001");
        Map<String, String> closed = paidNotice();
        closed.put("trade_status", "TRADE_CLOSED");
        assertThat(provider.webhooks()
                        .parse(ctx(), new WebhookRequest(Map.of(), notify(closed, TestKeys.ALIPAY.getPrivate())))
                        .event())
                .isNull();
    }

    @Test
    void forgedForeignOrTamperedNoticesAreRejected() {
        assertRejected(notify(paidNotice(), TestKeys.APP.getPrivate()));
        Map<String, String> foreign = paidNotice();
        foreign.put("app_id", "2021999999999999");
        assertRejected(notify(foreign, TestKeys.ALIPAY.getPrivate()));
        Map<String, String> seller = paidNotice();
        seller.put("seller_id", "2088999999999999");
        assertRejected(notify(seller, TestKeys.ALIPAY.getPrivate()));
        String tampered = new String(notify(paidNotice(), TestKeys.ALIPAY.getPrivate()), StandardCharsets.UTF_8)
                .replace("total_amount=12.30", "total_amount=0.01");
        assertRejected(tampered.getBytes(StandardCharsets.UTF_8));
    }

    private void assertRejected(byte[] body) {
        SpiException e = catchThrowableOfType(
                SpiException.class, () -> provider.webhooks().parse(ctx(), new WebhookRequest(Map.of(), body)));
        assertThat(e).isNotNull();
        assertThat(e.reasonCode()).contains(PaymentReasons.WEBHOOK_SIGNATURE_INVALID);
    }

    // ---------------------------------------------------------------- 账单

    static byte[] billZip(String detailCsv) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (ZipOutputStream z = new ZipOutputStream(bos, AlipayBill.GBK)) {
            z.putNextEntry(new ZipEntry("20880000000000010156_20261203_业务明细(汇总).csv"));
            z.write("#汇总\n".getBytes(AlipayBill.GBK));
            z.closeEntry();
            z.putNextEntry(new ZipEntry("20880000000000010156_20261203_业务明细.csv"));
            z.write(detailCsv.getBytes(AlipayBill.GBK));
            z.closeEntry();
        }
        return bos.toByteArray();
    }

    static final String HEADER = "支付宝交易号,商户订单号,业务类型,商品名称,创建时间,完成时间,门店编号,门店名称,操作员,终端号,对方账户,"
            + "订单金额（元）,商家实收（元）,支付宝红包（元）,集分宝（元）,支付宝优惠（元）,商家优惠（元）,券核销金额（元）,券名称,"
            + "商家红包消费金额（元）,卡消费金额（元）,退款批次号/请求号,服务费（元）,分润（元）,备注";

    static String row(
            String tradeNo,
            String outTradeNo,
            String type,
            String finished,
            String received,
            String requestNo,
            String fee) {
        return tradeNo + "\t," + outTradeNo + "\t," + type + "\t,订单\t," + finished + "\t," + finished
                + "\t,\t,\t,\t,\t,abc***@x.test\t,12.30\t," + received
                + "\t,0.00\t,0.00\t,0.00\t,0.00\t,0.00\t,\t,0.00\t,0.00\t,"
                + requestNo + "\t," + fee + "\t,0.00\t,\n";
    }

    @Test
    void aUtcDaySpansTwoBeijingBillsParsedFromGbkZips() throws Exception {
        String d3 = "#支付宝业务明细查询\n#账号：[20880000000000010156]\n#起始日期：[2026年12月03日 00:00:00]\n" + HEADER + "\n"
                + row("2026120322001", "TXN1", "交易", "2026-12-03 07:00:00", "12.30", "", "-0.07")
                + row("2026120322001", "TXN1", "退款", "2026-12-03 09:00:00", "-5.00", "RA0001", "0.03")
                + "#-----------------------------------------业务明细列表结束------------------------------------\n"
                + "#交易合计：1笔，商家实收：12.30元\n";
        String d4 = HEADER + "\n" + row("2026120422009", "TXN2", "交易", "2026-12-04 07:30:00", "20.00", "", "-0.12");
        stub.files.put("/bills/d3.zip", billZip(d3));
        stub.files.put("/bills/d4.zip", billZip(d4));
        stub.responder = r -> success(",\"bill_download_url\":\"" + stub.baseUrl() + "/bills/"
                + (r.biz().path("bill_date").asString().equals("2026-12-03") ? "d3" : "d4") + ".zip\"");
        // UTC 12-03 = 北京 12-03 08:00 至 12-04 08:00：12-03 07:00 那笔在 UTC 12-02，不算
        SettlementBatch b = provider.reconciliation()
                .orElseThrow()
                .fetchSettlement(ctxAt(Instant.parse("2026-12-05T06:00:00Z")), LocalDate.parse("2026-12-03"));
        assertThat(b.lines()).hasSize(2);
        assertThat(b.lines().getFirst()).satisfies(l -> {
            assertThat(l.type()).isEqualTo("REFUND");
            assertThat(l.channelRef()).isEqualTo("TXN1:RA0001");
            assertThat(l.gross()).isEqualTo(Money.of("-5.00", CNY));
            assertThat(l.fee()).isEqualTo(Money.of("-0.03", CNY));
            assertThat(l.net()).isEqualTo(Money.of("-4.97", CNY));
        });
        assertThat(b.lines().getLast()).satisfies(l -> {
            assertThat(l.type()).isEqualTo("CHARGE");
            assertThat(l.channelRef()).isEqualTo("2026120422009");
            assertThat(l.channelPaymentId()).isEqualTo("TXN2");
            assertThat(l.gross()).isEqualTo(Money.of("20.00", CNY));
            assertThat(l.fee()).isEqualTo(Money.of("0.12", CNY));
            assertThat(l.net()).isEqualTo(Money.of("19.88", CNY));
            assertThat(l.occurredAt()).isEqualTo(Instant.parse("2026-12-03T23:30:00Z"));
        });
    }

    @Test
    void aMissingBillIsRetryableUntilItShouldExistThenEmpty() {
        stub.responder = r -> "{\"code\":\"40004\",\"msg\":\"Business Failed\",\"sub_code\":\"isp.bill_not_exist\"}";
        LocalDate day = LocalDate.parse("2026-12-03");
        // 北京 12-04 10:30 前（UTC 02:30）拿不到 12-04 的账单
        SpiException e = catchThrowableOfType(
                SpiException.class,
                () -> provider.reconciliation()
                        .orElseThrow()
                        .fetchSettlement(ctxAt(Instant.parse("2026-12-04T01:00:00Z")), day));
        assertThat(e.kind()).isEqualTo(SpiException.Kind.RETRYABLE);
        assertThat(provider.reconciliation()
                        .orElseThrow()
                        .fetchSettlement(ctxAt(Instant.parse("2026-12-05T03:00:00Z")), day)
                        .lines())
                .isEmpty();
    }

    // ---------------------------------------------------------------- 应答

    static String order(String status) {
        return "{\"code\":\"10000\",\"msg\":\"Success\",\"out_trade_no\":\"TXN1234567890\",\"trade_no\":\"2026120322001\","
                + "\"trade_status\":\"" + status
                + "\",\"total_amount\":\"12.30\",\"buyer_user_id\":\"2088102177846875\","
                + "\"buyer_logon_id\":\"abc***@x.test\"}";
    }

    static String success(String more) {
        return "{\"code\":\"10000\",\"msg\":\"Success\"" + more + "}";
    }

    static String fail(String sub) {
        return "{\"code\":\"40004\",\"msg\":\"Business Failed\",\"sub_code\":\"" + sub + "\",\"sub_msg\":\"x\"}";
    }

    static RefundRequest refund(String amount) {
        return new RefundRequest(
                "RA0001", "R1", "TXN1234567890", "2026120322001", Money.of(amount, CNY), "七天无理由", Map.of());
    }
}
