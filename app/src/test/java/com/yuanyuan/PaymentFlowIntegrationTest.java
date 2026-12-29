package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.yuanyuan.channel.payment.api.ChannelPaymentApi;
import com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelPaymentQueryResult;
import com.yuanyuan.channel.payment.api.ChannelPaymentError;
import com.yuanyuan.channel.payment.api.ChannelStatus;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.common.model.CooperationMode;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.common.paytoken.PayTokenSigner;
import com.yuanyuan.common.paytoken.PayableToken;
import com.yuanyuan.common.paytoken.PayerType;
import com.yuanyuan.common.paytoken.RiskTicket;
import com.yuanyuan.events.payment.PayFailed;
import com.yuanyuan.events.payment.PayFlowRecorded;
import com.yuanyuan.events.payment.PaySucceeded;
import com.yuanyuan.events.payment.RefundSucceeded;
import com.yuanyuan.events.trade.OrderClosed;
import com.yuanyuan.events.trade.OrderLineBrief;
import com.yuanyuan.events.trade.OrderPaid;
import com.yuanyuan.events.trade.PaidAfterClosed;
import com.yuanyuan.payment.api.CloseOutcome;
import com.yuanyuan.payment.api.FailReason;
import com.yuanyuan.payment.api.PayOrderStatus;
import com.yuanyuan.payment.api.PaymentApi;
import com.yuanyuan.payment.api.PaymentApi.PaymentConfirmView;
import com.yuanyuan.payment.api.PaymentApi.PaymentMethodPreviewView;
import com.yuanyuan.payment.api.PaymentApi.PaymentStartView;
import com.yuanyuan.payment.api.PaymentMethodType;
import com.yuanyuan.payment.api.RefundBizType;
import com.yuanyuan.payment.api.RefundStatus;
import com.yuanyuan.payment.api.TxnStatus;
import com.yuanyuan.payment.application.PaymentCompensation;
import com.yuanyuan.settlement.api.LedgerQueryApi;
import com.yuanyuan.settlement.api.LedgerQueryApi.JournalView;
import com.yuanyuan.settlement.api.LedgerQueryApi.PostingView;
import java.math.BigDecimal;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.data.redis.autoconfigure.DataRedisConnectionDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 支付切片端到端（MySQL + Redis + stripe-mock v0.206.0 容器）：
 *
 * <ul>
 *   <li>Stripe 适配器经 stripe-mock：创建 PaymentIntent、inspect 确认令牌、确认、查询、取消、退款（stripe-mock 无状态，状态迁移由自签 webhook 样本驱动）
 *   <li>webhook：正确签名推进到 PAID 并发 PaySucceeded / PayFlowRecorded；错误签名 400；重放幂等（DUPLICATE）；乱序（succeeded 先于 processing / failed）
 *   <li>账本：PayFlowRecorded（COLLECT）与 OrderPaid 生成借贷平衡的凭证，合同负债 = 商品与运费扣优惠净额；后台账本接口（settlement:read）
 *   <li>tryClose：已支付 → PAYING；关单后到账 → 支付单保持 CLOSED、不发 PaySucceeded、自动全额退款 PAID_AFTER_CLOSED（与交易 PaidAfterClosed 只退一次）；
 *       未发起支付即关单 → 墓碑，旧令牌不能再支付
 *   <li>令牌：payableToken 篡改 / 过期、riskTicket BLOCK；退款幂等与超额；兜底查询、补拉与事件重试
 * </ul>
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.flyway.enabled=true", "management.server.port=0"})
@ActiveProfiles({"web", "test"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class PaymentFlowIntegrationTest {

    static final String WEBHOOK_SECRET = "whsec_test_local_only";
    static final long BUYER = 42L;

    @SuppressWarnings("resource")
    static final GenericContainer<?> STRIPE_MOCK = SharedContainers.stripeMock();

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
            return SharedMySql.database();
        }

        @Bean
        DataRedisConnectionDetails redis() {
            return SharedContainers.redis();
        }

        @Bean
        PaymentEvents paymentEvents() {
            return new PaymentEvents();
        }

        /** 渠道状态注入（stripe-mock 无状态）：默认全部委托真实的 channel-payment。 */
        @Bean
        @Primary
        ChannelPaymentOverrides channelOverrides(
                @Qualifier("channelPaymentService") com.yuanyuan.channel.payment.api.ChannelPaymentApi real) {
            return new ChannelPaymentOverrides(real);
        }
    }

    /** 记录支付发出的事件（发布时同步收到）。 */
    static class PaymentEvents {
        final List<DomainEvent> received = new CopyOnWriteArrayList<>();

        @RecordedAfterCommit
        public void on(PaySucceeded e) {
            received.add(e);
        }

        @RecordedAfterCommit
        public void on(PayFailed e) {
            received.add(e);
        }

        @RecordedAfterCommit
        public void on(com.yuanyuan.events.payment.PaymentActionRequired e) {
            received.add(e);
        }

        @RecordedAfterCommit
        public void on(PayFlowRecorded e) {
            received.add(e);
        }

        @RecordedAfterCommit
        public void on(RefundSucceeded e) {
            received.add(e);
        }

        <T> List<T> of(Class<T> type, String parentOrderNo) {
            return received.stream()
                    .filter(type::isInstance)
                    .map(type::cast)
                    .filter(e -> switch (e) {
                        case PaySucceeded p -> p.parentOrderNo().equals(parentOrderNo);
                        case PayFailed p -> p.parentOrderNo().equals(parentOrderNo);
                        case com.yuanyuan.events.payment.PaymentActionRequired p ->
                            p.parentOrderNo().equals(parentOrderNo);
                        case PayFlowRecorded p -> parentOrderNo.equals(p.parentOrderNo());
                        case RefundSucceeded p -> parentOrderNo.equals(p.parentOrderNo());
                        default -> false;
                    })
                    .toList();
        }
    }

    @LocalServerPort
    int port;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    ApplicationEventPublisher publisher;

    @Autowired
    TransactionTemplate tx;

    @Autowired
    PaymentApi payments;

    @Autowired
    LedgerQueryApi ledger;

    @Autowired
    PayTokenSigner signer;

    @Autowired
    PaymentCompensation compensation;

    @Autowired
    PaymentEvents events;

    @Autowired
    ChannelPaymentOverrides channel;

    @Autowired
    com.yuanyuan.payment.infrastructure.PayTransactionMapper txnMapper;

    @Autowired
    org.springframework.data.redis.core.StringRedisTemplate redis;

    final JsonMapper json = JsonMapper.builder().build();
    final CookieManager cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
    final HttpClient http = HttpClient.newBuilder().cookieHandler(cookies).build();

    /** 第一笔：已支付的父单，后续用例复用。 */
    String paidParent;

    String paidPayNo;
    String paidTxnNo;

    @BeforeAll
    void loginAdmin() throws Exception {
        JsonNode first = body(send(
                "POST",
                "/api/admin/v1/auth/login",
                "{\"email\":\"admin@example.test\",\"password\":\"Test-Admin-Password-1\"}"));
        HttpResponse<String> enrolled = send(
                "POST",
                "/api/admin/v1/auth/mfa/enroll",
                "{\"enrollToken\":\"" + first.get("enrollToken").asString() + "\",\"totp\":\""
                        + AccountFlowIntegrationTest.totp(
                                first.get("totpSecret").asString(), 0) + "\"}");
        assertThat(enrolled.statusCode()).as(enrolled.body()).isEqualTo(200);
    }

    // ---------------------------------------------------------------- 收银台经 stripe-mock

    @Test
    @Order(1)
    void startPrepareConfirmThroughStripeMockThenWebhookSucceeds() throws Exception {
        paidParent = parent();
        PaymentStartView start = start(paidParent, "109.59");
        paidPayNo = start.payNo();
        paidTxnNo = start.txnNo();
        assertThat(start.provider()).isEqualTo("stripe");
        assertThat(start.serverConfirmation()).isTrue();
        assertThat(start.amount()).isEqualTo(Money.usd("109.59"));
        assertThat(start.frontAction().type()).isEqualTo("CLIENT_SECRET");
        assertThat(start.frontAction().value()).contains("_secret_");
        String pi = channelPaymentId(paidTxnNo);
        assertThat(pi).startsWith("pi_");
        // client_secret 以密文保存
        assertThat(jdbc.sql("SELECT client_secret_enc FROM pay_transaction WHERE txn_no = ?")
                        .param(paidTxnNo)
                        .query(String.class)
                        .single())
                .doesNotContain("_secret_");

        // 重复发起（同一金额）复用同一尝试，返回原前端动作
        PaymentStartView again = start(paidParent, "109.59");
        assertThat(again.txnNo()).isEqualTo(paidTxnNo);
        assertThat(again.frontAction().value()).isEqualTo(start.frontAction().value());

        PaymentMethodPreviewView preview = prepare(start, "ctoken_123");
        assertThat(preview.captchaRequired()).isFalse();
        assertThat(preview.paymentIdentity()).hasSize(64).doesNotContain("AuoSJ18zsVWV9SPc");

        // stripe-mock 的确认返回固定样例（回到 requires_payment_method），映射为本次确认失败；真实结果由 webhook 推进
        PaymentConfirmView confirmed = confirm(start, preview.paymentIdentity(), "ALLOW", "ctoken_123");
        assertThat(confirmed.status()).isIn(TxnStatus.FAILED, TxnStatus.PROCESSING);

        HttpResponse<String> r =
                webhook(paymentIntentEvent("evt_" + uuid(), "payment_intent.succeeded", pi, 10959, "ch_" + uuid()));
        assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
        assertThat(body(r).get("status").asString()).isEqualTo("PUBLISHED");

        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(payOrderStatus(paidParent)).isEqualTo("PAID"));
        assertThat(events.of(PaySucceeded.class, paidParent)).singleElement().satisfies(e -> {
            assertThat(e.txnNo()).isEqualTo(paidTxnNo);
            assertThat(e.amount()).isEqualTo(Money.usd("109.59"));
            assertThat(e.channelChargeId()).startsWith("ch_");
            assertThat(e.bizNo()).isEqualTo(paidParent);
        });
        // 收款手续费 FEE 由成功后的渠道查询另记（切片 P #363，stripe-mock 样例手续费可能为 0），这里只看收款流水
        assertThat(events.of(PayFlowRecorded.class, paidParent).stream()
                        .filter(e -> !"FEE".equals(e.type()))
                        .toList())
                .singleElement()
                .satisfies(e -> {
                    assertThat(e.type()).isEqualTo("COLLECT");
                    assertThat(e.direction()).isEqualTo(1);
                    assertThat(e.amount()).isEqualTo(Money.usd("109.59"));
                });

        PaymentApi.PayOrderView v = payments.queryByParentOrder(paidParent);
        assertThat(v.status()).isEqualTo(PayOrderStatus.PAID);
        assertThat(v.paidTxnNo()).isEqualTo(paidTxnNo);
        assertThat(v.paidAmount()).isEqualTo(Money.usd("109.59"));
        assertThat(v.transactions())
                .singleElement()
                .satisfies(t -> assertThat(t.status()).isEqualTo(TxnStatus.SUCCEEDED));

        // 已支付后再发起：PAY_ALREADY_PAID
        assertThatThrownBy(() -> start(paidParent, "109.59"))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).code())
                .isEqualTo("PAY_ALREADY_PAID");
    }

    @Test
    @Order(2)
    void webhookReplayIsIdempotentAndBadSignatureIs400() throws Exception {
        String pi = channelPaymentId(paidTxnNo);
        String evt = "evt_" + uuid();
        String payload = paymentIntentEvent(evt, "payment_intent.succeeded", pi, 10959, "ch_replay");
        assertThat(body(webhook(payload)).get("status").asString()).isEqualTo("PUBLISHED");
        // 同一事件重放：收件箱去重
        assertThat(body(webhook(payload)).get("status").asString()).isEqualTo("DUPLICATE");
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(jdbc.sql("SELECT process_status FROM channel_event WHERE event_id = ?")
                                .param(evt)
                                .query(String.class)
                                .optional()
                                .orElse(null))
                        .isEqualTo("IGNORED"));
        assertThat(events.of(PaySucceeded.class, paidParent)).hasSize(1);
        assertThat(count("SELECT COUNT(*) FROM payment_webhook_inbox WHERE channel_event_id = '" + evt + "'"))
                .isEqualTo(1);

        // 错误签名 / 缺签名 / 过期时间戳：400，不落收件箱
        String bad = paymentIntentEvent("evt_bad_" + uuid(), "payment_intent.succeeded", pi, 10959, "ch_x");
        HttpResponse<String> wrong = postWebhook(bad, "t=" + Instant.now().getEpochSecond() + ",v1=deadbeef");
        assertThat(wrong.statusCode()).isEqualTo(400);
        assertThat(body(wrong).get("code").asString()).isEqualTo("CHANNEL_PAYMENT_WEBHOOK_SIGNATURE_INVALID");
        assertThat(postWebhook(bad, null).statusCode()).isEqualTo(400);
        long old = Instant.now().minus(Duration.ofMinutes(10)).getEpochSecond();
        assertThat(postWebhook(bad, signature(bad, old)).statusCode()).isEqualTo(400);
        assertThat(count("SELECT COUNT(*) FROM payment_webhook_inbox WHERE channel_event_id LIKE 'evt_bad_%'"))
                .isZero();

        // 不关心的事件类型：落收件箱、不发布
        assertThat(body(webhook("{\"id\":\"evt_" + uuid() + "\",\"type\":\"customer.created\",\"created\":"
                                + Instant.now().getEpochSecond() + ",\"data\":{\"object\":{\"id\":\"cus_1\"}}}"))
                        .get("status")
                        .asString())
                .isEqualTo("IGNORED");
    }

    @Test
    @Order(3)
    void outOfOrderEventsOnlyApplyLegalTransitions() throws Exception {
        String p = parent();
        PaymentStartView start = start(p, "25.00");
        String pi = channelPaymentId(start.txnNo());
        webhook(paymentIntentEvent("evt_" + uuid(), "payment_intent.succeeded", pi, 2500, "ch_" + uuid()));
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(payOrderStatus(p)).isEqualTo("PAID"));

        // processing 与 payment_failed 晚于 succeeded 到达：不迁移，记 IGNORED
        String late1 = "evt_" + uuid();
        String late2 = "evt_" + uuid();
        webhook(paymentIntentEvent(late1, "payment_intent.processing", pi, 2500, null));
        webhook(failedEvent(late2, pi, 2500));
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(
                        () -> assertThat(jdbc.sql("SELECT process_status FROM channel_event WHERE event_id IN (?, ?)")
                                        .params(late1, late2)
                                        .query(String.class)
                                        .list())
                                .containsOnly("IGNORED")
                                .hasSize(2));
        assertThat(txnStatus(start.txnNo())).isEqualTo("SUCCEEDED");
        assertThat(events.of(PayFailed.class, p)).isEmpty();

        // 金额不一致：不推进，AMOUNT_MISMATCH
        String p2 = parent();
        PaymentStartView s2 = start(p2, "30.00");
        String mismatch = "evt_" + uuid();
        webhook(paymentIntentEvent(mismatch, "payment_intent.succeeded", channelPaymentId(s2.txnNo()), 100, "ch_m"));
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(jdbc.sql("SELECT process_status FROM channel_event WHERE event_id = ?")
                                .param(mismatch)
                                .query(String.class)
                                .optional()
                                .orElse(null))
                        .isEqualTo("AMOUNT_MISMATCH"));
        assertThat(payOrderStatus(p2)).isEqualTo("WAIT_PAY");

        // 失败事件：CREATED → FAILED，发 PayFailed；随后的 processing（旧事件）不覆盖
        webhook(failedEvent("evt_" + uuid(), channelPaymentId(s2.txnNo()), 3000));
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(txnStatus(s2.txnNo())).isEqualTo("FAILED"));
        assertThat(events.of(PayFailed.class, p2))
                .singleElement()
                .satisfies(e -> assertThat(e.failReason()).isEqualTo("INSUFFICIENT_FUNDS"));
        webhook(paymentIntentEvent(
                "evt_" + uuid(), "payment_intent.processing", channelPaymentId(s2.txnNo()), 3000, null));
        Thread.sleep(500);
        assertThat(txnStatus(s2.txnNo())).isEqualTo("FAILED");
        // 失败的尝试可复用（换卡再确认）：再次发起返回同一尝试
        assertThat(start(p2, "30.00").txnNo()).isEqualTo(s2.txnNo());
    }

    // ---------------------------------------------------------------- 账本

    @Test
    @Order(4)
    void collectAndOrderPaidPostBalancedJournals() throws Exception {
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() ->
                        assertThat(ledger.journalsByBiz("PAY", paidParent)).hasSize(1));
        JournalView collect = ledger.journalsByBiz("PAY", paidParent).getFirst();
        assertThat(collect.postings())
                .containsExactlyInAnyOrder(
                        new PostingView("PLATFORM_CLEARING:STRIPE", "D", Money.usd("109.59")),
                        new PostingView("BUYER_RECEIPT_SUSPENSE", "C", Money.usd("109.59")));

        // 交易按子单发 OrderPaid（这里两张子单）：借 BUYER_RECEIPT_SUSPENSE / 贷 SALES_TAX_PAYABLE、DEFERRED_REVENUE
        String o1 = paidParent + "-1";
        String o2 = paidParent + "-2";
        OrderPaid paid1 = orderPaid(
                o1,
                List.of(
                        detail(1L, "ITEM_PRICE", "79.98", null),
                        detail(1L, "ORDER_PROMO", "-5.00", null),
                        detail(null, "FREIGHT", "5.99", null),
                        detail(null, "SHIPPING_PROMO", "-5.99", null),
                        detail(1L, "TAX", "6.19", null),
                        detail(null, "REGULATORY_FEE", "0.28", null)),
                "81.45");
        OrderPaid paid2 = orderPaid(
                o2,
                List.of(
                        detail(2L, "ITEM_PRICE", "25.00", null),
                        detail(null, "FREIGHT", "1.00", null),
                        detail(2L, "TAX", "2.14", null)),
                "28.14");
        publishInTx(paid1);
        publishInTx(paid1); // 重复投递：凭证按 eventId 幂等
        publishInTx(paid2);
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
            assertThat(ledger.journalsByBiz("PAY", o1)).hasSize(1);
            assertThat(ledger.journalsByBiz("PAY", o2)).hasSize(1);
        });
        assertThat(ledger.journalsByBiz(null, o1).getFirst().postings())
                .containsExactlyInAnyOrder(
                        new PostingView("BUYER_RECEIPT_SUSPENSE", "D", Money.usd("81.45")),
                        new PostingView("SALES_TAX_PAYABLE", "C", Money.usd("6.47")),
                        new PostingView("DEFERRED_REVENUE", "C", Money.usd("74.98")));
        // 父单实付 = Σ 子单实付：待匹配收款科目在该父单上抵消为 0；每张凭证借贷平衡
        Money suspense = Money.zero();
        for (String biz : List.of(paidParent, o1, o2)) {
            for (JournalView j : ledger.journalsByBiz("PAY", biz)) {
                Money d = Money.zero();
                Money c = Money.zero();
                for (PostingView p : j.postings()) {
                    if ("D".equals(p.direction())) {
                        d = d.plus(p.amount());
                    } else {
                        c = c.plus(p.amount());
                    }
                    if (p.accountCode().equals("BUYER_RECEIPT_SUSPENSE")) {
                        suspense = "D".equals(p.direction()) ? suspense.plus(p.amount()) : suspense.minus(p.amount());
                    }
                }
                assertThat(d).isEqualTo(c);
            }
        }
        assertThat(suspense.isZero()).isTrue();
        assertThat(ledger.balances(null, "DEFERRED_REVENUE"))
                .singleElement()
                .satisfies(b -> assertThat(b.credit().amount()).isGreaterThanOrEqualTo(new BigDecimal("100.98")));
        LocalDate today = LocalDate.now(ZoneId.of("America/Los_Angeles"));
        assertThat(ledger.dailySummary(today)).isNotEmpty();

        // 明细之和 ≠ 实付：不记账（消费失败、告警）
        String bad = paidParent + "-9";
        publishInTx(orderPaid(bad, List.of(detail(1L, "ITEM_PRICE", "10.00", null)), "11.00"));
        Thread.sleep(1000);
        assertThat(ledger.journalsByBiz("PAY", bad)).isEmpty();

        // 管理后台账本接口（settlement:read）
        HttpResponse<String> js = send("GET", "/api/admin/v1/settlement/ledger/journals?bizNo=" + o1, null);
        assertThat(js.statusCode()).as(js.body()).isEqualTo(200);
        JsonNode j0 = body(js).get(0);
        assertThat(j0.get("bizType").asString()).isEqualTo("PAY");
        assertThat(j0.get("postings").size()).isEqualTo(3);
        assertThat(j0.get("postings").get(0).get("amount").get("amount").isString())
                .isTrue();
        HttpResponse<String> bs =
                send("GET", "/api/admin/v1/settlement/ledger/balances?accountPrefix=PLATFORM_CLEARING", null);
        assertThat(bs.statusCode()).isEqualTo(200);
        assertThat(body(bs).get(0).get("accountCode").asString()).isEqualTo("PLATFORM_CLEARING:STRIPE");
        assertThat(send("GET", "/api/admin/v1/settlement/ledger/balances?asOf=bad", null)
                        .statusCode())
                .isEqualTo(400);
        assertThat(send("GET", "/api/admin/v1/settlement/ledger/daily-summary?businessDay=" + today, null)
                        .statusCode())
                .isEqualTo(200);
        assertThat(send("GET", "/api/admin/v1/settlement/ledger/daily-summary?businessDay=x", null)
                        .statusCode())
                .isEqualTo(400);
    }

    // ---------------------------------------------------------------- 关单与到账竞态

    @Test
    @Order(5)
    void tryCloseAndLatePaymentRace() throws Exception {
        // 已支付：PAYING，交易顺延关单
        assertThat(payments.tryClose(paidParent, "PAY_TIMEOUT")).isEqualTo(CloseOutcome.PAYING);

        // 未终结尝试：查询 → 取消 → 关闭支付单
        String p = parent();
        PaymentStartView start = start(p, "40.00");
        String pi = channelPaymentId(start.txnNo());
        assertThat(payments.tryClose(p, "PAY_TIMEOUT")).isEqualTo(CloseOutcome.CLOSABLE);
        assertThat(payOrderStatus(p)).isEqualTo("CLOSED");
        assertThat(txnStatus(start.txnNo())).isEqualTo("CANCELED");
        assertThat(payments.tryClose(p, "PAY_TIMEOUT")).isEqualTo(CloseOutcome.CLOSABLE); // 幂等
        assertThatThrownBy(() -> start(p, "40.00"))
                .extracting(e -> ((BizException) e).code())
                .isEqualTo("PAY_ORDER_CLOSED");

        // 关单后成功事件才到：支付单保持 CLOSED，不发 PaySucceeded，该笔全额退款 PAID_AFTER_CLOSED
        String charge = "ch_" + uuid();
        webhook(paymentIntentEvent("evt_" + uuid(), "payment_intent.succeeded", pi, 4000, charge));
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(jdbc.sql(
                                        "SELECT status FROM refund_order WHERE biz_type = 'PAID_AFTER_CLOSED' AND biz_no = ?")
                                .param(start.txnNo())
                                .query(String.class)
                                .optional())
                        .contains("SUCCEEDED"));
        assertThat(payOrderStatus(p)).isEqualTo("CLOSED");
        assertThat(txnStatus(start.txnNo())).isEqualTo("SUCCEEDED");
        assertThat(events.of(PaySucceeded.class, p)).isEmpty();
        assertThat(events.of(RefundSucceeded.class, p)).singleElement().satisfies(e -> {
            assertThat(e.refundBizType()).isEqualTo("PAID_AFTER_CLOSED");
            assertThat(e.amount()).isEqualTo(Money.usd("40.00"));
            assertThat(e.bizNo()).isEqualTo(start.txnNo());
        });
        assertThat(events.of(PayFlowRecorded.class, p).stream()
                        .filter(e -> !"FEE".equals(e.type()))
                        .toList())
                .extracting(PayFlowRecorded::type)
                .containsExactlyInAnyOrder("COLLECT", "REFUND");
        assertThat(jdbc.sql("SELECT refunded_amount FROM pay_transaction WHERE txn_no = ?")
                        .param(start.txnNo())
                        .query(BigDecimal.class)
                        .single())
                .isEqualByComparingTo("40.00");

        // 交易随后发 PaidAfterClosed：同一 (biz_type, biz_no)，不重复退款
        publishInTx(new PaidAfterClosed(
                DomainEvent.newEventId(),
                p,
                Instant.now(),
                BUYER,
                start.payNo(),
                start.txnNo(),
                Money.usd("40.00"),
                "self.vsmall.2c"));
        Thread.sleep(1000);
        assertThat(count("SELECT COUNT(*) FROM refund_order WHERE txn_no = '" + start.txnNo() + "'"))
                .isEqualTo(1);
        // 账本：关单后到账的收款与退款只经过待匹配科目（REFUND 凭证按退款单号）
        String refundNo = jdbc.sql("SELECT refund_no FROM refund_order WHERE txn_no = ?")
                .param(start.txnNo())
                .query(String.class)
                .single();
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(ledger.journalsByBiz("REFUND", refundNo))
                        .singleElement()
                        .satisfies(j -> assertThat(j.postings())
                                .containsExactlyInAnyOrder(
                                        new PostingView("REFUND_SUSPENSE", "D", Money.usd("40.00")),
                                        new PostingView("PLATFORM_CLEARING:STRIPE", "C", Money.usd("40.00")))));

        // 从未发起支付即关单：墓碑，此后旧令牌不能再支付
        String never = parent();
        assertThat(payments.tryClose(never, "BUYER_CANCEL")).isEqualTo(CloseOutcome.CLOSABLE);
        assertThatThrownBy(() -> start(never, "10.00"))
                .extracting(e -> ((BizException) e).code())
                .isEqualTo("PAY_ORDER_CLOSED");
        assertThatThrownBy(() -> payments.queryByParentOrder(never))
                .extracting(e -> ((BizException) e).code())
                .isEqualTo("PAY_ORDER_NOT_FOUND");

        // OrderClosed 兜底：支付单仍待支付时由支付自行 tryClose
        String fb = parent();
        start(fb, "12.00");
        publishInTx(new OrderClosed(
                DomainEvent.newEventId(),
                fb + "-1",
                Instant.now(),
                fb,
                BUYER,
                1L,
                "OPS_CLOSE",
                false,
                List.of(),
                "self.vsmall.2c"));
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(payOrderStatus(fb)).isEqualTo("CLOSED"));
    }

    @Test
    @Order(6)
    void duplicatePaymentOnAnotherTxnIsRefunded() throws Exception {
        String p = parent();
        PaymentStartView first = start(p, "15.00");
        String pi1 = channelPaymentId(first.txnNo());
        // 换金额（交易改价重签令牌）：取消旧尝试、新建尝试
        PaymentStartView second = start(p, "16.00");
        assertThat(second.txnNo()).isNotEqualTo(first.txnNo());
        assertThat(txnStatus(first.txnNo())).isEqualTo("CANCELED");
        webhook(paymentIntentEvent(
                "evt_" + uuid(), "payment_intent.succeeded", channelPaymentId(second.txnNo()), 1600, "ch_" + uuid()));
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(payOrderStatus(p)).isEqualTo("PAID"));
        // 旧尝试取消失败后也扣款成功（重复支付）：该笔自动全额退款 DUPLICATE_PAYMENT，只认一笔成功
        webhook(paymentIntentEvent("evt_" + uuid(), "payment_intent.succeeded", pi1, 1500, "ch_" + uuid()));
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(jdbc.sql(
                                        "SELECT status FROM refund_order WHERE biz_type = 'DUPLICATE_PAYMENT' AND biz_no = ?")
                                .param(first.txnNo())
                                .query(String.class)
                                .optional())
                        .contains("SUCCEEDED"));
        assertThat(events.of(PaySucceeded.class, p))
                .singleElement()
                .satisfies(e -> assertThat(e.txnNo()).isEqualTo(second.txnNo()));

        // 改价后旧尝试（金额与当前应付不一致）先扣款成功：不认作货款，按重复支付全额退款，支付单保持待支付
        String p3 = parent();
        PaymentStartView old = start(p3, "15.00");
        start(p3, "16.00");
        webhook(paymentIntentEvent(
                "evt_" + uuid(), "payment_intent.succeeded", channelPaymentId(old.txnNo()), 1500, "ch_" + uuid()));
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(jdbc.sql(
                                        "SELECT status FROM refund_order WHERE biz_type = 'DUPLICATE_PAYMENT' AND biz_no = ?")
                                .param(old.txnNo())
                                .query(String.class)
                                .optional())
                        .contains("SUCCEEDED"));
        assertThat(payOrderStatus(p3)).isEqualTo("WAIT_PAY");
        assertThat(events.of(PaySucceeded.class, p3)).isEmpty();

        // 渠道事件监听器不开外层事务（NOT_SUPPORTED），事件发布登记仍按时标记完成
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(count(
                                "SELECT COUNT(*) FROM EVENT_PUBLICATION WHERE event_type LIKE '%ChannelPaymentEvent'"
                                        + " AND completion_date IS NULL"))
                        .isZero());
        assertThat(count("SELECT COUNT(*) FROM EVENT_PUBLICATION WHERE event_type LIKE '%ChannelPaymentEvent'"))
                .isPositive();
    }

    // ---------------------------------------------------------------- 令牌、风控、退款

    @Test
    @Order(7)
    void tokensRiskAndRefunds() throws Exception {
        resetFailureCounters();
        String p = parent();
        PayableToken good = token(p, "20.00", Instant.now().plus(Duration.ofMinutes(15)));
        PayableToken tampered = new PayableToken(
                good.parentOrderNo(),
                good.payerType(),
                good.payerId(),
                Money.usd("1.00"),
                good.bizType(),
                good.payDeadline(),
                good.issuedAt(),
                good.signature());
        assertThatThrownBy(() -> payments.startPayment(startCmd(tampered)))
                .extracting(e -> ((BizException) e).code())
                .isEqualTo("PAY_TOKEN_INVALID");
        PayableToken expired = token(p, "20.00", Instant.now().minusSeconds(1));
        assertThatThrownBy(() -> payments.startPayment(startCmd(expired)))
                .extracting(e -> ((BizException) e).code())
                .isEqualTo("PAY_DEADLINE_EXCEEDED");

        PaymentStartView s = payments.startPayment(startCmd(good));
        PaymentMethodPreviewView pv = prepare(s, "ctoken_123");
        // 不是本人的支付单
        assertThatThrownBy(() -> payments.preparePaymentMethod(new PaymentApi.PreparePaymentMethodCommand(
                        BUYER + 1, s.payNo(), s.txnNo(), "ctoken_123", null, "203.0.113.1", "sess")))
                .extracting(e -> ((BizException) e).code())
                .isEqualTo("PAY_ORDER_NOT_FOUND");
        // riskTicket 身份不一致 / 篡改
        assertThatThrownBy(() -> confirm(s, "0".repeat(64), "ALLOW", "ctoken_123"))
                .extracting(e -> ((BizException) e).code())
                .isEqualTo("PAY_RISK_REJECTED");
        RiskTicket forged = new RiskTicket(
                p, s.txnNo(), pv.paymentIdentity(), "ALLOW", null, Instant.now().plusSeconds(300), "v1.forged");
        assertThatThrownBy(() -> payments.confirmPayment(new PaymentApi.ConfirmPaymentCommand(
                        BUYER, s.payNo(), s.txnNo(), "ctoken_123", forged, "203.0.113.1", "sess")))
                .extracting(e -> ((BizException) e).code())
                .isEqualTo("PAY_TOKEN_INVALID");
        // CHALLENGE：不扣款，要求人机验证
        assertThatThrownBy(() -> confirm(s, pv.paymentIdentity(), "CHALLENGE", "ctoken_123"))
                .extracting(e -> ((BizException) e).code())
                .isEqualTo("PAY_CAPTCHA_REQUIRED");
        // BLOCK：尝试 FAILED(RISK_BLOCKED)，通用提示；下次发起不复用被拦截的尝试
        PaymentConfirmView blocked = confirm(s, pv.paymentIdentity(), "BLOCK", "ctoken_123");
        assertThat(blocked.status()).isEqualTo(TxnStatus.FAILED);
        assertThat(blocked.failReason()).isEqualTo(FailReason.RISK_BLOCKED);
        assertThat(blocked.message()).doesNotContainIgnoringCase("risk");
        assertThat(events.of(PayFailed.class, p))
                .extracting(PayFailed::failReason)
                .contains("RISK_BLOCKED");
        PaymentStartView renewed = payments.startPayment(startCmd(good));
        assertThat(renewed.txnNo()).isNotEqualTo(s.txnNo());

        // 付款失败计数：同一账号 / 会话 / IP 1 小时内失败 5 次后要求人机验证（不 inspect）；带令牌放行（校验在用户模块，变更 #65）
        for (int i = 0; i < 5; i++) {
            redis.opsForValue()
                    .increment("pay:fail:USER:"
                            + com.yuanyuan.common.crypto.Hashes.sha256Hex(String.valueOf(BUYER))
                                    .substring(0, 32));
        }
        assertThat(prepare(renewed, "ctoken_123").captchaRequired()).isTrue();
        assertThat(payments.preparePaymentMethod(new PaymentApi.PreparePaymentMethodCommand(
                                BUYER,
                                renewed.payNo(),
                                renewed.txnNo(),
                                "ctoken_123",
                                "captcha-token",
                                "203.0.113.1",
                                "sess-" + BUYER))
                        .captchaRequired())
                .isFalse();
        resetFailureCounters();

        // 退款：幂等键 (bizType, bizNo)；超过可退余额拒绝；stripe-mock 同步返回 succeeded
        PaymentApi.RefundView r1 = payments.refund(new PaymentApi.RefundRequestCommand(
                RefundBizType.AFTERSALE, "AS-" + uuid(), paidPayNo, null, Money.usd("10.00"), "return"));
        assertThat(r1.status()).isEqualTo(RefundStatus.SUCCEEDED);
        assertThat(r1.txnNo()).isEqualTo(paidTxnNo);
        assertThat(payments.refund(new PaymentApi.RefundRequestCommand(
                                RefundBizType.AFTERSALE, r1.bizNo(), paidPayNo, null, Money.usd("10.00"), "return"))
                        .refundNo())
                .isEqualTo(r1.refundNo());
        assertThat(payments.queryRefund(r1.refundNo()).attemptCount()).isEqualTo(1);
        assertThatThrownBy(() -> payments.refund(new PaymentApi.RefundRequestCommand(
                        RefundBizType.AFTERSALE, "AS-" + uuid(), paidPayNo, null, Money.usd("100.00"), "too much")))
                .extracting(e -> ((BizException) e).code())
                .isEqualTo("PAY_REFUND_EXCEEDED");
        assertThat(payments.queryByParentOrder(paidParent).refundedAmount()).isEqualTo(Money.usd("10.00"));
        assertThatThrownBy(() -> payments.queryRefund("RF-none"))
                .extracting(e -> ((BizException) e).code())
                .isEqualTo("PAY_REFUND_NOT_FOUND");
        // 退款 webhook 晚到：已成功的尝试不再处理
        String refundId = jdbc.sql("SELECT channel_refund_id FROM refund_order WHERE refund_no = ?")
                .param(r1.refundNo())
                .query(String.class)
                .single();
        assertThat(refundId).startsWith("re_");
        String revt = "evt_" + uuid();
        HttpResponse<String> late = webhook("{\"id\":\"" + revt + "\",\"type\":\"refund.updated\",\"created\":"
                + Instant.now().getEpochSecond()
                + ",\"data\":{\"object\":{\"id\":\"" + refundId + "\",\"object\":\"refund\",\"status\":\"succeeded\","
                + "\"amount\":1000,\"currency\":\"usd\",\"payment_intent\":\"" + channelPaymentId(paidTxnNo) + "\"}}}");
        assertThat(late.statusCode()).as(late.body()).isEqualTo(200);
        // 异步监听在 CI 上可能排在大量搜索索引重试之后（未起 OpenSearch），放宽等待
        await().atMost(Duration.ofSeconds(60))
                .untilAsserted(() -> assertThat(jdbc.sql("SELECT process_status FROM channel_event WHERE event_id = ?")
                                .param(revt)
                                .query(String.class)
                                .optional()
                                .orElse(null))
                        .isEqualTo("DONE"));
        assertThat(events.of(RefundSucceeded.class, paidParent)).hasSize(1);
    }

    // ---------------------------------------------------------------- 兜底任务

    @Test
    @Order(8)
    void compensationJobs() throws Exception {
        // 事件先于本地记录渠道单号：FAILED，重试仍找不到则累加重试次数
        String unknown = "evt_" + uuid();
        webhook(paymentIntentEvent(unknown, "payment_intent.succeeded", "pi_unknown_" + uuid(), 100, "ch_u"));
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(jdbc.sql("SELECT process_status FROM channel_event WHERE event_id = ?")
                                .param(unknown)
                                .query(String.class)
                                .optional()
                                .orElse(null))
                        .isEqualTo("FAILED"));
        assertThat(compensation.retryEvents()).isPositive();
        assertThat(jdbc.sql("SELECT retry_count FROM channel_event WHERE event_id = ?")
                        .param(unknown)
                        .query(Integer.class)
                        .single())
                .isGreaterThanOrEqualTo(2);

        // 处理中的尝试：兜底查询（stripe-mock 返回失败样例 → FAILED）
        String p = parent();
        PaymentStartView s = start(p, "18.00");
        jdbc.sql("UPDATE pay_transaction SET status = 'PROCESSING' WHERE txn_no = ?")
                .param(s.txnNo())
                .update();
        assertThat(compensation.queryStaleTxns(
                        java.time.LocalDateTime.now(java.time.ZoneOffset.UTC).plusMinutes(1)))
                .isPositive();
        assertThat(txnStatus(s.txnNo())).isNotEqualTo("PROCESSING");

        // 补拉：stripe-mock 的事件样例不是支付事件，不产生新处理
        assertThat(compensation.backfill(Duration.ofHours(2))).isZero();
        // 退款兜底：没有遗留
        assertThat(compensation.queryStaleRefunds(
                        java.time.LocalDateTime.now(java.time.ZoneOffset.UTC).minusMinutes(1),
                        java.time.LocalDateTime.now(java.time.ZoneOffset.UTC).minusMinutes(10)))
                .isZero();
    }

    /** 换卡重付复用同一条尝试：上一张卡的失败事件在新一次提交途中才到，不能盖掉这次的结果（变更 iteration-5 #1021）。 */
    @Test
    @Order(10)
    void lateFailureEventOfThePreviousCardDoesNotMaskTheCurrentConfirmation() throws Exception {
        resetFailureCounters();
        channel.reset();
        try {
            String p = parent();
            PaymentStartView s = start(p, "36.00");
            String pi = channelPaymentId(s.txnNo());

            channel.confirm = late(s.txnNo(), pi, ChannelStatus.REQUIRES_PAYMENT_METHOD, "EXPIRED_CARD");
            PaymentConfirmView declined =
                    confirm(s, prepare(s, "ctoken_late1").paymentIdentity(), "ALLOW", "ctoken_late1");
            assertThat(declined.status()).isEqualTo(TxnStatus.FAILED);
            assertThat(declined.failReason()).isEqualTo(FailReason.EXPIRED_CARD);

            // 再换一张要 3DS 的卡：迟到的失败事件不能让这次验证显示为付款失败
            channel.confirm = late(s.txnNo(), pi, ChannelStatus.REQUIRES_ACTION, null);
            PaymentConfirmView action =
                    confirm(s, prepare(s, "ctoken_late2").paymentIdentity(), "ALLOW", "ctoken_late2");
            assertThat(action.status()).isEqualTo(TxnStatus.PROCESSING);
            assertThat(action.failReason()).isNull();
            assertThat(txnStatus(s.txnNo())).isEqualTo("PROCESSING");
        } finally {
            channel.reset();
        }
    }

    /** 确认请求返回前，先送达一条上一张卡的失败事件（INSUFFICIENT_FUNDS）并等它处理完。 */
    private java.util.function.Function<ChannelPaymentApi.ChannelConfirmCommand, ChannelPaymentApi.ChannelPaymentResult>
            late(String txnNo, String pi, ChannelStatus status, String reason) {
        return cmd -> {
            try {
                webhook(failedEvent("evt_" + uuid(), pi, 3600));
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
            await().atMost(Duration.ofSeconds(20))
                    .untilAsserted(() -> assertThat(txnStatus(txnNo)).isEqualTo("FAILED"));
            return new ChannelPaymentApi.ChannelPaymentResult(
                    pi,
                    status,
                    null,
                    reason == null ? null : "expired_card",
                    reason == null ? null : com.yuanyuan.channel.payment.api.FailReason.valueOf(reason));
        };
    }

    // ---------------------------------------------------------------- review 跟进 B：放弃的 3DS（变更 iteration-4 #180、#181）

    @Test
    @Order(9)
    void abandonedThreeDsIsCanceledAfterTheDeadlineWindowSoTheOrderCanClose() throws Exception {
        resetFailureCounters();
        channel.reset();
        try {
            // A：确认已提交、requires_action 事件已到（本地 PROCESSING），买家关掉 3DS 页面；渠道一直停在 requires_action
            String a = parent();
            PaymentStartView sa = start(a, "21.00");
            String piA = channelPaymentId(sa.txnNo());
            submitted(sa.txnNo(), "PROCESSING", Duration.ofMinutes(1));
            channel.queries.put(piA, query(piA, ChannelStatus.REQUIRES_ACTION, null));
            // 兜底查询发现停在 3DS：发 PaymentActionRequired 通知买家（变更 iteration-5 #323），不算失败
            compensation.queryStaleTxns(utcAgo(Duration.ofSeconds(-1)));
            assertThat(events.of(com.yuanyuan.events.payment.PaymentActionRequired.class, a))
                    .isNotEmpty()
                    .allSatisfy(e -> assertThat(e.txnNo()).isEqualTo(sa.txnNo()));
            assertThat(events.of(PayFailed.class, a)).isEmpty();
            // 截止前（买家可能仍在完成 3DS）：不取消，PAYING
            assertThat(payments.tryClose(a, "PAY_TIMEOUT")).isEqualTo(CloseOutcome.PAYING);
            assertThat(channel.canceled).doesNotContain(piA);
            // 截止已过但仍在交易两次顺延的窗口内（< 10 分钟）：仍 PAYING
            expireAgo(a, Duration.ofMinutes(5));
            assertThat(payments.tryClose(a, "PAY_TIMEOUT")).isEqualTo(CloseOutcome.PAYING);
            // 两次顺延后（截止 + 10 分钟）：调渠道取消，取消成功按关单处理
            expireAgo(a, Duration.ofMinutes(11));
            assertThat(payments.tryClose(a, "PAY_TIMEOUT")).isEqualTo(CloseOutcome.CLOSABLE);
            assertThat(channel.canceled).contains(piA);
            assertThat(txnStatus(sa.txnNo())).isEqualTo("CANCELED");
            assertThat(payOrderStatus(a)).isEqualTo("CLOSED");

            // B：requires_action 事件未到（本地仍 CREATED、已提交确认）：查询推进到 PROCESSING，同样到期后取消
            String b = parent();
            PaymentStartView sb = start(b, "22.00");
            String piB = channelPaymentId(sb.txnNo());
            submitted(sb.txnNo(), "CREATED", Duration.ofMinutes(1));
            channel.queries.put(piB, query(piB, ChannelStatus.REQUIRES_ACTION, null));
            assertThat(payments.tryClose(b, "PAY_TIMEOUT")).isEqualTo(CloseOutcome.PAYING);
            assertThat(txnStatus(sb.txnNo())).isEqualTo("PROCESSING");
            expireAgo(b, Duration.ofMinutes(11));
            assertThat(payments.tryClose(b, "PAY_TIMEOUT")).isEqualTo(CloseOutcome.CLOSABLE);
            assertThat(txnStatus(sb.txnNo())).isEqualTo("CANCELED");

            // C：本地 PROCESSING、渠道已回到 requires_payment_method（失败事件丢失）：没有进行中的买家动作，立即取消
            String c = parent();
            PaymentStartView sc = start(c, "23.00");
            String piC = channelPaymentId(sc.txnNo());
            submitted(sc.txnNo(), "PROCESSING", Duration.ofMinutes(1));
            channel.queries.put(piC, query(piC, ChannelStatus.REQUIRES_PAYMENT_METHOD, null));
            assertThat(payments.tryClose(c, "PAY_TIMEOUT")).isEqualTo(CloseOutcome.CLOSABLE);
            assertThat(txnStatus(sc.txnNo())).isEqualTo("CANCELED");

            // D：渠道真正处理中（processing）：不取消，等渠道结果
            String d = parent();
            PaymentStartView sd = start(d, "24.00");
            String piD = channelPaymentId(sd.txnNo());
            submitted(sd.txnNo(), "PROCESSING", Duration.ofMinutes(1));
            channel.queries.put(piD, query(piD, ChannelStatus.PROCESSING, null));
            expireAgo(d, Duration.ofMinutes(30));
            assertThat(payments.tryClose(d, "PAY_TIMEOUT")).isEqualTo(CloseOutcome.PAYING);
            assertThat(channel.canceled).doesNotContain(piD);

            // E：取消与到账竞态——取消时 3DS 恰好完成（渠道报状态不允许）：按已支付推进，PaySucceeded 只发一次，返回 PAYING
            String e = parent();
            PaymentStartView se = start(e, "25.00");
            String piE = channelPaymentId(se.txnNo());
            submitted(se.txnNo(), "PROCESSING", Duration.ofMinutes(1));
            channel.queries.put(piE, query(piE, ChannelStatus.REQUIRES_ACTION, null));
            channel.cancels.put(
                    piE,
                    ChannelPaymentOverrides.failWith(
                            new BizException(ChannelPaymentError.CHANNEL_PAYMENT_STATE),
                            () -> channel.queries.put(piE, query(piE, ChannelStatus.SUCCEEDED, Money.usd("25.00")))));
            expireAgo(e, Duration.ofMinutes(11));
            assertThat(payments.tryClose(e, "PAY_TIMEOUT")).isEqualTo(CloseOutcome.PAYING);
            assertThat(payOrderStatus(e)).isEqualTo("PAID");
            assertThat(txnStatus(se.txnNo())).isEqualTo("SUCCEEDED");
            assertThat(events.of(PaySucceeded.class, e)).singleElement();
            assertThat(payments.tryClose(e, "PAY_TIMEOUT")).isEqualTo(CloseOutcome.PAYING);
            assertThat(events.of(PaySucceeded.class, e)).hasSize(1);
        } finally {
            channel.reset();
        }
    }

    @Test
    @Order(10)
    void staleInProgressAttemptIsReplacedSoTheBuyerCanPayWithAnotherCard() throws Exception {
        resetFailureCounters();
        channel.reset();
        try {
            // 渠道回到 requires_payment_method（上次确认失败但事件丢失）：取消旧尝试、新建尝试，不再一直 PAY_IN_PROGRESS
            String a = parent();
            PaymentStartView first = start(a, "31.00");
            String pi1 = channelPaymentId(first.txnNo());
            submitted(first.txnNo(), "PROCESSING", Duration.ofMinutes(1));
            channel.queries.put(pi1, query(pi1, ChannelStatus.REQUIRES_PAYMENT_METHOD, null));
            PaymentStartView second = start(a, "31.00");
            assertThat(second.txnNo()).isNotEqualTo(first.txnNo());
            assertThat(txnStatus(first.txnNo())).isEqualTo("CANCELED");
            assertThat(channel.canceled).contains(pi1);

            // 刚提交确认（请求可能仍在途，渠道暂时还是 requires_payment_method）：不取消，PAY_IN_PROGRESS
            String f = parent();
            PaymentStartView sf = start(f, "30.50");
            String piF = channelPaymentId(sf.txnNo());
            submitted(sf.txnNo(), "PROCESSING", Duration.ofSeconds(5));
            channel.queries.put(piF, query(piF, ChannelStatus.REQUIRES_PAYMENT_METHOD, null));
            assertThatThrownBy(() -> start(f, "30.50"))
                    .extracting(x -> ((BizException) x).code())
                    .isEqualTo("PAY_IN_PROGRESS");
            assertThat(channel.canceled).doesNotContain(piF);

            // requires_action 且刚提交确认（买家可能正在另一个窗口做 3DS）：不打断，PAY_IN_PROGRESS
            String b = parent();
            PaymentStartView sb = start(b, "32.00");
            String piB = channelPaymentId(sb.txnNo());
            submitted(sb.txnNo(), "PROCESSING", Duration.ofMinutes(1));
            channel.queries.put(piB, query(piB, ChannelStatus.REQUIRES_ACTION, null));
            assertThatThrownBy(() -> start(b, "32.00"))
                    .extracting(x -> ((BizException) x).code())
                    .isEqualTo("PAY_IN_PROGRESS");
            // 超过陈旧阈值（5 分钟）：取消后换卡重付
            submitted(sb.txnNo(), "PROCESSING", Duration.ofMinutes(6));
            PaymentStartView sb2 = start(b, "32.00");
            assertThat(sb2.txnNo()).isNotEqualTo(sb.txnNo());
            assertThat(txnStatus(sb.txnNo())).isEqualTo("CANCELED");

            // 取消时恰好已成功：按已支付推进，PAY_ALREADY_PAID，不新建尝试
            String c = parent();
            PaymentStartView sc = start(c, "33.00");
            String piC = channelPaymentId(sc.txnNo());
            submitted(sc.txnNo(), "PROCESSING", Duration.ofMinutes(6));
            channel.queries.put(piC, query(piC, ChannelStatus.REQUIRES_ACTION, null));
            channel.cancels.put(
                    piC,
                    ChannelPaymentOverrides.failWith(
                            new BizException(ChannelPaymentError.CHANNEL_PAYMENT_STATE),
                            () -> channel.queries.put(piC, query(piC, ChannelStatus.SUCCEEDED, Money.usd("33.00")))));
            assertThatThrownBy(() -> start(c, "33.00"))
                    .extracting(x -> ((BizException) x).code())
                    .isEqualTo("PAY_ALREADY_PAID");
            assertThat(txnCount(c)).isEqualTo(1);
            assertThat(payOrderStatus(c)).isEqualTo("PAID");
            assertThat(events.of(PaySucceeded.class, c)).singleElement();

            // 取消时渠道不可用：旧尝试仍处理中，PAY_IN_PROGRESS（不新建，避免两笔都扣款）
            String d = parent();
            PaymentStartView sd = start(d, "34.00");
            String piD = channelPaymentId(sd.txnNo());
            submitted(sd.txnNo(), "PROCESSING", Duration.ofMinutes(6));
            channel.queries.put(piD, query(piD, ChannelStatus.REQUIRES_ACTION, null));
            channel.cancels.put(
                    piD,
                    ChannelPaymentOverrides.failWith(
                            new BizException(ChannelPaymentError.CHANNEL_PAYMENT_UNAVAILABLE), null));
            assertThatThrownBy(() -> start(d, "34.00"))
                    .extracting(x -> ((BizException) x).code())
                    .isEqualTo("PAY_IN_PROGRESS");
            assertThat(txnCount(d)).isEqualTo(1);
        } finally {
            channel.reset();
        }
    }

    // ---------------------------------------------------------------- review 跟进 B：退款渠道调用不在调用方事务内（变更 iteration-4 #182）

    @Test
    @Order(11)
    void refundCalledInsideACallerTransactionHitsTheChannelOnlyAfterCommit() throws Exception {
        channel.reset();
        try {
            // 调用方事务内发起：退款单在独立事务登记，渠道请求推迟到调用方提交后（事务内返回处理中）
            String bizNo = "AS-TX-" + uuid();
            PaymentApi.RefundView inTx = tx.execute(st -> {
                PaymentApi.RefundView v = payments.refund(new PaymentApi.RefundRequestCommand(
                        RefundBizType.AFTERSALE, bizNo, paidPayNo, null, Money.usd("1.00"), "return"));
                assertThat(channel.refundCalls).isEmpty();
                return v;
            });
            assertThat(inTx.status()).isEqualTo(RefundStatus.PROCESSING);
            assertThat(channel.refundCalls).singleElement().satisfies(c -> {
                assertThat(c.refundNo()).isEqualTo(inTx.refundNo());
                assertThat(c.inTransaction()).isFalse();
            });
            assertThat(payments.queryRefund(inTx.refundNo()).status()).isEqualTo(RefundStatus.SUCCEEDED);

            // 人工重试（售后“退款失败重试”在自己的事务内转调）：同样提交后才调渠道
            channel.refund = c -> new com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelRefundResult(
                    "re_fail_" + uuid(),
                    com.yuanyuan.channel.payment.api.RefundChannelStatus.FAILED,
                    Money.usd("1.00"),
                    "insufficient_funds");
            PaymentApi.RefundView failed = payments.refund(new PaymentApi.RefundRequestCommand(
                    RefundBizType.AFTERSALE, "AS-TX-" + uuid(), paidPayNo, null, Money.usd("1.00"), "return"));
            assertThat(failed.status()).isEqualTo(RefundStatus.FAILED);
            channel.refund = null;
            channel.refundCalls.clear();
            tx.executeWithoutResult(st -> {
                payments.retryRefund(failed.refundNo(), 7L);
                assertThat(channel.refundCalls).isEmpty();
            });
            assertThat(channel.refundCalls)
                    .singleElement()
                    .satisfies(c -> assertThat(c.inTransaction()).isFalse());
            assertThat(payments.queryRefund(failed.refundNo()).status()).isEqualTo(RefundStatus.SUCCEEDED);

            // 调用方回滚：退款单已独立提交，不立即调渠道；由兜底任务按同一尝试补发（调用方重试时按幂等键拿回同一张退款单）
            channel.refundCalls.clear();
            String rolledBack = "AS-TX-" + uuid();
            String refundNo = tx.execute(st -> {
                String no = payments.refund(new PaymentApi.RefundRequestCommand(
                                RefundBizType.AFTERSALE, rolledBack, paidPayNo, null, Money.usd("1.00"), "return"))
                        .refundNo();
                st.setRollbackOnly();
                return no;
            });
            assertThat(channel.refundCalls).isEmpty();
            assertThat(payments.queryRefund(refundNo).status()).isEqualTo(RefundStatus.PROCESSING);
            compensation.queryStaleRefunds(
                    java.time.LocalDateTime.now(java.time.ZoneOffset.UTC).plusMinutes(1),
                    java.time.LocalDateTime.now(java.time.ZoneOffset.UTC).minusMinutes(10));
            assertThat(payments.queryRefund(refundNo).status()).isEqualTo(RefundStatus.SUCCEEDED);
            assertThat(payments.refund(new PaymentApi.RefundRequestCommand(
                                    RefundBizType.AFTERSALE, rolledBack, paidPayNo, null, Money.usd("1.00"), "return"))
                            .refundNo())
                    .isEqualTo(refundNo);
        } finally {
            channel.reset();
        }
    }

    // ---------------------------------------------------------------- review 跟进 B：退款异常转人工（变更 iteration-4 #183–#185）

    @Test
    @Order(12)
    void refundExceptionsAreQueuedForManualHandlingInsteadOfFailingSilently() throws Exception {
        channel.reset();
        try {
            // 1. 渠道报已全额退款（charge_already_refunded）：不当作失败释放可退额度，退款单保持处理中，转人工
            channel.refund = c -> {
                throw new BizException(
                        com.yuanyuan.channel.payment.api.ChannelPaymentError.CHANNEL_PAYMENT_ALREADY_REFUNDED);
            };
            BigDecimal refundingBefore = refunding(paidTxnNo);
            PaymentApi.RefundView already = payments.refund(new PaymentApi.RefundRequestCommand(
                    RefundBizType.AFTERSALE, "AS-EX-" + uuid(), paidPayNo, null, Money.usd("2.00"), "return"));
            assertThat(already.status()).isEqualTo(RefundStatus.PROCESSING);
            assertThat(refunding(paidTxnNo)).isEqualByComparingTo(refundingBefore.add(new BigDecimal("2.00")));
            JsonNode open = exceptionOf(already.refundNo(), "OPEN");
            assertThat(open.get("type").asString()).isEqualTo("CHANNEL_ALREADY_REFUNDED");
            assertThat(open.get("refundStatus").asString()).isEqualTo("PROCESSING");
            assertThat(open.get("amount").get("amount").asString()).isEqualTo("2.00");
            assertThat(texts(open.get("allowedActions"))).containsExactlyInAnyOrder("MARK_SUCCEEDED", "MARK_FAILED");
            // 已转人工：兜底任务不再自动重发
            int calls = channel.refundCalls.size();
            compensation.queryStaleRefunds(utcAgo(Duration.ofMinutes(-1)), utcAgo(Duration.ofMinutes(10)));
            assertThat(channel.refundCalls).hasSize(calls);
            // 不允许的动作 400；备注必填 400
            String id = open.get("id").asString();
            assertThat(resolve(id, "RESUBMIT", "check").statusCode()).isEqualTo(400);
            assertThat(resolve(id, "MARK_FAILED", " ").statusCode()).isEqualTo(400);
            // 渠道后台核对：这笔并未退到买家 → 标记失败：释放预留、退款单 FAILED，待办关闭并审计
            HttpResponse<String> failed = resolve(id, "MARK_FAILED", "Stripe dashboard shows no refund");
            assertThat(failed.statusCode()).as(failed.body()).isEqualTo(200);
            assertThat(body(failed).get("status").asString()).isEqualTo("RESOLVED");
            assertThat(payments.queryRefund(already.refundNo()).status()).isEqualTo(RefundStatus.FAILED);
            assertThat(refunding(paidTxnNo)).isEqualByComparingTo(refundingBefore);
            assertThat(resolve(id, "MARK_FAILED", "again").statusCode()).isEqualTo(409);
            JsonNode audits =
                    body(send("GET", "/api/admin/v1/system/audit-logs?action=payment:refund-exception:resolve", null));
            assertThat(audits.get("total").asLong()).isGreaterThanOrEqualTo(2);
            // 售后随后重试（新尝试），渠道仍报已全额退款：已处理的待办重新打开并指向新尝试，兜底任务仍不重发
            String oldAttempt = open.get("attemptNo").asString();
            payments.retryRefund(already.refundNo(), 9L);
            JsonNode reopened = exceptionOf(already.refundNo(), "OPEN");
            assertThat(reopened.get("id").asString()).isEqualTo(id);
            assertThat(reopened.get("attemptNo").asString()).isNotEqualTo(oldAttempt);
            int callsAfterRetry = channel.refundCalls.size();
            compensation.queryStaleRefunds(utcAgo(Duration.ofMinutes(-1)), utcAgo(Duration.ofMinutes(10)));
            assertThat(channel.refundCalls).hasSize(callsAfterRetry);

            // 2. 渠道持续不可用：指数退避重发，超过上限转人工；人工按原尝试号重发后成功，待办关闭
            channel.refund = c -> {
                throw new BizException(
                        com.yuanyuan.channel.payment.api.ChannelPaymentError.CHANNEL_PAYMENT_UNAVAILABLE);
            };
            PaymentApi.RefundView flaky = payments.refund(new PaymentApi.RefundRequestCommand(
                    RefundBizType.AFTERSALE, "AS-EX-" + uuid(), paidPayNo, null, Money.usd("3.00"), "return"));
            assertThat(flaky.status()).isEqualTo(RefundStatus.PROCESSING);
            assertThat(jdbc.sql("SELECT retry_count FROM refund_attempt WHERE refund_no = ?")
                            .param(flaky.refundNo())
                            .query(Integer.class)
                            .single())
                    .isEqualTo(1);
            // 未到下次重发时间：兜底任务不取
            calls = channel.refundCalls.size();
            compensation.queryStaleRefunds(utcAgo(Duration.ofMinutes(-1)), utcAgo(Duration.ofMinutes(10)));
            assertThat(channel.refundCalls).hasSize(calls);
            // 已重发到上限（模拟 10 次退避之后）：下一次失败转人工，不再安排重发
            jdbc.sql("UPDATE refund_attempt SET retry_count = 10, next_retry_at = ? WHERE refund_no = ?")
                    .params(utcAgo(Duration.ofMinutes(1)), flaky.refundNo())
                    .update();
            compensation.queryStaleRefunds(utcAgo(Duration.ofMinutes(-1)), utcAgo(Duration.ofMinutes(10)));
            assertThat(channel.refundCalls).hasSize(calls + 1);
            JsonNode exhausted = exceptionOf(flaky.refundNo(), "OPEN");
            assertThat(exhausted.get("type").asString()).isEqualTo("RETRY_EXHAUSTED");
            assertThat(exhausted.get("failCode").asString()).isEqualTo("CHANNEL_PAYMENT_UNAVAILABLE");
            assertThat(payments.queryRefund(flaky.refundNo()).status()).isEqualTo(RefundStatus.PROCESSING);
            // 尝试建立超过 23 小时（渠道幂等键 24 小时有效，review 2026-12-21 S3）：列表不给重新提交并标出，重新提交 409、不调渠道
            channel.refund = null;
            jdbc.sql("UPDATE refund_attempt SET created_at = ? WHERE refund_no = ?")
                    .params(utcAgo(Duration.ofHours(24)), flaky.refundNo())
                    .update();
            JsonNode expired = exceptionOf(flaky.refundNo(), "OPEN");
            assertThat(expired.get("resubmitWindowExpired").asBoolean()).isTrue();
            assertThat(texts(expired.get("allowedActions"))).containsExactlyInAnyOrder("MARK_SUCCEEDED", "MARK_FAILED");
            int callsBeforeResubmit = channel.refundCalls.size();
            HttpResponse<String> tooLate = resolve(expired.get("id").asString(), "RESUBMIT", "too late");
            assertThat(tooLate.statusCode()).as(tooLate.body()).isEqualTo(409);
            assertThat(body(tooLate).get("code").asString()).isEqualTo("PAY_REFUND_RESUBMIT_WINDOW_EXPIRED");
            assertThat(channel.refundCalls).hasSize(callsBeforeResubmit);
            assertThat(exceptionOf(flaky.refundNo(), "OPEN").get("id").asString())
                    .isEqualTo(expired.get("id").asString());
            // 22 小时：仍可按原尝试号重新提交
            jdbc.sql("UPDATE refund_attempt SET created_at = ? WHERE refund_no = ?")
                    .params(utcAgo(Duration.ofHours(22)), flaky.refundNo())
                    .update();
            assertThat(exceptionOf(flaky.refundNo(), "OPEN")
                            .get("resubmitWindowExpired")
                            .asBoolean())
                    .isFalse();
            HttpResponse<String> resubmitted =
                    resolve(exhausted.get("id").asString(), "RESUBMIT", "Stripe recovered, resubmit");
            assertThat(resubmitted.statusCode()).as(resubmitted.body()).isEqualTo(200);
            assertThat(payments.queryRefund(flaky.refundNo()).status()).isEqualTo(RefundStatus.SUCCEEDED);
            assertThat(body(resubmitted).get("resolution").asString()).isEqualTo("RESUBMIT");

            // 3. 退款成功后渠道又报失败（refund.updated → failed）：不自动冲回，登记待办（只允许“已知悉”），重放只登记一次
            String rf = flaky.refundNo();
            // stripe-mock 每次返回同一个退款号：换成唯一值，让 webhook 只命中这一笔
            String reId = "re_" + uuid();
            jdbc.sql("UPDATE refund_order SET channel_refund_id = ? WHERE refund_no = ?")
                    .params(reId, rf)
                    .update();
            jdbc.sql("UPDATE refund_attempt SET channel_refund_id = ? WHERE refund_no = ?")
                    .params(reId, rf)
                    .update();
            String payload = "{\"id\":\"evt_" + uuid() + "\",\"type\":\"refund.updated\",\"created\":"
                    + Instant.now().getEpochSecond() + ",\"data\":{\"object\":{\"id\":\"" + reId
                    + "\",\"object\":\"refund\",\"status\":\"failed\",\"failure_reason\":\"expired_or_canceled_card\","
                    + "\"amount\":300,\"currency\":\"usd\",\"payment_intent\":\"" + channelPaymentId(paidTxnNo)
                    + "\"}}}";
            assertThat(webhook(payload).statusCode()).isEqualTo(200);
            await().atMost(Duration.ofSeconds(60))
                    .untilAsserted(
                            () -> assertThat(count("SELECT COUNT(*) FROM pay_refund_exception WHERE refund_no = '" + rf
                                            + "' AND type = 'FAILED_AFTER_SUCCEEDED'"))
                                    .isEqualTo(1));
            String replay = payload.replaceFirst("evt_[0-9a-f]+", "evt_" + uuid());
            webhook(replay);
            Thread.sleep(1000);
            assertThat(count("SELECT COUNT(*) FROM pay_refund_exception WHERE refund_no = '" + rf + "'"))
                    .isEqualTo(2); // RETRY_EXHAUSTED（已处理）+ FAILED_AFTER_SUCCEEDED
            assertThat(payments.queryRefund(rf).status()).isEqualTo(RefundStatus.SUCCEEDED);
            JsonNode reversed = exceptionOf(rf, "OPEN");
            assertThat(reversed.get("type").asString()).isEqualTo("FAILED_AFTER_SUCCEEDED");
            assertThat(texts(reversed.get("allowedActions"))).containsExactly("ACKNOWLEDGE");
            HttpResponse<String> ack =
                    resolve(reversed.get("id").asString(), "ACKNOWLEDGE", "finance will re-issue offline");
            assertThat(ack.statusCode()).as(ack.body()).isEqualTo(200);
            assertThat(body(ack).get("status").asString()).isEqualTo("RESOLVED");
        } finally {
            channel.reset();
        }
    }

    // ---------------------------------------------------------------- 切片 P（变更 iteration-4 #360–#366）

    @Autowired
    com.yuanyuan.payment.api.PaymentOpsAdminApi ops;

    @Autowired
    com.yuanyuan.payment.api.ReconcileAdminApi reconcile;

    @Autowired
    com.yuanyuan.payment.api.SavedMethodApi savedMethods;

    /** A17：渠道永久失败的退款转线下（支票），后台登记后另一人复核 → OFFLINE_DONE、银行出款流水与账本、RefundSucceeded(OFFLINE)。 */
    @Test
    @Order(13)
    void offlineRefundNeedsASecondReviewerAndPostsToTheBank() throws Exception {
        channel.reset();
        try {
            channel.refund = c -> new com.yuanyuan.channel.payment.api.ChannelPaymentApi.ChannelRefundResult(
                    "re_" + uuid(),
                    com.yuanyuan.channel.payment.api.RefundChannelStatus.FAILED,
                    Money.usd("4.00"),
                    "expired_or_canceled_card");
            BigDecimal refundedBefore = jdbc.sql("SELECT refunded_amount FROM pay_transaction WHERE txn_no = ?")
                    .param(paidTxnNo)
                    .query(BigDecimal.class)
                    .single();
            PaymentApi.RefundView failed = payments.refund(new PaymentApi.RefundRequestCommand(
                    RefundBizType.AFTERSALE, "AS-OFF-" + uuid(), paidPayNo, null, Money.usd("4.00"), "return"));
            assertThat(failed.status()).isEqualTo(RefundStatus.FAILED);
            String no = failed.refundNo();

            // 后台查询：退款单与渠道尝试（永久失败），可执行重试或线下登记
            JsonNode detail = body(send("GET", "/api/admin/v1/payment/refunds/" + no, null));
            assertThat(detail.get("attempts").get(0).get("permanentFailure").asBoolean())
                    .isTrue();
            assertThat(texts(detail.get("allowedActions"))).containsExactly("RETRY", "OFFLINE_REQUEST");
            JsonNode list = body(send("GET", "/api/admin/v1/payment/refunds?status=FAILED&keyword=" + no, null));
            assertThat(list.get("total").asLong()).isEqualTo(1);
            JsonNode order = body(send("GET", "/api/admin/v1/payment/orders/" + paidPayNo, null));
            assertThat(order.get("transactions").get(0).get("txnNo").asString()).isEqualTo(paidTxnNo);
            assertThat(body(send("GET", "/api/admin/v1/payment/orders?keyword=" + paidTxnNo, null))
                            .get("total")
                            .asLong())
                    .isEqualTo(1);

            // 登记：渠道非法 400；登记后 OFFLINE_PENDING，可退余额重新预留
            assertThat(send(
                                    "POST",
                                    "/api/admin/v1/payment/refunds/" + no + "/offline",
                                    "{\"channel\":\"CASH\",\"offlineRef\":\"1\"}")
                            .statusCode())
                    .isEqualTo(400);
            HttpResponse<String> requested = send(
                    "POST",
                    "/api/admin/v1/payment/refunds/" + no + "/offline",
                    "{\"channel\":\"CHECK\",\"offlineRef\":\"100234\",\"remark\":\"card closed\"}");
            assertThat(requested.statusCode()).as(requested.body()).isEqualTo(200);
            assertThat(body(requested).get("refund").get("status").asString()).isEqualTo("OFFLINE_PENDING");
            assertThat(body(requested).get("offline").get("channel").asString()).isEqualTo("CHECK");
            // 登记人自己复核：403
            HttpResponse<String> self =
                    send("POST", "/api/admin/v1/payment/refunds/" + no + "/offline/review", "{\"approved\":true}");
            assertThat(self.statusCode()).as(self.body()).isEqualTo(403);
            assertThat(body(self).get("code").asString()).isEqualTo("PAY_REVIEW_REQUIRED");

            // 另一人复核通过
            var done = ops.reviewOfflineRefund(no, true, 99_999L);
            assertThat(done.refund().status()).isEqualTo("OFFLINE_DONE");
            assertThat(done.refund().method()).isEqualTo("OFFLINE");
            assertThat(payments.queryRefund(no).status()).isEqualTo(RefundStatus.OFFLINE_DONE);
            assertThat(jdbc.sql("SELECT refunded_amount FROM pay_transaction WHERE txn_no = ?")
                            .param(paidTxnNo)
                            .query(BigDecimal.class)
                            .single())
                    .isEqualByComparingTo(refundedBefore.add(new BigDecimal("4.00")));
            assertThat(events.of(RefundSucceeded.class, paidParent)).anySatisfy(e -> {
                assertThat(e.refundNo()).isEqualTo(no);
                assertThat(e.method()).isEqualTo("OFFLINE");
            });
            assertThat(count("SELECT COUNT(*) FROM pay_flow WHERE provider = 'offline' AND type = 'REFUND'"
                            + " AND channel_ref = '" + no + "'"))
                    .isEqualTo(1);
            await().atMost(Duration.ofSeconds(20))
                    .untilAsserted(() -> assertThat(ledger.journalsByBiz("REFUND", no))
                            .singleElement()
                            .satisfies(j -> assertThat(j.postings())
                                    .contains(new PostingView("PLATFORM_BANK", "C", Money.usd("4.00")))));
            JsonNode audits =
                    body(send("GET", "/api/admin/v1/system/audit-logs?action=payment:refund:offline-review", null));
            assertThat(audits.get("total").asLong()).isGreaterThanOrEqualTo(1);
        } finally {
            channel.reset();
        }
    }

    /** A18：渠道日对账——收款匹配并按渠道明细补写手续费、提现补写、渠道有我方无先待次日、调整项进待办、差异双人复核、重跑幂等。 */
    @Test
    @Order(14)
    void dailyReconciliationMatchesFlowsRecordsFeesAndPayoutsAndQueuesDiffs() throws Exception {
        channel.reset();
        try {
            // 新的一笔收款：渠道查询不给手续费（收款时不记 FEE），由对账补写
            String parent = parent();
            PaymentStartView s = start(parent, "50.00");
            String pi = channelPaymentId(s.txnNo());
            String charge = "ch_" + uuid();
            channel.queries.put(pi, query(pi, ChannelStatus.SUCCEEDED, Money.usd("50.00")));
            assertThat(webhook(paymentIntentEvent("evt_" + uuid(), "payment_intent.succeeded", pi, 5000, charge))
                            .statusCode())
                    .isEqualTo(200);
            await().atMost(Duration.ofSeconds(20))
                    .untilAsserted(() -> assertThat(payOrderStatus(parent)).isEqualTo("PAID"));
            assertThat(count("SELECT COUNT(*) FROM pay_flow WHERE type = 'FEE' AND channel_ref = '" + charge + "'"))
                    .isZero();

            java.time.LocalDate day =
                    java.time.LocalDate.now(java.time.ZoneOffset.UTC).minusDays(1);
            String payout = "po_" + uuid();
            String unknownRefund = "re_" + uuid();
            String adjustment = "txn_a_" + uuid();
            Instant at = day.atTime(12, 0).toInstant(java.time.ZoneOffset.UTC);
            channel.settlement = d -> new com.yuanyuan.channel.payment.api.ChannelPaymentApi.SettlementBatchView(
                    "stripe",
                    d,
                    List.of(
                            new com.yuanyuan.channel.payment.api.ChannelPaymentApi.SettlementLineView(
                                    charge,
                                    "txn_c_" + charge,
                                    "CHARGE",
                                    Money.usd("50.00"),
                                    Money.usd("1.75"),
                                    Money.usd("48.25"),
                                    at,
                                    "charge",
                                    pi),
                            new com.yuanyuan.channel.payment.api.ChannelPaymentApi.SettlementLineView(
                                    payout,
                                    "txn_p_" + payout,
                                    "PAYOUT",
                                    Money.usd("-200.00"),
                                    Money.zero(),
                                    Money.usd("-200.00"),
                                    at,
                                    "payout",
                                    null),
                            new com.yuanyuan.channel.payment.api.ChannelPaymentApi.SettlementLineView(
                                    unknownRefund,
                                    "txn_r_" + unknownRefund,
                                    "REFUND",
                                    Money.usd("-5.00"),
                                    Money.zero(),
                                    Money.usd("-5.00"),
                                    at,
                                    "refund",
                                    null),
                            new com.yuanyuan.channel.payment.api.ChannelPaymentApi.SettlementLineView(
                                    adjustment,
                                    adjustment,
                                    "ADJUSTMENT",
                                    Money.usd("-2.00"),
                                    Money.zero(),
                                    Money.usd("-2.00"),
                                    at,
                                    "fee",
                                    null)));

            HttpResponse<String> run = send(
                    "POST",
                    "/api/admin/v1/payment/reconcile/runs",
                    "{\"provider\":\"stripe\",\"day\":\"" + day + "\"}");
            assertThat(run.statusCode()).as(run.body()).isEqualTo(200);
            assertThat(body(run).get("status").asString()).isEqualTo("RECONCILED");
            assertThat(body(run).get("lineCount").asInt()).isEqualTo(4);
            assertThat(body(run).get("autoCount").asInt()).isEqualTo(1);

            // 收款对平、手续费按渠道明细补写并对平（账本借 CHANNEL_FEE）
            assertThat(count("SELECT COUNT(*) FROM pay_flow WHERE type = 'COLLECT' AND channel_ref = '" + charge
                            + "' AND reconciled = 1"))
                    .isEqualTo(1);
            assertThat(jdbc.sql("SELECT amount FROM pay_flow WHERE type = 'FEE' AND channel_ref = ? AND reconciled = 1")
                            .param(charge)
                            .query(BigDecimal.class)
                            .single())
                    .isEqualByComparingTo("1.75");
            await().atMost(Duration.ofSeconds(20))
                    .untilAsserted(() -> assertThat(ledger.journalsByBiz("FEE", parent))
                            .singleElement()
                            .satisfies(j -> assertThat(j.postings())
                                    .contains(new PostingView("CHANNEL_FEE", "D", Money.usd("1.75")))));
            // 提现补写 PAYOUT 流水，账本借 PLATFORM_BANK
            assertThat(count("SELECT COUNT(*) FROM pay_flow WHERE type = 'PAYOUT' AND channel_ref = '" + payout
                            + "' AND reconciled = 1"))
                    .isEqualTo(1);
            await().atMost(Duration.ofSeconds(20))
                    .untilAsserted(() -> assertThat(ledger.journalsByBiz("PAYOUT", payout))
                            .singleElement()
                            .satisfies(j -> assertThat(j.postings())
                                    .contains(new PostingView("PLATFORM_BANK", "D", Money.usd("200.00")))));

            JsonNode diffs = body(send("GET", "/api/admin/v1/payment/reconcile/diffs?day=" + day + "&size=100", null));
            JsonNode pending = null;
            JsonNode open = null;
            for (JsonNode d : diffs.get("items")) {
                if (unknownRefund.equals(d.get("channelRef").asString())) {
                    pending = d;
                }
                if (adjustment.equals(d.get("channelRef").asString())) {
                    open = d;
                }
            }
            assertThat(pending).as(diffs.toString()).isNotNull();
            assertThat(pending.get("status").asString()).isEqualTo("PENDING_NEXT_DAY");
            assertThat(open).as(diffs.toString()).isNotNull();
            assertThat(open.get("status").asString()).isEqualTo("OPEN");
            assertThat(body(send("GET", "/api/admin/v1/payment/reconcile/counts", null))
                            .get("open")
                            .asLong())
                    .isGreaterThanOrEqualTo(1);

            // 手工处置：说明必填；同一人复核 403；另一人复核通过 → IGNORED
            String id = open.get("id").asString();
            assertThat(send("POST", "/api/admin/v1/payment/reconcile/diffs/" + id + "/resolve", "{\"ignore\":true}")
                            .statusCode())
                    .isEqualTo(400);
            HttpResponse<String> resolving = send(
                    "POST",
                    "/api/admin/v1/payment/reconcile/diffs/" + id + "/resolve",
                    "{\"ignore\":true,\"resolution\":\"Radar fee, booked manually\"}");
            assertThat(resolving.statusCode()).as(resolving.body()).isEqualTo(200);
            assertThat(body(resolving).get("status").asString()).isEqualTo("RESOLVING");
            assertThat(send("POST", "/api/admin/v1/payment/reconcile/diffs/" + id + "/review", "{\"approved\":true}")
                            .statusCode())
                    .isEqualTo(403);
            assertThat(reconcile
                            .approveDiffResolution(Long.parseLong(id), true, 99_999L)
                            .status())
                    .isEqualTo("IGNORED");

            // 重跑同一天：不重复补写，已处置与自动补单的差异保留
            HttpResponse<String> rerun = send(
                    "POST",
                    "/api/admin/v1/payment/reconcile/runs",
                    "{\"provider\":\"stripe\",\"day\":\"" + day + "\"}");
            assertThat(rerun.statusCode()).as(rerun.body()).isEqualTo(200);
            assertThat(count("SELECT COUNT(*) FROM pay_flow WHERE type = 'FEE' AND channel_ref = '" + charge + "'"))
                    .isEqualTo(1);
            assertThat(count("SELECT COUNT(*) FROM pay_flow WHERE type = 'PAYOUT' AND channel_ref = '" + payout + "'"))
                    .isEqualTo(1);
            assertThat(jdbc.sql("SELECT status FROM reconcile_diff WHERE id = ?")
                            .param(Long.parseLong(id))
                            .query(String.class)
                            .single())
                    .isEqualTo("IGNORED");
            assertThat(count("SELECT COUNT(*) FROM reconcile_diff WHERE biz_date = '" + day
                            + "' AND status = 'AUTO_FIXED'"))
                    .isEqualTo(1);
            // 今天及以后不能对账
            assertThatThrownBy(() -> reconcile.runReconcile("stripe", day.plusDays(1)))
                    .isInstanceOf(BizException.class)
                    .extracting(e -> ((BizException) e).code())
                    .isEqualTo("PAY_RECONCILE_INVALID");
        } finally {
            channel.reset();
        }
    }

    /** A28：勾选保存 → 渠道 Customer + setup_future_usage，收款成功后落库；下次用已保存的卡直接确认；别人不能用；删除。 */
    @Test
    @Order(15)
    void savedCardIsStoredAfterPaymentAndCanPayTheNextOrder() throws Exception {
        channel.reset();
        resetFailureCounters();
        try {
            String parent = parent();
            PayableToken t = token(parent, "30.00", Instant.now().plus(Duration.ofMinutes(15)));
            PaymentStartView first = payments.startPayment(new PaymentApi.StartPaymentCommand(
                    UUID.randomUUID().toString(),
                    t,
                    PaymentMethodType.CARD,
                    null,
                    true,
                    "203.0.113.1",
                    "sess-" + BUYER,
                    "self.vsmall.2c",
                    null,
                    null,
                    null));
            String customer = jdbc.sql("SELECT channel_customer_id FROM pay_customer WHERE user_id = ?")
                    .param(BUYER)
                    .query(String.class)
                    .single();
            assertThat(customer).startsWith("cus_");
            assertThat(jdbc.sql("SELECT setup_future_usage FROM pay_transaction WHERE txn_no = ?")
                            .param(first.txnNo())
                            .query(String.class)
                            .single())
                    .isEqualTo("ON_SESSION");
            // 改为不保存：不复用带 setup_future_usage 的尝试
            PaymentStartView plain = payments.startPayment(new PaymentApi.StartPaymentCommand(
                    UUID.randomUUID().toString(),
                    t,
                    PaymentMethodType.CARD,
                    null,
                    false,
                    "203.0.113.1",
                    "sess-" + BUYER,
                    "self.vsmall.2c",
                    null,
                    null,
                    null));
            assertThat(plain.txnNo()).isNotEqualTo(first.txnNo());
            PaymentStartView save = payments.startPayment(new PaymentApi.StartPaymentCommand(
                    UUID.randomUUID().toString(),
                    t,
                    PaymentMethodType.CARD,
                    null,
                    true,
                    "203.0.113.1",
                    "sess-" + BUYER,
                    "self.vsmall.2c",
                    null,
                    null,
                    null));
            String pi = channelPaymentId(save.txnNo());
            String pm = "pm_" + uuid();
            String fp = "fp_" + uuid();
            channel.queries.put(
                    pi,
                    new ChannelPaymentQueryResult(
                            pi,
                            ChannelStatus.SUCCEEDED,
                            Money.usd("30.00"),
                            Money.usd("30.00"),
                            null,
                            "txn_bt_" + uuid(),
                            null,
                            null,
                            new com.yuanyuan.channel.payment.api.ChannelPaymentApi.PaymentMethodPreview(
                                    pm,
                                    com.yuanyuan.channel.payment.api.PaymentMethodType.CARD,
                                    fp,
                                    "visa",
                                    "4242",
                                    12,
                                    2031,
                                    "US"),
                            Money.usd("1.17"),
                            customer));
            String charge = "ch_" + uuid();
            assertThat(webhook(paymentIntentEvent("evt_" + uuid(), "payment_intent.succeeded", pi, 3000, charge))
                            .statusCode())
                    .isEqualTo(200);
            await().atMost(Duration.ofSeconds(20))
                    .untilAsserted(() -> assertThat(savedMethods.listSavedMethods(BUYER))
                            .anySatisfy(v -> assertThat(v.expYear()).isEqualTo(2031)));
            // 收款手续费随成功后的查询记 FEE（channel_ref = charge）
            assertThat(jdbc.sql("SELECT amount FROM pay_flow WHERE type = 'FEE' AND channel_ref = ?")
                            .param(charge)
                            .query(BigDecimal.class)
                            .single())
                    .isEqualByComparingTo("1.17");
            PaymentApi.SavedMethodView saved = savedMethods.listSavedMethods(BUYER).stream()
                    .filter(v -> Integer.valueOf(2031).equals(v.expYear()))
                    .findFirst()
                    .orElseThrow();
            assertThat(saved.isDefault()).isTrue();
            assertThat(saved.last4()).isEqualTo("4242");
            assertThat(jdbc.sql("SELECT channel_pm_id FROM saved_payment_method WHERE id = ?")
                            .param(saved.id())
                            .query(String.class)
                            .single())
                    .isEqualTo(pm);

            // 下一单用已保存的卡：prepare 不需要确认令牌，confirm 直接确认
            String next = parent();
            PayableToken t2 = token(next, "12.00", Instant.now().plus(Duration.ofMinutes(15)));
            PaymentStartView s2 = payments.startPayment(new PaymentApi.StartPaymentCommand(
                    UUID.randomUUID().toString(),
                    t2,
                    PaymentMethodType.CARD,
                    saved.id(),
                    false,
                    "203.0.113.1",
                    "sess-" + BUYER,
                    "self.vsmall.2c",
                    null,
                    null,
                    null));
            assertThat(s2.savedMethods())
                    .extracting(PaymentApi.SavedMethodView::id)
                    .contains(saved.id());
            assertThat(jdbc.sql("SELECT saved_method_id FROM pay_transaction WHERE txn_no = ?")
                            .param(s2.txnNo())
                            .query(Long.class)
                            .single())
                    .isEqualTo(saved.id());
            PaymentMethodPreviewView p2 = prepare(s2, null);
            assertThat(p2.last4()).isEqualTo("4242");
            assertThat(p2.paymentIdentity()).hasSize(64);
            PaymentConfirmView c2 = confirm(s2, p2.paymentIdentity(), "ALLOW", null);
            assertThat(c2.status()).isIn(TxnStatus.FAILED, TxnStatus.PROCESSING, TxnStatus.SUCCEEDED);

            // 别的买家不能用这张卡
            PayableToken other = signer.signed(new PayableToken(
                    parent(),
                    PayerType.BUYER,
                    BUYER + 1,
                    Money.usd("5.00"),
                    "NORMAL",
                    Instant.now().plus(Duration.ofMinutes(15)).truncatedTo(ChronoUnit.MILLIS),
                    Instant.now().truncatedTo(ChronoUnit.MILLIS),
                    null));
            assertThatThrownBy(() -> payments.startPayment(new PaymentApi.StartPaymentCommand(
                            UUID.randomUUID().toString(),
                            other,
                            PaymentMethodType.CARD,
                            saved.id(),
                            false,
                            "203.0.113.1",
                            "sess-x",
                            "self.vsmall.2c",
                            null,
                            null,
                            null)))
                    .isInstanceOf(BizException.class)
                    .extracting(e -> ((BizException) e).code())
                    .isEqualTo("PAY_METHOD_NOT_FOUND");

            // 删除：渠道解除关联（stripe-mock）后不再列出、不能再用
            savedMethods.deleteSavedMethod(BUYER, saved.id());
            assertThat(savedMethods.listSavedMethods(BUYER))
                    .extracting(PaymentApi.SavedMethodView::id)
                    .doesNotContain(saved.id());
            assertThatThrownBy(() -> payments.startPayment(new PaymentApi.StartPaymentCommand(
                            UUID.randomUUID().toString(),
                            token(parent(), "5.00", Instant.now().plus(Duration.ofMinutes(15))),
                            PaymentMethodType.CARD,
                            saved.id(),
                            false,
                            "203.0.113.1",
                            "sess-" + BUYER,
                            "self.vsmall.2c",
                            null,
                            null,
                            null)))
                    .isInstanceOf(BizException.class)
                    .extracting(e -> ((BizException) e).code())
                    .isEqualTo("PAY_METHOD_NOT_FOUND");
        } finally {
            channel.reset();
        }
    }

    /** A18：真实 Stripe 适配器对 stripe-mock 的 Balance Transactions 调用形态（created 范围、expand data.source、翻页参数被接受且能解析）。 */
    @Test
    @Order(16)
    void settlementFetchCallShapeIsAcceptedByStripeMock() {
        channel.reset();
        java.time.LocalDate day =
                java.time.LocalDate.now(java.time.ZoneOffset.UTC).minusDays(1);
        var batch = channel.fetchSettlement("stripe", day);
        assertThat(batch.provider()).isEqualTo("stripe");
        assertThat(batch.day()).isEqualTo(day);
        assertThat(batch.lines()).allSatisfy(l -> {
            assertThat(l.type()).isIn("CHARGE", "REFUND", "DISPUTE", "PAYOUT", "ADJUSTMENT");
            assertThat(l.balanceTxnId()).isNotBlank();
            assertThat(l.channelRef()).isNotBlank();
            assertThat(l.gross()).isNotNull();
        });
    }

    /** 熔断打开（变更 iteration-5 #451）：发起与确认都快速失败，尝试不进入处理中；恢复后同一尝试直接重试，不会卡在 PAY_IN_PROGRESS。 */
    @Test
    @Order(17)
    void openBreakerFailsFastAndLeavesTheAttemptRetryable() throws Exception {
        resetFailureCounters();
        channel.reset();
        try {
            channel.breakerOpen = true;
            assertThatThrownBy(() -> start(parent(), "21.00"))
                    .extracting(e -> ((BizException) e).code())
                    .isEqualTo("PAY_CHANNEL_UNAVAILABLE");
            channel.breakerOpen = false;

            PaymentStartView s = start(parent(), "22.00");
            PaymentMethodPreviewView pv = prepare(s, "ctoken_123");
            channel.breakerOpen = true;
            assertThatThrownBy(() -> confirm(s, pv.paymentIdentity(), "ALLOW", "ctoken_123"))
                    .extracting(e -> ((BizException) e).code())
                    .isEqualTo("PAY_CHANNEL_UNAVAILABLE");
            assertThat(txnStatus(s.txnNo())).isEqualTo("CREATED");

            channel.breakerOpen = false;
            assertThat(confirm(s, pv.paymentIdentity(), "ALLOW", "ctoken_123").status())
                    .isIn(TxnStatus.FAILED, TxnStatus.PROCESSING, TxnStatus.SUCCEEDED);
        } finally {
            channel.reset();
        }
    }

    /** 半开名额已满时确认被挡下（变更 iteration-5 #451）：撤回提交，同一令牌重试真的走到渠道；结果未知的超时不撤回。 */
    @Test
    @Order(18)
    void confirmRejectedByHalfOpenBreakerIsRevertedButUnknownResultStaysProcessing() throws Exception {
        resetFailureCounters();
        channel.reset();
        try {
            PaymentStartView s = start(parent(), "23.00");
            PaymentMethodPreviewView pv = prepare(s, "ctoken_123");
            channel.confirmRejectedByBreaker = true;
            assertThatThrownBy(() -> confirm(s, pv.paymentIdentity(), "ALLOW", "ctoken_123"))
                    .extracting(e -> ((BizException) e).code())
                    .isEqualTo("PAY_CHANNEL_UNAVAILABLE");
            assertThat(txnStatus(s.txnNo())).isEqualTo("CREATED");
            channel.confirmRejectedByBreaker = false;
            confirm(s, pv.paymentIdentity(), "ALLOW", "ctoken_123");
            assertThat(channel.confirmCalls).as("重试真的走到渠道").hasValue(2);

            // 超时：可能已扣款，保持处理中，同一令牌重试不再发请求（等兜底查询）
            channel.confirmCalls.set(0);
            PaymentStartView u = start(parent(), "24.00");
            PaymentMethodPreviewView up = prepare(u, "ctoken_123");
            channel.confirmUnknownResult = true;
            assertThatThrownBy(() -> confirm(u, up.paymentIdentity(), "ALLOW", "ctoken_123"))
                    .extracting(e -> ((BizException) e).code())
                    .isEqualTo("PAY_CHANNEL_UNAVAILABLE");
            assertThat(txnStatus(u.txnNo())).isEqualTo("PROCESSING");
            confirm(u, up.paymentIdentity(), "ALLOW", "ctoken_123");
            assertThat(channel.confirmCalls).hasValue(1);
            assertThat(txnStatus(u.txnNo())).isEqualTo("PROCESSING");
        } finally {
            channel.reset();
        }
    }

    static List<String> texts(JsonNode array) {
        List<String> out = new java.util.ArrayList<>();
        array.forEach(n -> out.add(n.asString()));
        return out;
    }

    BigDecimal refunding(String txnNo) {
        return jdbc.sql("SELECT refunding_amount FROM pay_transaction WHERE txn_no = ?")
                .param(txnNo)
                .query(BigDecimal.class)
                .single();
    }

    /** 后台退款异常列表中该退款单的一条（按状态）。 */
    JsonNode exceptionOf(String refundNo, String status) throws Exception {
        HttpResponse<String> r =
                send("GET", "/api/admin/v1/payment/refund-exceptions?status=" + status + "&size=200", null);
        assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
        for (JsonNode n : body(r).get("items")) {
            if (refundNo.equals(n.get("refundNo").asString())) {
                return n;
            }
        }
        throw new AssertionError("no " + status + " refund exception for " + refundNo + ": " + r.body());
    }

    HttpResponse<String> resolve(String id, String action, String remark) throws Exception {
        return send(
                "POST",
                "/api/admin/v1/payment/refund-exceptions/" + id + "/resolve",
                "{\"action\":\"" + action + "\",\"remark\":\"" + remark + "\"}");
    }

    /**
     * 卡校验结果（变更 iteration-5 #805）：Order 1 的收款成功后，成功后的渠道查询（stripe-mock 样例 charge）顺带把 AVS / CVC / 3DS 写进
     * pay_transaction，不改 version；后台支付单详情返回 cardChecks。写库 SQL：以 card_checks_at 乐观并发（null 安全比较），旧时间戳写入影响 0 行。
     */
    @Test
    @Order(19)
    void cardChecksAreRecordedAfterPaymentAndShownInTheAdminDetail() throws Exception {
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(jdbc.sql("SELECT card_checks_at FROM pay_transaction WHERE txn_no = ?")
                                .param(paidTxnNo)
                                .query(java.time.LocalDateTime.class)
                                .optional())
                        .isPresent());
        Map<String, Object> row = jdbc.sql("SELECT card_checks_charge, avs_check, cvc_check, three_ds_result,"
                        + " three_ds_liability_shift, version, card_checks_at FROM pay_transaction WHERE txn_no = ?")
                .param(paidTxnNo)
                .query()
                .singleRow();
        List<String> checks = List.of("MATCH", "PARTIAL", "NO_MATCH", "UNAVAILABLE", "UNCHECKED");
        assertThat(row.get("card_checks_charge")).asString().startsWith("ch_");
        assertThat((String) row.get("avs_check")).isIn(checks);
        assertThat((String) row.get("cvc_check")).isIn(checks);
        assertThat((String) row.get("three_ds_result")).isIn("AUTHENTICATED", "ATTEMPTED", "FAILED", "NOT_PERFORMED");
        assertThat(row.get("three_ds_liability_shift")).isNotNull();

        HttpResponse<String> detail = send("GET", "/api/admin/v1/payment/orders/" + paidPayNo, null);
        assertThat(detail.statusCode()).as(detail.body()).isEqualTo(200);
        JsonNode txn = body(detail).get("transactions").get(0);
        assertThat(txn.get("cardChecks").get("avs").asString()).isEqualTo(row.get("avs_check"));
        assertThat(txn.get("cardChecks").get("recordedAt").asString()).isNotBlank();

        // 写库语句：旧时间戳（并发写入已改过）影响 0 行；当前时间戳影响 1 行，version 不变
        java.time.LocalDateTime at = jdbc.sql("SELECT card_checks_at FROM pay_transaction WHERE txn_no = ?")
                .param(paidTxnNo)
                .query(java.time.LocalDateTime.class)
                .single();
        var values = new com.yuanyuan.payment.domain.CardCheckRules.Values(
                (String) row.get("card_checks_charge"),
                "MATCH",
                "MATCH",
                "MATCH",
                "line1=pass;postal=pass",
                "MATCH",
                "pass",
                "AUTHENTICATED",
                true,
                "2.2.0",
                "result=authenticated",
                "normal",
                12);
        java.time.LocalDateTime now =
                java.time.LocalDateTime.now(java.time.ZoneOffset.UTC).withNano(0);
        assertThat(txnMapper.writeCardChecks(paidTxnNo, values, at.minusSeconds(5), now))
                .isZero();
        assertThat(txnMapper.writeCardChecks(paidTxnNo, values, at, now)).isEqualTo(1);
        assertThat(jdbc.sql("SELECT version FROM pay_transaction WHERE txn_no = ?")
                        .param(paidTxnNo)
                        .query(Integer.class)
                        .single())
                .isEqualTo(((Number) row.get("version")).intValue());
        // 新尝试（从未记录，card_checks_at 为空）也能写入
        channel.reset();
        String parent = parent();
        PaymentStartView start = start(parent, "12.00");
        assertThat(txnMapper.writeCardChecks(start.txnNo(), values, null, now)).isEqualTo(1);
        assertThat(txnMapper.writeCardChecks(start.txnNo(), values, null, now)).isZero();
    }

    /** 模拟已提交确认：尝试状态与确认提交时间（距今 ago）。 */
    void submitted(String txnNo, String status, Duration ago) {
        jdbc.sql("UPDATE pay_transaction SET status = ?, confirm_submitted_at = ?, updated_at = ?,"
                        + " version = version + 1 WHERE txn_no = ?")
                .params(status, utcAgo(ago), utcAgo(ago), txnNo)
                .update();
    }

    /** 把支付单截止时间改到 ago 之前（交易已按截止调 tryClose 并顺延）。 */
    void expireAgo(String parent, Duration ago) {
        jdbc.sql("UPDATE pay_order SET expire_at = ? WHERE parent_order_no = ?")
                .params(utcAgo(ago), parent)
                .update();
    }

    long txnCount(String parent) {
        return jdbc.sql("SELECT COUNT(*) FROM pay_transaction t JOIN pay_order o ON o.pay_no = t.pay_no"
                        + " WHERE o.parent_order_no = ?")
                .param(parent)
                .query(Long.class)
                .single();
    }

    static java.time.LocalDateTime utcAgo(Duration ago) {
        return java.time.LocalDateTime.now(java.time.ZoneOffset.UTC).minus(ago).truncatedTo(ChronoUnit.MILLIS);
    }

    static ChannelPaymentQueryResult query(String pi, ChannelStatus status, Money received) {
        return new ChannelPaymentQueryResult(
                pi, status, received, received, received == null ? null : "ch_" + uuid(), null, null, null, null);
    }

    // ---------------------------------------------------------------- helpers

    void resetFailureCounters() {
        var keys = redis.keys("pay:*");
        if (keys != null && !keys.isEmpty()) {
            redis.delete(keys);
        }
    }

    String parent() {
        return "PO" + System.nanoTime();
    }

    static String uuid() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 16);
    }

    PayableToken token(String parent, String amount, Instant deadline) {
        return signer.signed(new PayableToken(
                parent,
                PayerType.BUYER,
                BUYER,
                Money.usd(amount),
                "NORMAL",
                deadline.truncatedTo(ChronoUnit.MILLIS),
                Instant.now().truncatedTo(ChronoUnit.MILLIS),
                null));
    }

    PaymentApi.StartPaymentCommand startCmd(PayableToken t) {
        return new PaymentApi.StartPaymentCommand(
                UUID.randomUUID().toString(),
                t,
                PaymentMethodType.CARD,
                null,
                false,
                "203.0.113.1",
                "sess-" + BUYER,
                "self.vsmall.2c",
                null,
                null,
                null);
    }

    PaymentStartView start(String parent, String amount) {
        return payments.startPayment(
                startCmd(token(parent, amount, Instant.now().plus(Duration.ofMinutes(15)))));
    }

    PaymentMethodPreviewView prepare(PaymentStartView s, String ctoken) {
        return payments.preparePaymentMethod(new PaymentApi.PreparePaymentMethodCommand(
                BUYER, s.payNo(), s.txnNo(), ctoken, null, "203.0.113.1", "sess-" + BUYER));
    }

    PaymentConfirmView confirm(PaymentStartView s, String identity, String decision, String ctoken) {
        String parent = jdbc.sql("SELECT parent_order_no FROM pay_order WHERE pay_no = ?")
                .param(s.payNo())
                .query(String.class)
                .single();
        RiskTicket t = signer.signed(new RiskTicket(
                parent, s.txnNo(), identity, decision, null, Instant.now().plusSeconds(300), null));
        return payments.confirmPayment(new PaymentApi.ConfirmPaymentCommand(
                BUYER, s.payNo(), s.txnNo(), ctoken, t, "203.0.113.1", "sess-" + BUYER));
    }

    OrderPaid.AmountDetailBrief detail(Long itemId, String component, String amount, String purpose) {
        return new OrderPaid.AmountDetailBrief(itemId, component, "", "PLATFORM", purpose, Money.usd(amount));
    }

    OrderPaid orderPaid(String orderNo, List<OrderPaid.AmountDetailBrief> details, String pay) {
        return new OrderPaid(
                DomainEvent.newEventId(),
                orderNo,
                Instant.now(),
                paidParent,
                2,
                BUYER,
                1L,
                FulfillmentType.PHYSICAL,
                paidPayNo,
                "ch_x",
                Money.usd(pay),
                Instant.now(),
                details,
                List.of(new OrderLineBrief(
                        orderNo,
                        1L,
                        "GOODS",
                        null,
                        1L,
                        1L,
                        "Filter",
                        null,
                        Quantity.of(1),
                        Money.usd(pay),
                        Money.usd(pay),
                        Map.of())),
                Money.usd(pay),
                Money.zero(),
                Money.zero(),
                Money.zero(),
                Money.zero(),
                false,
                true,
                true,
                1,
                false,
                CooperationMode.SELF,
                "self.vsmall.2c");
    }

    void publishInTx(Object event) {
        tx.executeWithoutResult(s -> publisher.publishEvent(event));
    }

    String channelPaymentId(String txnNo) {
        return jdbc.sql("SELECT channel_payment_id FROM pay_transaction WHERE txn_no = ?")
                .param(txnNo)
                .query(String.class)
                .single();
    }

    String payOrderStatus(String parent) {
        return jdbc.sql("SELECT status FROM pay_order WHERE parent_order_no = ?")
                .param(parent)
                .query(String.class)
                .single();
    }

    String txnStatus(String txnNo) {
        return jdbc.sql("SELECT status FROM pay_transaction WHERE txn_no = ?")
                .param(txnNo)
                .query(String.class)
                .single();
    }

    long count(String sql) {
        return jdbc.sql(sql).query(Long.class).single();
    }

    /** 录制样本形态的 payment_intent 事件（字段与 Stripe 事件一致，id 为 stripe-mock 返回的真实 PaymentIntent）。 */
    static String paymentIntentEvent(String id, String type, String pi, long amount, String charge) {
        String status = switch (type) {
            case "payment_intent.succeeded" -> "succeeded";
            case "payment_intent.processing" -> "processing";
            default -> "requires_payment_method";
        };
        return "{\"id\":\"" + id + "\",\"object\":\"event\",\"api_version\":\"2026-09-30.preview\",\"type\":\"" + type
                + "\",\"created\":" + Instant.now().getEpochSecond() + ",\"data\":{\"object\":{\"id\":\"" + pi
                + "\",\"object\":\"payment_intent\",\"amount\":" + amount + ",\"amount_received\":"
                + ("succeeded".equals(status) ? amount : 0) + ",\"currency\":\"usd\",\"status\":\"" + status
                + "\",\"latest_charge\":" + (charge == null ? "null" : "\"" + charge + "\"")
                + ",\"metadata\":{\"pay_no\":\"P\"}}}}";
    }

    static String failedEvent(String id, String pi, long amount) {
        return "{\"id\":\"" + id + "\",\"object\":\"event\",\"type\":\"payment_intent.payment_failed\",\"created\":"
                + Instant.now().getEpochSecond() + ",\"data\":{\"object\":{\"id\":\"" + pi
                + "\",\"object\":\"payment_intent\",\"amount\":" + amount
                + ",\"amount_received\":0,\"currency\":\"usd\",\"status\":\"requires_payment_method\","
                + "\"last_payment_error\":{\"type\":\"card_error\",\"code\":\"card_declined\","
                + "\"decline_code\":\"insufficient_funds\"}}}}";
    }

    static String signature(String payload, long ts) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(WEBHOOK_SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        String sig = HexFormat.of().formatHex(mac.doFinal((ts + "." + payload).getBytes(StandardCharsets.UTF_8)));
        return "t=" + ts + ",v1=" + sig;
    }

    HttpResponse<String> webhook(String payload) throws Exception {
        return postWebhook(payload, signature(payload, Instant.now().getEpochSecond()));
    }

    HttpResponse<String> postWebhook(String payload, String sig) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(uri("/webhooks/stripe"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(payload));
        if (sig != null) {
            b.header("Stripe-Signature", sig);
        }
        return HttpClient.newHttpClient().send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    HttpResponse<String> send(String method, String path, String body) throws Exception {
        if (xsrf() == null) {
            http.send(
                    HttpRequest.newBuilder(uri("/api/buyer/v1/auth/providers"))
                            .GET()
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
        }
        HttpRequest.Builder b = HttpRequest.newBuilder(uri(path))
                .header("Content-Type", "application/json")
                .header("X-XSRF-TOKEN", xsrf())
                .method(
                        method,
                        body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    String xsrf() {
        return cookies.getCookieStore().getCookies().stream()
                .filter(c -> c.getName().equals("XSRF-TOKEN"))
                .map(java.net.HttpCookie::getValue)
                .findFirst()
                .orElse(null);
    }

    URI uri(String path) {
        return URI.create("http://localhost:" + port + path);
    }

    JsonNode body(HttpResponse<String> r) {
        return json.readTree(r.body());
    }
}
