package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.paytoken.PayTokenSigner;
import com.yuanyuan.common.paytoken.PayableToken;
import com.yuanyuan.common.paytoken.PayerType;
import com.yuanyuan.events.payment.DisputeClosed;
import com.yuanyuan.events.payment.DisputeEvidenceDue;
import com.yuanyuan.events.payment.DisputeOpened;
import com.yuanyuan.events.payment.EarlyFraudWarningReceived;
import com.yuanyuan.events.payment.PayFailed;
import com.yuanyuan.events.payment.PayFlowRecorded;
import com.yuanyuan.events.payment.PaySucceeded;
import com.yuanyuan.events.payment.PaymentActionRequired;
import com.yuanyuan.events.payment.RefundFailed;
import com.yuanyuan.events.payment.RefundSucceeded;
import com.yuanyuan.payment.api.CloseOutcome;
import com.yuanyuan.payment.api.PaymentApi;
import com.yuanyuan.payment.api.PaymentApi.PaymentStartView;
import com.yuanyuan.payment.api.PaymentError;
import com.yuanyuan.payment.api.PaymentMethodType;
import com.yuanyuan.payment.api.RefundBizType;
import com.yuanyuan.trade.application.order.PaymentBizCodeBackfill;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.modulith.events.core.EventSerializer;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.mysql.MySQLContainer;

/**
 * 支付单与退款单的业务身份（平台 SPI 计划 A4，变更 platform-spi #16–#22），MySQL + Redis + stripe-mock：
 *
 * <ul>
 *   <li>写入：卡支付（stripe-mock，webhook 推进到已支付）、PayPal（落单后发起，本地尝试）、零元单（内部“无需支付”）、
 *       从未发起支付即关单的墓碑行（含卡低于 $0.50 被拒后关单）——支付单 biz_code 都是交易传入的父单身份，建单后不变；
 *       退款单取原支付单；支付事件（PaySucceeded、PayFlowRecorded、RefundSucceeded）带同一 bizCode
 *   <li>回填：交易侧 {@link PaymentBizCodeBackfill} 按父单号查父单身份（混合身份取公共祖先）只写空值行，退款单随支付单；
 *       交易里没有的父单跳过；不改 version 与 updated_at；重跑无变化
 *   <li>旧事件：A4 之前登记在 EVENT_PUBLICATION 的支付事件（dev 真实样本）反序列化 bizCode 为空串
 * </ul>
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.flyway.enabled=true",
            "management.server.port=0",
            // PayPal 只需“已配置”即可路由；发起支付只建本地尝试，不调 PayPal（地址不可达也无妨）
            "shop.channel.paypal.base-url=http://127.0.0.1:1",
            "shop.channel.paypal.client-id=bizcode-client",
            "shop.channel.paypal.client-secret=bizcode-secret",
            "shop.channel.paypal.webhook-id=WH-BIZCODE"
        })
@ActiveProfiles({"web", "test"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class PaymentBizCodeIntegrationTest {

    static final String WEBHOOK_SECRET = "whsec_test_local_only";
    static final long BUYER = 4242L;
    static final String SELF = "self.vsmall.2c";
    static final String VOUCHER = "voucher.self.vsmall.2c";
    static final AtomicLong IDS = new AtomicLong(9_200_000_000L);

    @SuppressWarnings("resource")
    static final GenericContainer<?> STRIPE_MOCK = new GenericContainer<>("stripe/stripe-mock:v0.206.0")
            .withExposedPorts(12111)
            .waitingFor(Wait.forListeningPort());

    @DynamicPropertySource
    static void stripe(DynamicPropertyRegistry r) {
        STRIPE_MOCK.start();
        r.add(
                "shop.channel.stripe.base-url",
                () -> "http://" + STRIPE_MOCK.getHost() + ":" + STRIPE_MOCK.getMappedPort(12111));
        r.add("shop.channel.stripe.api-key", () -> "sk_test_123");
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Infra {
        @Bean
        @ServiceConnection
        MySQLContainer mysql() {
            return new MySQLContainer("mysql:8.4").withDatabaseName("shop");
        }

        @Bean
        @ServiceConnection(name = "redis")
        GenericContainer<?> redis() {
            return new GenericContainer<>("redis:7.4-alpine")
                    .withCommand("redis-server", "--notify-keyspace-events", "Egx")
                    .withExposedPorts(6379);
        }

        @Bean
        Recorded recorded() {
            return new Recorded();
        }
    }

    /** 支付发出的事件（提交后同步收到）。 */
    static class Recorded {
        final List<DomainEvent> events = new CopyOnWriteArrayList<>();

        @RecordedAfterCommit
        public void on(PaySucceeded e) {
            events.add(e);
        }

        @RecordedAfterCommit
        public void on(PayFlowRecorded e) {
            events.add(e);
        }

        @RecordedAfterCommit
        public void on(RefundSucceeded e) {
            events.add(e);
        }

        <T> List<T> of(Class<T> type) {
            return events.stream().filter(type::isInstance).map(type::cast).toList();
        }
    }

    @LocalServerPort
    int port;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    PaymentApi payments;

    @Autowired
    PayTokenSigner signer;

    @Autowired
    PaymentBizCodeBackfill backfill;

    @Autowired
    Recorded recorded;

    @Autowired
    EventSerializer eventSerializer;

    // ---------------------------------------------------------------- 写入

    @Test
    @Order(1)
    void cardPayOrderCarriesParentBizCodeAndRefundInheritsIt() throws Exception {
        String parent = parent();
        PaymentStartView first = payments.startPayment(startCmd(parent, "20.00", PaymentMethodType.CARD, SELF));
        assertThat(payBizCode(parent)).isEqualTo(SELF);

        // 同一父单再次发起（建单后不变）：传别的身份也不改
        PaymentStartView start = payments.startPayment(startCmd(parent, "20.00", PaymentMethodType.CARD, VOUCHER));
        assertThat(start.payNo()).isEqualTo(first.payNo());
        assertThat(payBizCode(parent)).isEqualTo(SELF);

        succeed(start, 2000);
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(recorded.of(PaySucceeded.class).stream()
                                .filter(e -> e.parentOrderNo().equals(parent)))
                        .singleElement()
                        .satisfies(e -> assertThat(e.bizCode()).isEqualTo(SELF)));
        assertThat(recorded.of(PayFlowRecorded.class).stream()
                        .filter(e -> parent.equals(e.parentOrderNo()) && "COLLECT".equals(e.type())))
                .singleElement()
                .satisfies(e -> assertThat(e.bizCode()).isEqualTo(SELF));

        PaymentApi.RefundView refund = payments.refund(new PaymentApi.RefundRequestCommand(
                RefundBizType.AFTERSALE, "AS-" + uuid(), start.payNo(), null, Money.usd("5.00"), "return"));
        assertThat(jdbc.sql("SELECT biz_code FROM refund_order WHERE refund_no = ?")
                        .param(refund.refundNo())
                        .query(String.class)
                        .single())
                .isEqualTo(SELF);
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(recorded.of(RefundSucceeded.class).stream()
                                .filter(e -> e.refundNo().equals(refund.refundNo())))
                        .singleElement()
                        .satisfies(e -> assertThat(e.bizCode()).isEqualTo(SELF)));
    }

    @Test
    @Order(2)
    void payPalPayOrderIsCreatedAfterPlacementWithTheSameRule() {
        String parent = parent();
        PaymentStartView start = payments.startPayment(startCmd(parent, "0.30", PaymentMethodType.PAYPAL, VOUCHER));
        assertThat(start.provider()).isEqualTo("paypal");
        assertThat(payBizCode(parent)).isEqualTo(VOUCHER);
    }

    @Test
    @Order(3)
    void zeroOrderSettlesWithTheParentBizCode() {
        String parent = parent();
        payments.settleWithoutCharge(new PaymentApi.SettleZeroCommand(
                "zero-" + uuid(), token(parent, "0.00"), "203.0.113.1", "sess", VOUCHER));
        assertThat(payStatus(parent)).isEqualTo("PAID");
        assertThat(payBizCode(parent)).isEqualTo(VOUCHER);
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(recorded.of(PaySucceeded.class).stream()
                                .filter(e -> e.parentOrderNo().equals(parent)))
                        .singleElement()
                        .satisfies(e -> assertThat(e.bizCode()).isEqualTo(VOUCHER)));
    }

    @Test
    @Order(4)
    void tombstoneWrittenOnCloseCarriesTheBizCodeIncludingAfterCardMinimumRejection() {
        // 从未发起支付即关单
        String never = parent();
        assertThat(payments.tryClose(never, "PAY_TIMEOUT", SELF)).isEqualTo(CloseOutcome.CLOSABLE);
        assertThat(payStatus(never)).isEqualTo("CLOSED");
        assertThat(payBizCode(never)).isEqualTo(SELF);

        // 卡低于 $0.50：不建支付单；超时关单落墓碑，同样带身份
        String small = parent();
        assertThatThrownBy(() -> payments.startPayment(startCmd(small, "0.30", PaymentMethodType.CARD, SELF)))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).code())
                .isEqualTo(PaymentError.PAY_AMOUNT_BELOW_CARD_MINIMUM.code());
        assertThat(count("SELECT COUNT(*) FROM pay_order WHERE parent_order_no = '" + small + "'"))
                .isZero();
        assertThat(payments.tryClose(small, "PAY_TIMEOUT", SELF)).isEqualTo(CloseOutcome.CLOSABLE);
        assertThat(payBizCode(small)).isEqualTo(SELF);
    }

    // ---------------------------------------------------------------- 回填

    @Test
    @Order(5)
    void backfillFillsOnlyBlankRowsFromTradeAndLeavesVersionAlone() throws Exception {
        // 前面用例建的单在交易里没有订单：先把它们补成非空，免得被当作“交易查不到”的存量
        jdbc.sql("UPDATE pay_order SET biz_code = 'x' WHERE biz_code = ''").update();
        jdbc.sql("UPDATE refund_order SET biz_code = 'x' WHERE biz_code = ''").update();

        // 混合身份父单（实物 + 服务券）：支付单与其退款单模拟旧版本写入的空值
        String mixed = parent();
        subOrder(mixed, SELF);
        subOrder(mixed, VOUCHER);
        PaymentStartView s = paid(mixed, "30.00", SELF);
        PaymentApi.RefundView refund = payments.refund(new PaymentApi.RefundRequestCommand(
                RefundBizType.AFTERSALE, "AS-" + uuid(), s.payNo(), null, Money.usd("3.00"), "return"));
        // 纯服务券父单的墓碑行
        String voucherOnly = parent();
        subOrder(voucherOnly, VOUCHER);
        payments.tryClose(voucherOnly, "PAY_TIMEOUT", "");
        // 交易里查不到的父单（非订单支付单）：跳过、保持空串、游标前进
        String unknown = parent();
        payments.tryClose(unknown, "PAY_TIMEOUT", "");
        jdbc.sql("UPDATE pay_order SET biz_code = '' WHERE parent_order_no IN (?, ?)")
                .params(mixed, voucherOnly)
                .update();
        jdbc.sql("UPDATE refund_order SET biz_code = '' WHERE refund_no = ?")
                .param(refund.refundNo())
                .update();
        Map<String, Object> before = versionOf(mixed);

        PaymentBizCodeBackfill.Result first = backfill.run();
        assertThat(first.scanned()).isEqualTo(3);
        assertThat(first.skipped()).isEqualTo(1);
        assertThat(first.updated()).isEqualTo(3); // 两张支付单 + 一张退款单
        assertThat(payBizCode(mixed)).isEqualTo(SELF); // 公共祖先
        assertThat(payBizCode(voucherOnly)).isEqualTo(VOUCHER);
        assertThat(payBizCode(unknown)).isEmpty();
        assertThat(jdbc.sql("SELECT biz_code FROM refund_order WHERE refund_no = ?")
                        .param(refund.refundNo())
                        .query(String.class)
                        .single())
                .isEqualTo(SELF);
        assertThat(versionOf(mixed)).isEqualTo(before);

        PaymentBizCodeBackfill.Result again = backfill.run();
        assertThat(again.updated()).isZero();
        assertThat(again.skipped()).isEqualTo(1);
        // 与订单相关的行没有空值
        assertThat(count("SELECT COUNT(*) FROM pay_order WHERE biz_code = '' AND parent_order_no <> '" + unknown + "'"))
                .isZero();
        assertThat(count("SELECT COUNT(*) FROM refund_order WHERE biz_code = ''"))
                .isZero();
    }

    // ---------------------------------------------------------------- 旧事件

    /**
     * A4 之前登记、尚未投递的支付事件仍能消费：PaySucceeded、PayFailed、PayFlowRecorded、RefundSucceeded、RefundFailed 的夹具是 dev 库
     * EVENT_PUBLICATION 里改动前的真实 serialized_event（不含个人信息）；dev 没有登记过的五种按旧签名构造后去掉 bizCode 字段。
     * 都经 Modulith 实际使用的 EventSerializer 反序列化为空串；新格式往返保留 bizCode。
     */
    @Test
    @Order(6)
    void paymentEventsRegisteredBeforeBizCodeStillDeserialize() throws Exception {
        for (Class<? extends DomainEvent> type : List.of(
                PaySucceeded.class,
                PayFailed.class,
                PayFlowRecorded.class,
                RefundSucceeded.class,
                RefundFailed.class)) {
            String json;
            try (var in = getClass().getResourceAsStream("/events/pre-biz-code/" + type.getSimpleName() + ".json")) {
                assertThat(in).as(type.getSimpleName()).isNotNull();
                json = new String(in.readAllBytes(), StandardCharsets.UTF_8).strip();
            }
            assertLegacyAndTagged(json, type);
        }
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        Money m = Money.usd("1.00");
        // 按旧签名的字段构造（bizCode 为 null，紧凑构造器归一为空串），序列化后去掉 bizCode 即 A4 之前的 JSON
        List<DomainEvent> constructed = List.of(
                new PaymentActionRequired("e1", "P1", now, "PAY1", "P1", "TXN1", 7L, null),
                new DisputeOpened(
                        "e2", "D1", now, "D1", "PAY1", "P1", "TXN1", m, "fraudulent", now, 7L, null),
                new DisputeClosed("e3", "D1", now, "D1", "PAY1", "P1", "TXN1", "WON", m, null),
                new EarlyFraudWarningReceived(
                        "e4", "W1", now, "PAY1", "P1", "TXN1", "W1", "made_with_stolen_card", 7L, null),
                new DisputeEvidenceDue("e5", "D1", now, "D1", "P1", m, "fraudulent", now, false, null));
        for (DomainEvent e : constructed) {
            String json = eventSerializer.serialize(e).toString().replace(",\"bizCode\":\"\"", "");
            assertLegacyAndTagged(json, e.getClass());
        }
    }

    private void assertLegacyAndTagged(String json, Class<? extends DomainEvent> type) {
        assertThat(json).as(type.getSimpleName()).doesNotContain("bizCode");
        DomainEvent legacy = eventSerializer.deserialize(json, type);
        assertThat(legacy.eventId()).as(type.getSimpleName()).isNotBlank();
        assertThat(bizCodeOf(legacy)).as(type.getSimpleName()).isEmpty();
        DomainEvent tagged = eventSerializer.deserialize(
                json.substring(0, json.length() - 1) + ",\"bizCode\":\"" + SELF + "\"}", type);
        assertThat(bizCodeOf(tagged)).as(type.getSimpleName()).isEqualTo(SELF);
        assertThat(eventSerializer.deserialize(eventSerializer.serialize(tagged).toString(), type))
                .as(type.getSimpleName())
                .isEqualTo(tagged);
    }

    private static String bizCodeOf(DomainEvent e) {
        return switch (e) {
            case PaySucceeded x -> x.bizCode();
            case PayFailed x -> x.bizCode();
            case PayFlowRecorded x -> x.bizCode();
            case RefundSucceeded x -> x.bizCode();
            case RefundFailed x -> x.bizCode();
            case PaymentActionRequired x -> x.bizCode();
            case DisputeOpened x -> x.bizCode();
            case DisputeClosed x -> x.bizCode();
            case EarlyFraudWarningReceived x -> x.bizCode();
            case DisputeEvidenceDue x -> x.bizCode();
            default -> throw new IllegalArgumentException(e.getClass().getName());
        };
    }

    // ---------------------------------------------------------------- 工具

    static String parent() {
        return "PBC" + IDS.incrementAndGet();
    }

    static String uuid() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 16);
    }

    PayableToken token(String parent, String amount) {
        return signer.signed(new PayableToken(
                parent,
                PayerType.BUYER,
                BUYER,
                Money.usd(amount),
                "NORMAL",
                Instant.now().plus(Duration.ofMinutes(15)).truncatedTo(ChronoUnit.MILLIS),
                Instant.now().truncatedTo(ChronoUnit.MILLIS),
                null));
    }

    PaymentApi.StartPaymentCommand startCmd(String parent, String amount, PaymentMethodType method, String bizCode) {
        return new PaymentApi.StartPaymentCommand(
                UUID.randomUUID().toString(),
                token(parent, amount),
                method,
                null,
                false,
                "203.0.113.1",
                "sess-" + BUYER,
                bizCode);
    }

    /** 交易子单（只填必填列）：回填按父单号向交易查身份。 */
    void subOrder(String parent, String bizCode) {
        long id = IDS.incrementAndGet();
        jdbc.sql(
                        "INSERT INTO trade_order (id, order_no, parent_order_no, user_id, seller_id, shop_id, fulfillment_type,"
                                + " split_key, status, flow_code, order_flow_type, flow_version, stage, stage_entered_at,"
                                + " item_amount, pay_amount, biz_code, created_at, updated_at) VALUES (?, ?, ?, ?, 1, 1, ?, ?,"
                                + " 'WAIT_PAY', 'BUILTIN_V1', 'PHYSICAL_PLATFORM', 1, 'PAY', UTC_TIMESTAMP(3), 10.00, 10.00, ?,"
                                + " UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))")
                .params(
                        id,
                        "S" + id,
                        parent,
                        BUYER,
                        VOUCHER.equals(bizCode) ? "VOUCHER" : "PHYSICAL",
                        "g" + id,
                        bizCode)
                .update();
    }

    String payBizCode(String parent) {
        return jdbc.sql("SELECT biz_code FROM pay_order WHERE parent_order_no = ?")
                .param(parent)
                .query(String.class)
                .single();
    }

    String payStatus(String parent) {
        return jdbc.sql("SELECT status FROM pay_order WHERE parent_order_no = ?")
                .param(parent)
                .query(String.class)
                .single();
    }

    Map<String, Object> versionOf(String parent) {
        return jdbc.sql("SELECT version, updated_at FROM pay_order WHERE parent_order_no = ?")
                .param(parent)
                .query()
                .singleRow();
    }

    long count(String sql) {
        return jdbc.sql(sql).query(Long.class).single();
    }

    /** 卡支付经 stripe-mock 发起，自签 payment_intent.succeeded 推进到已支付。 */
    PaymentStartView paid(String parent, String amount, String bizCode) throws Exception {
        PaymentStartView start = payments.startPayment(startCmd(parent, amount, PaymentMethodType.CARD, bizCode));
        succeed(start, Money.usd(amount).amount().movePointRight(2).longValueExact());
        return start;
    }

    void succeed(PaymentStartView start, long cents) throws Exception {
        String pi = jdbc.sql("SELECT channel_payment_id FROM pay_transaction WHERE txn_no = ?")
                .param(start.txnNo())
                .query(String.class)
                .single();
        HttpResponse<String> r = webhook(succeededEvent("evt_" + uuid(), pi, cents, "ch_" + uuid()));
        assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(jdbc.sql("SELECT status FROM pay_order WHERE pay_no = ?")
                                .param(start.payNo())
                                .query(String.class)
                                .single())
                        .isEqualTo("PAID"));
    }

    static String succeededEvent(String id, String pi, long amount, String charge) {
        return "{\"id\":\"" + id + "\",\"object\":\"event\",\"api_version\":\"2026-09-30.preview\","
                + "\"type\":\"payment_intent.succeeded\",\"created\":"
                + Instant.now().getEpochSecond()
                + ",\"data\":{\"object\":{\"id\":\"" + pi + "\",\"object\":\"payment_intent\",\"amount\":" + amount
                + ",\"amount_received\":" + amount + ",\"currency\":\"usd\",\"status\":\"succeeded\","
                + "\"latest_charge\":\"" + charge + "\",\"metadata\":{\"pay_no\":\"P\"}}}}";
    }

    HttpResponse<String> webhook(String payload) throws Exception {
        long ts = Instant.now().getEpochSecond();
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(WEBHOOK_SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        String sig = HexFormat.of().formatHex(mac.doFinal((ts + "." + payload).getBytes(StandardCharsets.UTF_8)));
        return HttpClient.newHttpClient()
                .send(
                        HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/webhooks/stripe"))
                                .header("Content-Type", "application/json")
                                .header("Stripe-Signature", "t=" + ts + ",v1=" + sig)
                                .POST(HttpRequest.BodyPublishers.ofString(payload))
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
    }
}
