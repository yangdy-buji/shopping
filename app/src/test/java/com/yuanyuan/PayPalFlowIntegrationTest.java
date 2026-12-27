package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.yuanyuan.channel.payment.api.ChannelPaymentApi.SettlementBatchView;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.paytoken.PayTokenSigner;
import com.yuanyuan.common.paytoken.PayableToken;
import com.yuanyuan.common.paytoken.PayerType;
import com.yuanyuan.common.paytoken.RiskTicket;
import com.yuanyuan.events.payment.PaySucceeded;
import com.yuanyuan.events.payment.RefundSucceeded;
import com.yuanyuan.payment.api.FailReason;
import com.yuanyuan.payment.api.PayOrderStatus;
import com.yuanyuan.payment.api.PaymentApi;
import com.yuanyuan.payment.api.PaymentApi.PaymentConfirmView;
import com.yuanyuan.payment.api.PaymentApi.PaymentMethodPreviewView;
import com.yuanyuan.payment.api.PaymentApi.PaymentStartView;
import com.yuanyuan.payment.api.PaymentApi.WalletOrderStartView;
import com.yuanyuan.payment.api.PaymentMethodType;
import com.yuanyuan.payment.api.ReconcileAdminApi;
import com.yuanyuan.payment.api.RefundBizType;
import com.yuanyuan.payment.api.RefundStatus;
import com.yuanyuan.payment.api.TxnStatus;
import com.yuanyuan.payment.application.PaymentCompensation;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterAll;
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
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.ImageFromDockerfile;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * PayPal 直连端到端（迭代 5 切片 5E；MySQL + Redis + 从 deploy/docker/paypal-mock 构建的模拟服务容器，不连真实 PayPal）：
 *
 * <ul>
 *   <li>落单前建 PayPal 订单（custom_id 绑定买家、幂等）→ 模拟服务批准 → startPayment(PAYPAL) 不调渠道 → prepare 核对并绑定、身份取 payer id
 *       → confirm = capture → PAID、PaySucceeded（只一次）、COLLECT 与 FEE 流水（手续费取 capture 的 paypal_fee）
 *   <li>webhook：取模拟服务投递记录原样转发 /webhooks/paypal，经 verify-webhook-signature 验签 → 重放 DUPLICATE；篡改 400
 *   <li>部分退款按 capture 发起（幂等键 attemptNo）→ RefundSucceeded、REFUND 流水；退款 webhook 幂等
 *   <li>拒绝路径：别人的订单 / 未批准 / 金额不一致（不扣款）/ 同一订单绑定两笔 / 资金来源被拒（FAILED、CARD_DECLINED）
 *   <li>日对账：Transaction Search 明细（收款、手续费、退款）与本地流水逐笔匹配
 *   <li>争议：正式拒付 → pay_dispute、暂停退款（PayPal 只冻结，不记 DISPUTE 流水）→ 卖家胜诉结案、解除暂停、无流水；买家胜诉结案按 fund_movements
 *       记 DISPUTE 与争议费 FEE（争议号:fee），对账时 T1106 + T0114 按收款号查到争议后合成一条 DISPUTE 明细对平（2026-12-04 沙箱核实的形态）
 *   <li>补拉：webhooks-events 拉到的事件按 event_id 去重
 * </ul>
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.flyway.enabled=true", "management.server.port=0"})
@ActiveProfiles({"web", "test"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class PayPalFlowIntegrationTest {

    static final long BUYER = 4242L;
    static final String WEBHOOK_ID = "WH-IT-PAYPAL-0001";

    @SuppressWarnings("resource")
    static final GenericContainer<?> PAYPAL = new GenericContainer<>(
                    new ImageFromDockerfile("shop-paypal-mock-it", false)
                            .withFileFromPath(
                                    ".", Path.of("../deploy/docker/paypal-mock").toAbsolutePath()))
            .withEnv("PAYPAL_MOCK_CLIENT_ID", "it-client")
            .withEnv("PAYPAL_MOCK_CLIENT_SECRET", "it-secret")
            .withEnv("PAYPAL_MOCK_WEBHOOK_ID", WEBHOOK_ID)
            .withExposedPorts(12113)
            .waitingFor(Wait.forHttp("/_mock/health").forPort(12113));

    static String mockBase() {
        return "http://" + PAYPAL.getHost() + ":" + PAYPAL.getMappedPort(12113);
    }

    @DynamicPropertySource
    static void paypal(DynamicPropertyRegistry r) {
        PAYPAL.start();
        r.add("shop.channel.paypal.base-url", PayPalFlowIntegrationTest::mockBase);
        r.add("shop.channel.paypal.client-id", () -> "it-client");
        r.add("shop.channel.paypal.client-secret", () -> "it-secret");
        r.add("shop.channel.paypal.webhook-id", () -> WEBHOOK_ID);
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
        Events paymentEvents() {
            return new Events();
        }

        /** 只用来替换日对账的渠道明细日期（模拟服务的明细都在今天，对账只能对昨天）；其余全部委托真实实现。 */
        @Bean
        @Primary
        ChannelPaymentOverrides channelOverrides(
                @Qualifier("channelPaymentService") com.yuanyuan.channel.payment.api.ChannelPaymentApi real) {
            return new ChannelPaymentOverrides(real);
        }
    }

    static class Events {
        final List<Object> received = new CopyOnWriteArrayList<>();

        @RecordedAfterCommit
        public void on(PaySucceeded e) {
            received.add(e);
        }

        @RecordedAfterCommit
        public void on(RefundSucceeded e) {
            received.add(e);
        }

        <T> List<T> of(Class<T> type, String parent) {
            return received.stream()
                    .filter(type::isInstance)
                    .map(type::cast)
                    .filter(e -> switch (e) {
                        case PaySucceeded p -> p.parentOrderNo().equals(parent);
                        case RefundSucceeded p -> parent.equals(p.parentOrderNo());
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
    PaymentApi payments;

    @Autowired
    PayTokenSigner signer;

    @Autowired
    Events events;

    @Autowired
    ReconcileAdminApi reconcile;

    @Autowired
    PaymentCompensation compensation;

    @Autowired
    ChannelPaymentOverrides channel;

    @Autowired
    com.yuanyuan.report.api.FinanceReportApi finance;

    final JsonMapper json = JsonMapper.builder().build();
    final HttpClient http = HttpClient.newHttpClient();

    String paidParent;
    String paidPayNo;
    String paidTxnNo;
    String captureId;

    @AfterAll
    void stopMock() {
        PAYPAL.stop();
    }

    // ---------------------------------------------------------------- 主链路

    @Test
    @Order(1)
    void paymentOptionsListPayPalWithItsPublicConfig() {
        assertThat(payments.paymentOptions(BUYER, Money.usd("50.00"))).anySatisfy(o -> {
            assertThat(o.method()).isEqualTo(PaymentMethodType.PAYPAL);
            assertThat(o.provider()).isEqualTo("paypal");
            assertThat(o.clientConfig())
                    .containsEntry("clientId", "it-client")
                    .containsEntry("environment", "mock")
                    .doesNotContainValue("it-secret");
        });
        // 超出路由金额上限（provider_route 种子：10000）不展示 PayPal
        assertThat(payments.paymentOptions(BUYER, Money.usd("10000.01")))
                .noneMatch(o -> o.method() == PaymentMethodType.PAYPAL);
    }

    @Test
    @Order(2)
    void createApproveStartPrepareCaptureThenWebhookIsIdempotent() throws Exception {
        paidParent = parent();
        WalletOrderStartView wo = walletOrder("chk:" + paidParent, "100.00", BUYER);
        assertThat(wo.provider()).isEqualTo("paypal");
        assertThat(wo.channelOrderId()).matches("[A-Z0-9]{17}");
        assertThat(wo.approveUrl()).contains("/checkoutnow?token=" + wo.channelOrderId());
        // 同一请求号幂等：同一 PayPal 订单
        assertThat(walletOrder("chk:" + paidParent, "100.00", BUYER).channelOrderId())
                .isEqualTo(wo.channelOrderId());
        // custom_id 是付款方 HMAC，不含买家 id 明文
        JsonNode order = mockApi("GET", "/v2/checkout/orders/" + wo.channelOrderId());
        assertThat(order.at("/purchase_units/0/custom_id").asString())
                .startsWith("wb")
                .doesNotContain(String.valueOf(BUYER));

        approve(wo.channelOrderId(), "approve");

        PaymentStartView start = start(paidParent, "100.00");
        paidPayNo = start.payNo();
        paidTxnNo = start.txnNo();
        assertThat(start.provider()).isEqualTo("paypal");
        assertThat(start.frontAction().type()).isEqualTo("NONE");
        // 同一次提交重放：复用尚未绑定的尝试
        assertThat(start(paidParent, "100.00").txnNo()).isEqualTo(paidTxnNo);

        PaymentMethodPreviewView preview = prepare(start, wo.channelOrderId());
        assertThat(preview.brand()).isEqualTo("paypal");
        assertThat(preview.paymentIdentity()).hasSize(64);
        assertThat(txnColumn(paidTxnNo, "channel_payment_id")).isEqualTo(wo.channelOrderId());
        assertThat(txnColumn(paidTxnNo, "method")).isEqualTo("PAYPAL");

        PaymentConfirmView confirmed = confirm(start, preview.paymentIdentity(), wo.channelOrderId());
        assertThat(confirmed.status()).isEqualTo(TxnStatus.SUCCEEDED);
        assertThat(payments.queryByParentOrder(paidParent).status()).isEqualTo(PayOrderStatus.PAID);
        captureId = txnColumn(paidTxnNo, "channel_charge_id");
        assertThat(captureId).matches("[A-Z0-9]{17}");
        assertThat(events.of(PaySucceeded.class, paidParent)).singleElement().satisfies(e -> {
            assertThat(e.provider()).isEqualTo("paypal");
            assertThat(e.channelChargeId()).isEqualTo(captureId);
            assertThat(e.amount()).isEqualTo(Money.usd("100.00"));
        });
        // 收款流水 + 手续费流水（capture 的 paypal_fee：3.49% + 0.49 = 3.98）
        await().atMost(Duration.ofSeconds(15))
                .untilAsserted(() -> assertThat(flowAmount("FEE", captureId)).isEqualByComparingTo("3.98"));
        assertThat(flowAmount("COLLECT", captureId)).isEqualByComparingTo("100.00");

        // webhook：模拟服务的 PAYMENT.CAPTURE.COMPLETED 原样转发 → 验签通过（PUBLISHED）→ 状态机已是终态，不重复发 PaySucceeded
        JsonNode delivery = await().atMost(Duration.ofSeconds(10))
                .until(() -> delivery("PAYMENT.CAPTURE.COMPLETED", captureId), d -> d != null);
        HttpResponse<String> first = forward(delivery, null);
        assertThat(first.statusCode()).as(first.body()).isEqualTo(200);
        assertThat(json.readTree(first.body()).get("status").asString()).isEqualTo("PUBLISHED");
        HttpResponse<String> replay = forward(delivery, null);
        assertThat(json.readTree(replay.body()).get("status").asString()).isEqualTo("DUPLICATE");
        // 篡改金额：验签失败 400
        String tampered = delivery.get("body").asString().replace("\"100.00\"", "\"0.01\"");
        assertThat(forward(delivery, tampered).statusCode()).isEqualTo(400);
        Thread.sleep(500);
        assertThat(events.of(PaySucceeded.class, paidParent)).hasSize(1);
    }

    @Test
    @Order(3)
    void partialRefundGoesThroughTheCaptureAndTheWebhookIsIdempotent() throws Exception {
        PaymentApi.RefundView r = payments.refund(new PaymentApi.RefundRequestCommand(
                RefundBizType.AFTERSALE, "AS" + uuid(), paidPayNo, null, Money.usd("30.00"), "partial"));
        await().atMost(Duration.ofSeconds(15))
                .untilAsserted(() ->
                        assertThat(payments.queryRefund(r.refundNo()).status()).isEqualTo(RefundStatus.SUCCEEDED));
        String refundId = jdbc.sql("SELECT channel_refund_id FROM refund_order WHERE refund_no = ?")
                .param(r.refundNo())
                .query(String.class)
                .single();
        assertThat(refundId).matches("[A-Z0-9]{17}");
        assertThat(flowAmount("REFUND", refundId)).isEqualByComparingTo("30.00");
        assertThat(events.of(RefundSucceeded.class, paidParent)).singleElement();
        JsonNode cap = mockApi("GET", "/v2/payments/captures/" + captureId);
        assertThat(cap.get("status").asString()).isEqualTo("PARTIALLY_REFUNDED");

        JsonNode delivery = await().atMost(Duration.ofSeconds(10))
                .until(() -> delivery("PAYMENT.CAPTURE.REFUNDED", refundId), d -> d != null);
        assertThat(forward(delivery, null).statusCode()).isEqualTo(200);
        Thread.sleep(500);
        assertThat(events.of(RefundSucceeded.class, paidParent)).hasSize(1);
        // 超过可退余额
        assertThatThrownBy(() -> payments.refund(new PaymentApi.RefundRequestCommand(
                        RefundBizType.AFTERSALE, "AS" + uuid(), paidPayNo, null, Money.usd("70.01"), "too much")))
                .extracting(e -> ((BizException) e).code())
                .isEqualTo("PAY_REFUND_EXCEEDED");
    }

    @Test
    @Order(4)
    void approvalsThatDoNotBelongOrDoNotMatchAreRejectedWithoutCapturing() {
        // 别人的订单（custom_id 绑定另一买家）
        String p1 = parent();
        WalletOrderStartView other = walletOrder("chk:" + p1, "20.00", BUYER + 1);
        approve(other.channelOrderId(), "approve");
        PaymentStartView s1 = start(p1, "20.00");
        assertCode(() -> prepare(s1, other.channelOrderId()), "PAY_WALLET_ORDER_INVALID");

        // 未批准
        WalletOrderStartView fresh = walletOrder("chk:" + p1 + ":2", "20.00", BUYER);
        assertCode(() -> prepare(s1, fresh.channelOrderId()), "PAY_WALLET_ORDER_INVALID");
        // 不存在
        assertCode(() -> prepare(s1, "NOSUCHORDER000000"), "PAY_WALLET_ORDER_INVALID");

        // 金额不一致：不扣款、本尝试作废
        String p2 = parent();
        WalletOrderStartView cheap = walletOrder("chk:" + p2, "19.99", BUYER);
        approve(cheap.channelOrderId(), "approve");
        PaymentStartView s2 = start(p2, "20.00");
        assertCode(() -> prepare(s2, cheap.channelOrderId()), "PAY_AMOUNT_MISMATCH");
        assertThat(txnColumn(s2.txnNo(), "status")).isEqualTo("CANCELED");
        assertThat(mockApi("GET", "/v2/checkout/orders/" + cheap.channelOrderId())
                        .get("status")
                        .asString())
                .isEqualTo("APPROVED");

        // 已用于本单的 PayPal 订单不能再绑定到另一笔
        String p3 = parent();
        PaymentStartView s3 = start(p3, "100.00");
        String usedOrder = txnColumn(paidTxnNo, "channel_payment_id");
        assertCode(() -> prepare(s3, usedOrder), "PAY_WALLET_ORDER_INVALID");
    }

    @Test
    @Order(5)
    void declinedFundingSourceFailsTheAttemptAndTheBuyerCanApproveAgain() {
        String p = parent();
        WalletOrderStartView wo = walletOrder("chk:" + p, "15.00", BUYER);
        approve(wo.channelOrderId(), "decline");
        PaymentStartView s = start(p, "15.00");
        PaymentMethodPreviewView pv = prepare(s, wo.channelOrderId());
        PaymentConfirmView c = confirm(s, pv.paymentIdentity(), wo.channelOrderId());
        assertThat(c.status()).isEqualTo(TxnStatus.FAILED);
        assertThat(c.failReason()).isEqualTo(FailReason.CARD_DECLINED);
        assertThat(payments.queryByParentOrder(p).status()).isEqualTo(PayOrderStatus.WAIT_PAY);

        // 重新批准一笔新的 PayPal 订单：新尝试成功
        WalletOrderStartView again = walletOrder("repay:" + p, "15.00", BUYER);
        approve(again.channelOrderId(), "approve");
        PaymentStartView s2 = start(p, "15.00");
        assertThat(s2.txnNo()).isNotEqualTo(s.txnNo());
        PaymentMethodPreviewView pv2 = prepare(s2, again.channelOrderId());
        assertThat(confirm(s2, pv2.paymentIdentity(), again.channelOrderId()).status())
                .isEqualTo(TxnStatus.SUCCEEDED);
        // 同一付款人（同一买家）的支付方式身份相同：限购与风控按 PayPal 账户计
        assertThat(pv2.paymentIdentity()).isEqualTo(pv.paymentIdentity());
    }

    @Test
    @Order(6)
    void reconcileMatchesTransactionSearchLines() {
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        LocalDate yesterday = today.minusDays(1);
        // 模拟服务的明细都发生在今天；对账只能对已结束的 UTC 日：把今天的明细当作昨天的批次
        channel.settlement = day -> {
            SettlementBatchView real = channel.realFetch("paypal", today);
            return new SettlementBatchView("paypal", day, real.lines());
        };
        try {
            ReconcileAdminApi.ReconcileBatchView v = reconcile.runReconcile("paypal", yesterday);
            assertThat(v.provider()).isEqualTo("paypal");
            assertThat(v.lineCount()).isEqualTo(3); // 两笔收款（手续费在同一行）+ 一笔退款
            assertThat(v.diffCount()).isZero();
            assertThat(jdbc.sql("SELECT reconciled FROM pay_flow WHERE provider = 'paypal' AND type = 'COLLECT'"
                                    + " AND channel_ref = ?")
                            .param(captureId)
                            .query(Integer.class)
                            .single())
                    .isEqualTo(1);
            assertThat(jdbc.sql("SELECT reconciled FROM pay_flow WHERE provider = 'paypal' AND type = 'FEE'"
                                    + " AND channel_ref = ?")
                            .param(captureId)
                            .query(Integer.class)
                            .single())
                    .isEqualTo(1);
            // 收款、手续费、退款全部对平：没有金额不符的差异
            assertThat(jdbc.sql("SELECT COUNT(*) FROM reconcile_diff WHERE batch_id ="
                                    + " (SELECT id FROM settlement_batch WHERE provider = 'paypal' AND settle_date = ?)"
                                    + " AND diff_type = 'AMOUNT_MISMATCH'")
                            .param(yesterday)
                            .query(Integer.class)
                            .single())
                    .isZero();
        } finally {
            channel.reset();
        }
    }

    @Test
    @Order(7)
    void chargebackOpensHoldsRefundsAndClosesWhenTheSellerWins() throws Exception {
        JsonNode created = mockPost(
                "/_mock/disputes",
                "{\"capture_id\":\"" + captureId
                        + "\",\"reason\":\"MERCHANDISE_OR_SERVICE_NOT_RECEIVED\",\"stage\":\"CHARGEBACK\",\"amount\":\"70.00\"}");
        String disputeId = created.at("/dispute/dispute_id").asString();
        assertThat(forward(delivery("CUSTOMER.DISPUTE.CREATED", disputeId), null)
                        .statusCode())
                .isEqualTo(200);
        await().atMost(Duration.ofSeconds(15))
                .untilAsserted(() -> assertThat(disputeStatus(disputeId)).isEqualTo("OPEN"));
        assertThat(txnColumn(paidTxnNo, "refund_hold")).isEqualTo("1");
        // PayPal 立案只冻结（HOLD_PLACED），钱没有离开账户：不记 DISPUTE 流水
        assertThat(flowAmount("DISPUTE", disputeId)).isNull();
        assertCode(
                () -> payments.refund(new PaymentApi.RefundRequestCommand(
                        RefundBizType.AFTERSALE, "AS" + uuid(), paidPayNo, null, Money.usd("1.00"), "during dispute")),
                "PAY_REFUND_ON_HOLD");

        mockPost("/_mock/disputes/" + disputeId + "/advance?outcome=RESOLVED_SELLER_FAVOUR", "");
        assertThat(forward(delivery("CUSTOMER.DISPUTE.RESOLVED", disputeId), null)
                        .statusCode())
                .isEqualTo(200);
        await().atMost(Duration.ofSeconds(15))
                .untilAsserted(() -> assertThat(disputeStatus(disputeId)).isEqualTo("WON"));
        assertThat(txnColumn(paidTxnNo, "refund_hold")).isEqualTo("0");
        assertThat(flowAmount("DISPUTE_REVERSAL", disputeId)).isNull();

        // 买家胜诉：结案通知的 DISPUTE_SETTLEMENT 记 DISPUTE、DISPUTE_FEE 记争议费
        String lostId = mockPost(
                        "/_mock/disputes",
                        "{\"capture_id\":\"" + captureId
                                + "\",\"reason\":\"MERCHANDISE_OR_SERVICE_NOT_RECEIVED\",\"stage\":\"CHARGEBACK\",\"amount\":\"10.00\"}")
                .at("/dispute/dispute_id")
                .asString();
        assertThat(forward(delivery("CUSTOMER.DISPUTE.CREATED", lostId), null).statusCode())
                .isEqualTo(200);
        await().atMost(Duration.ofSeconds(15))
                .untilAsserted(() -> assertThat(disputeStatus(lostId)).isEqualTo("OPEN"));
        mockPost("/_mock/disputes/" + lostId + "/advance?outcome=RESOLVED_BUYER_FAVOUR", "");
        assertThat(forward(delivery("CUSTOMER.DISPUTE.RESOLVED", lostId), null).statusCode())
                .isEqualTo(200);
        await().atMost(Duration.ofSeconds(15))
                .untilAsserted(() -> assertThat(disputeStatus(lostId)).isEqualTo("LOST"));
        assertThat(flowAmount("DISPUTE", lostId)).isEqualByComparingTo("10.00");
        assertThat(flowAmount("FEE", lostId + ":fee")).isEqualByComparingTo("15.00");
        assertThat(txnColumn(paidTxnNo, "refund_hold")).isEqualTo("0");

        // 对账：扣回 T1106 与争议费 T0114 合成一条 DISPUTE 明细，与上面两条流水对平；冻结 / 释放（P / D）不进批次
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        LocalDate day = today.minusDays(2);
        channel.settlement = d -> new SettlementBatchView(
                "paypal", d, channel.realFetch("paypal", today).lines());
        try {
            ReconcileAdminApi.ReconcileBatchView v = reconcile.runReconcile("paypal", day);
            assertThat(v.diffCount()).isZero();
            assertThat(jdbc.sql("SELECT COUNT(*) FROM settlement_line WHERE batch_id ="
                                    + " (SELECT id FROM settlement_batch WHERE provider = 'paypal' AND settle_date = ?)"
                                    + " AND type = 'DISPUTE' AND channel_ref = ?")
                            .param(day)
                            .param(lostId)
                            .query(Integer.class)
                            .single())
                    .isEqualTo(1);
            assertThat(jdbc.sql("SELECT reconciled FROM pay_flow WHERE provider = 'paypal' AND type = 'FEE'"
                                    + " AND channel_ref = ?")
                            .param(lostId + ":fee")
                            .query(Integer.class)
                            .single())
                    .isEqualTo(1);
        } finally {
            channel.reset();
        }
    }

    @Test
    @Order(8)
    void backfillPullsWebhookEventsAndDeduplicatesThem() {
        long before = count("SELECT COUNT(*) FROM channel_event WHERE provider = 'paypal'");
        compensation.backfill(Duration.ofHours(2));
        long after = count("SELECT COUNT(*) FROM channel_event WHERE provider = 'paypal'");
        // 未转发过的事件（如第 5 步的 capture 完成）由补拉补上；再拉一次不增加
        assertThat(after).isGreaterThan(before);
        compensation.backfill(Duration.ofHours(2));
        assertThat(count("SELECT COUNT(*) FROM channel_event WHERE provider = 'paypal'"))
                .isEqualTo(after);
    }

    /** 财务报表按支付方式拆分（iteration-4 #21 推后项）：PayPal 一行的收款、退款、手续费与拒付净额。 */
    @Test
    @Order(9)
    void financeReportSplitsByPaymentMethod() {
        LocalDate today = LocalDate.now(java.time.ZoneId.of("America/Los_Angeles"));
        var r = finance.paymentMethods(today.minusDays(1), today.plusDays(1));
        assertThat(r.totals())
                .filteredOn(x -> "paypal".equals(x.provider()))
                .singleElement()
                .satisfies(x -> {
                    assertThat(x.method()).isEqualTo("PAYPAL");
                    assertThat(x.payments()).isEqualTo(2);
                    assertThat(x.collected()).isEqualTo(Money.usd("115.00"));
                    assertThat(x.refunded()).isEqualTo(Money.usd("30.00"));
                    // 3.98 + 15.00 × 3.49% + 0.49 = 3.98 + 1.01，另加买家胜诉的争议费 15.00
                    assertThat(x.fees()).isEqualTo(Money.usd("19.99"));
                    // 卖家胜诉的争议只冻结、不记账；买家胜诉扣回 10.00
                    assertThat(x.disputes()).isEqualTo(Money.usd("10.00"));
                    assertThat(x.net()).isEqualTo(Money.usd("55.01"));
                });
        var csv = finance.exportCsv(
                com.yuanyuan.report.api.FinanceReportApi.ReportType.PAYMENT_METHOD,
                today.minusDays(1),
                today.plusDays(1),
                null);
        assertThat(csv.content()).startsWith("business_day,provider,method").contains("TOTAL,paypal,PAYPAL,2,115.00");
    }

    // ---------------------------------------------------------------- 工具

    WalletOrderStartView walletOrder(String requestId, String amount, long buyer) {
        return payments.createWalletOrder(new PaymentApi.CreateWalletOrderCommand(
                requestId, PaymentMethodType.PAYPAL, buyer, Money.usd(amount), null, null));
    }

    PaymentStartView start(String parent, String amount) {
        PayableToken t = signer.signed(new PayableToken(
                parent,
                PayerType.BUYER,
                BUYER,
                Money.usd(amount),
                "NORMAL",
                Instant.now().plus(Duration.ofMinutes(15)).truncatedTo(ChronoUnit.MILLIS),
                Instant.now().truncatedTo(ChronoUnit.MILLIS),
                null));
        return payments.startPayment(new PaymentApi.StartPaymentCommand(
                UUID.randomUUID().toString(),
                t,
                PaymentMethodType.PAYPAL,
                null,
                false,
                "203.0.113.9",
                "sess-pp",
                "self.vsmall.2c",
                null,
                null,
                null));
    }

    PaymentMethodPreviewView prepare(PaymentStartView s, String orderId) {
        return payments.preparePaymentMethod(new PaymentApi.PreparePaymentMethodCommand(
                BUYER, s.payNo(), s.txnNo(), orderId, null, "203.0.113.9", "sess-pp"));
    }

    PaymentConfirmView confirm(PaymentStartView s, String identity, String orderId) {
        String parent = jdbc.sql("SELECT parent_order_no FROM pay_order WHERE pay_no = ?")
                .param(s.payNo())
                .query(String.class)
                .single();
        RiskTicket t = signer.signed(new RiskTicket(
                parent, s.txnNo(), identity, "ALLOW", null, Instant.now().plusSeconds(300), null));
        return payments.confirmPayment(new PaymentApi.ConfirmPaymentCommand(
                BUYER, s.payNo(), s.txnNo(), orderId, t, "203.0.113.9", "sess-pp"));
    }

    void approve(String orderId, String outcome) {
        mockPost("/_mock/orders/" + orderId + "/approve?outcome=" + outcome, "");
    }

    /** 模拟服务最近一次某类型、资源 id（或争议号）匹配的投递（含原始请求头与请求体）。 */
    JsonNode delivery(String type, String resourceId) {
        JsonNode list = mockGet("/_mock/webhooks?full=1").get("deliveries");
        JsonNode hit = null;
        for (JsonNode d : list) {
            if (!type.equals(d.get("event_type").asString())) {
                continue;
            }
            JsonNode res = json.readTree(d.get("body").asString()).get("resource");
            String id = res.has("dispute_id")
                    ? res.get("dispute_id").asString()
                    : res.get("id").asString();
            if (resourceId.equals(id)) {
                hit = d;
            }
        }
        return hit;
    }

    HttpResponse<String> forward(JsonNode delivery, String bodyOverride) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/webhooks/paypal"));
        delivery.get("headers").properties().forEach(e -> {
            String k = e.getKey();
            if (!k.equalsIgnoreCase("Content-Length")) {
                b.header(k, e.getValue().asString());
            }
        });
        String body = bodyOverride != null ? bodyOverride : delivery.get("body").asString();
        return http.send(
                b.POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    String token() {
        try {
            HttpResponse<String> r = http.send(
                    HttpRequest.newBuilder(URI.create(mockBase() + "/v1/oauth2/token"))
                            .header(
                                    "Authorization",
                                    "Basic "
                                            + java.util.Base64.getEncoder()
                                                    .encodeToString(
                                                            "it-client:it-secret".getBytes(StandardCharsets.UTF_8)))
                            .header("Content-Type", "application/x-www-form-urlencoded")
                            .POST(HttpRequest.BodyPublishers.ofString("grant_type=client_credentials"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            return json.readTree(r.body()).get("access_token").asString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    JsonNode mockApi(String method, String path) {
        try {
            HttpResponse<String> r = http.send(
                    HttpRequest.newBuilder(URI.create(mockBase() + path))
                            .header("Authorization", "Bearer " + token())
                            .method(method, HttpRequest.BodyPublishers.noBody())
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            return json.readTree(r.body());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    JsonNode mockGet(String path) {
        try {
            return json.readTree(http.send(
                            HttpRequest.newBuilder(URI.create(mockBase() + path))
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.ofString())
                    .body());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    JsonNode mockPost(String path, String body) {
        try {
            HttpResponse<String> r = http.send(
                    HttpRequest.newBuilder(URI.create(mockBase() + path))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(body))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertThat(r.statusCode()).as(r.body()).isLessThan(300);
            return json.readTree(r.body());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    String txnColumn(String txnNo, String column) {
        return jdbc.sql("SELECT CAST(" + column + " AS CHAR) FROM pay_transaction WHERE txn_no = ?")
                .param(txnNo)
                .query(String.class)
                .single();
    }

    java.math.BigDecimal flowAmount(String type, String channelRef) {
        return jdbc.sql("SELECT amount FROM pay_flow WHERE provider = 'paypal' AND type = ? AND channel_ref = ?")
                .param(type)
                .param(channelRef)
                .query(java.math.BigDecimal.class)
                .optional()
                .orElse(null);
    }

    String disputeStatus(String disputeId) {
        return jdbc.sql("SELECT status FROM pay_dispute WHERE provider = 'paypal' AND channel_dispute_id = ?")
                .param(disputeId)
                .query(String.class)
                .optional()
                .orElse(null);
    }

    long count(String sql) {
        return jdbc.sql(sql).query(Long.class).single();
    }

    static void assertCode(org.assertj.core.api.ThrowableAssert.ThrowingCallable call, String code) {
        assertThatThrownBy(call)
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).code())
                .isEqualTo(code);
    }

    static String parent() {
        return "PP" + System.nanoTime();
    }

    static String uuid() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    }
}
