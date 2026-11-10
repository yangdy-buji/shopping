package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.yuanyuan.channel.tax.api.TaxProvider;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import com.yuanyuan.events.payment.DisputeClosed;
import com.yuanyuan.events.payment.DisputeOpened;
import com.yuanyuan.events.payment.EarlyFraudWarningReceived;
import com.yuanyuan.events.trade.OrderCancelRequested;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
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
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 拒付与早期欺诈预警全链路（迭代 4 切片 2；MySQL + Redis + stripe-mock v0.206.0 + Mailpit，真实 HTTP，交易 / 履约 / 售后 / 支付 / 结算 / 通知全部为真实实现）。
 * 唯一的替身是税务 SPI 的 reverse：测试订单是降级估算税，真实 Stripe Tax 没有可冲回的交易，用 @Primary 代理记录 reverse 调用，其余方法委托真实实现。
 *
 * <ol>
 *   <li>A 未出库收到拒付（自签 charge.dispute.created，含扣款与 $15 拒付费余额交易）→ 支付记拒付、暂停退款、DISPUTE 与拒付费流水 →
 *       履约发货单拦截（人工打单返回 DISPUTE_HOLD）、交易拒付暂停（付款后取消不可用）、凭证借 DISPUTE_HOLD / DISPUTE_FEE；重放 DUPLICATE；
 *       后台列表、证据草稿与经 stripe-mock 提交（提交记录）、接受拒付须双人复核（同一人复核 403）→ 败诉（charge.dispute.closed lost）→
 *       dispute_lost_amount、解除暂停、DISPUTE_LOSS + SALES_TAX_PAYABLE 冲回 = 按子单拆分的税、税务 reverse（幂等键 拒付号-1）、发货单仍拦截
 *   <li>C 先是发卡行问询（warning_needs_response：不扣款不暂停不发事件）→ 转正式拒付 → 早期欺诈预警（已有拒付，不取消、转人工）→
 *       胜诉（won，返还余额交易）→ DISPUTE_REVERSAL、解除发货拦截与交易暂停
 *   <li>E 未出库收到早期欺诈预警 → OrderCancelRequested(EARLY_FRAUD_WARNING) → 售后系统单拦截后经 stripe-mock 退款、子单关闭；
 *       D 已出库 → 不取消，订单日志 EFW_MANUAL_REVIEW；预警重放（同一事件 DUPLICATE、不同事件同一预警号）只处理一次
 *   <li>最后：DISPUTE_HOLD 科目余额为 0、当日分录借贷平衡
 * </ol>
 * 每个场景一个新买家（stripe-mock 指纹固定，避免付款风控计数影响后续场景）。
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.flyway.enabled=true", "management.server.port=0"})
@ActiveProfiles({"web", "test"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class DisputeChainIntegrationTest {

    static final String WEBHOOK_SECRET = "whsec_test_local_only";
    static final List<Object[]> REVERSALS = new CopyOnWriteArrayList<>();

    @SuppressWarnings("resource")
    static final GenericContainer<?> STRIPE_MOCK = new GenericContainer<>("stripe/stripe-mock:v0.206.0")
            .withExposedPorts(12111)
            .waitingFor(Wait.forListeningPort());

    @SuppressWarnings("resource")
    static final GenericContainer<?> MAILPIT = new GenericContainer<>("axllent/mailpit:v1.31.6")
            .withExposedPorts(1025, 8025)
            .waitingFor(Wait.forHttp("/livez").forPort(8025));

    @DynamicPropertySource
    static void externals(DynamicPropertyRegistry r) {
        STRIPE_MOCK.start();
        MAILPIT.start();
        r.add(
                "shop.channel.stripe.base-url",
                () -> "http://" + STRIPE_MOCK.getHost() + ":" + STRIPE_MOCK.getMappedPort(12111));
        r.add("shop.channel.stripe.api-key", () -> "sk_test_123");
        r.add("spring.mail.host", MAILPIT::getHost);
        r.add("spring.mail.port", () -> MAILPIT.getMappedPort(1025));
        r.add("shop.notification.ops-email", () -> "ops@example.test");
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

        /** 记录 reverse 调用（降级估算的订单没有真实税务交易可冲），其余委托真实实现。 */
        @Bean
        @Primary
        TaxProvider disputeChainTax(ApplicationContext ctx) {
            return (TaxProvider) Proxy.newProxyInstance(
                    TaxProvider.class.getClassLoader(), new Class<?>[] {TaxProvider.class}, (p, m, args) -> {
                        if ("reverse".equals(m.getName())) {
                            REVERSALS.add(args);
                            return null;
                        }
                        if (m.getDeclaringClass() == Object.class) {
                            return m.invoke(this, args);
                        }
                        Object real = ctx.getBeansOfType(TaxProvider.class).values().stream()
                                .filter(b -> !Proxy.isProxyClass(b.getClass()))
                                .findFirst()
                                .orElseThrow();
                        try {
                            return m.invoke(real, args);
                        } catch (InvocationTargetException e) {
                            throw e.getCause();
                        }
                    });
        }

        @Bean
        ChainEvents disputeChainEvents() {
            return new ChainEvents();
        }
    }

    static class ChainEvents {
        final List<DomainEvent> received = new CopyOnWriteArrayList<>();

        @RecordedAfterCommit
        public void on(DisputeOpened e) {
            received.add(e);
        }

        @RecordedAfterCommit
        public void on(DisputeClosed e) {
            received.add(e);
        }

        @RecordedAfterCommit
        public void on(EarlyFraudWarningReceived e) {
            received.add(e);
        }

        @RecordedAfterCommit
        public void on(OrderCancelRequested e) {
            received.add(e);
        }

        <T> List<T> of(Class<T> type) {
            return received.stream().filter(type::isInstance).map(type::cast).toList();
        }
    }

    @LocalServerPort
    int port;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    ChainEvents events;

    @Autowired
    com.yuanyuan.channel.payment.api.ChannelPaymentApi channelPayments;

    @Autowired
    com.yuanyuan.report.application.ConsistencyCheckService consistency;

    @Autowired
    ApplicationContext appContext;

    /** 场景 A 败诉取消的子单（最后核对账本借贷平衡与巡检）。 */
    String lostOrderNo;

    final JsonMapper json = JsonMapper.builder().build();
    final String tag = UUID.randomUUID().toString().substring(0, 6);
    Browser admin;
    long warehouse;
    String offer;

    /** 一个已付款订单。 */
    record Paid(Browser buyer, String orderNo, String parent, String pi, String charge, long cents) {}

    // ---------------------------------------------------------------- 0. 后台准备

    @Test
    @Order(0)
    void adminSetsUpCatalog() throws Exception {
        admin = new Browser();
        adminLogin(admin);
        warehouse = createWarehouse("DP" + tag, "Edison NJ " + tag, "NJ", "Edison", "08817", "America/New_York");
        String root = adminOk("POST", "/api/admin/v1/catalog/categories", Map.of("name", "Dispute " + tag))
                .get("id")
                .asString();
        String leaf = adminOk(
                        "POST",
                        "/api/admin/v1/catalog/categories",
                        Map.of("parentId", root, "name", "Lamps " + tag, "taxCode", "txcd_99999999"))
                .get("id")
                .asString();
        String brand = adminOk("POST", "/api/admin/v1/catalog/brands", Map.of("name", "Disputebrand " + tag))
                .get("id")
                .asString();
        String family = adminOk(
                        "POST",
                        "/api/admin/v1/product-library/families",
                        Map.of(
                                "categoryId",
                                leaf,
                                "brandId",
                                brand,
                                "name",
                                "Lamp " + tag,
                                "variantAttrIds",
                                List.of()))
                .get("id")
                .asString();
        offer = offer(family, "LMP", "Disputebrand Lamp " + tag);
        adminOk(
                "POST",
                "/api/admin/v1/prices/changes",
                Map.of(
                        "requestId", UUID.randomUUID().toString(),
                        "reason", "dispute chain",
                        "items",
                                List.of(Map.of(
                                        "offerId",
                                        offer,
                                        "type",
                                        "REGULAR",
                                        "amount",
                                        Map.of("amount", "50.00", "currency", "USD")))));
        inbound(warehouse, offer, 20);
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(adminOk("GET", "/api/admin/v1/offers/" + offer, null)
                                .get("status")
                                .asString())
                        .isEqualTo("ON_SHELF"));
        adminOk(
                "POST",
                "/api/admin/v1/fulfillment/freight-templates",
                json.readTree(
                        "{\"name\":\"Dispute flat " + tag + "\",\"deliveryBy\":\"PLATFORM\",\"chargeMode\":\"FIXED\","
                                + "\"isDefault\":true,\"rules\":[{\"serviceLevel\":\"STANDARD\",\"regionType\":\"ALL\","
                                + "\"undeliverable\":false,\"firstUnit\":\"1\",\"firstFee\":{\"amount\":\"6.99\",\"currency\":\"USD\"},"
                                + "\"priority\":10},{\"serviceLevel\":\"EXPEDITED\",\"regionType\":\"ALL\",\"undeliverable\":false,"
                                + "\"firstUnit\":\"1\",\"firstFee\":{\"amount\":\"14.99\",\"currency\":\"USD\"},\"priority\":10}]}"));
    }

    // ---------------------------------------------------------------- 1. 未出库拒付 → 拦截、暂停 → 败诉冲正

    @Test
    @Order(1)
    void unshippedDisputeHoldsShipmentAndLostDisputeReversesLedgerAndTax() throws Exception {
        Paid a = placeAndPay("dispute.a." + tag + "@example.test", "ctoken_dp_a");
        String deliveryNo = await().atMost(Duration.ofSeconds(20)).until(() -> deliveryOf(a.orderNo()), d -> d != null);
        // 付款后取消在拒付前可用
        assertThat(action(body(a.buyer().get("/api/buyer/v1/orders/" + a.orderNo())), "CANCEL_AFTER_PAY")
                        .get("enabled")
                        .asBoolean())
                .isTrue();

        String dp = "dp_" + tag + "a";
        String created = disputeEvent(
                "charge.dispute.created", dp, a, "needs_response", List.of(bt("txn_" + tag + "a1", -a.cents(), 1500)));
        HttpResponse<String> hook = webhook(created);
        assertThat(hook.statusCode()).as(hook.body()).isEqualTo(200);
        await().atMost(Duration.ofSeconds(30))
                .untilAsserted(() -> assertThat(events.of(DisputeOpened.class))
                        .anySatisfy(e -> assertThat(e.parentOrderNo()).isEqualTo(a.parent())));
        String disputeNo = disputeNo(dp);
        // 支付：拒付单 OPEN、暂停退款、扣款与拒付费流水
        Map<String, Object> d = jdbc.sql("SELECT status, reason, evidence_due_by FROM pay_dispute WHERE dispute_no = ?")
                .param(disputeNo)
                .query()
                .singleRow();
        assertThat(d.get("status")).isEqualTo("OPEN");
        assertThat(d.get("reason")).isEqualTo("fraudulent");
        assertThat(d.get("evidence_due_by")).isNotNull();
        assertThat(refundHold(a.parent())).isEqualTo(1);
        assertThat(flows(a.parent()))
                .containsEntry("DISPUTE:-1", money(a.cents()))
                .containsEntry("FEE:-1", new BigDecimal("15.00"));

        // 履约：未出库发货单拦截，人工打单被拒（DISPUTE_HOLD）
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(
                        () -> assertThat(jdbc.sql("SELECT dispute_hold FROM delivery_order WHERE delivery_no = ?")
                                        .param(deliveryNo)
                                        .query(String.class)
                                        .single())
                                .isEqualTo(disputeNo));
        JsonNode labeled =
                adminOk("POST", "/api/admin/v1/fulfillment/labels/batch", Map.of("deliveryNos", List.of(deliveryNo)));
        assertThat(labeled.get(0).get("success").asBoolean()).isFalse();
        assertThat(labeled.get(0).get("failReason").asString()).isEqualTo("DISPUTE_HOLD");
        JsonNode queue = adminOk("GET", "/api/admin/v1/fulfillment/deliveries?tab=DISPUTE_HOLD", null);
        assertThat(queue.get("items").toString()).contains(deliveryNo);

        // 交易：拒付台账与自动完成暂停；付款后取消不可用（与执行同一判定）
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(
                                jdbc.sql("SELECT status FROM trade_order_dispute WHERE order_no = ? AND dispute_no = ?")
                                        .params(a.orderNo(), disputeNo)
                                        .query(String.class)
                                        .single())
                        .isEqualTo("OPEN"));
        assertThat(holds(a.orderNo(), "DISPUTE")).isEqualTo(1);
        assertThat(action(body(a.buyer().get("/api/buyer/v1/orders/" + a.orderNo())), "CANCEL_AFTER_PAY")
                        .get("enabled")
                        .asBoolean())
                .isFalse();
        HttpResponse<String> cancel = a.buyer().post("/api/buyer/v1/orders/" + a.orderNo() + "/cancel", "{}");
        assertThat(cancel.statusCode()).isGreaterThanOrEqualTo(400);

        // 账本：拒付开立 = 借 DISPUTE_HOLD、DISPUTE_FEE
        await().atMost(Duration.ofSeconds(20)).ignoreExceptions().untilAsserted(() -> {
            JsonNode js =
                    adminOk("GET", "/api/admin/v1/settlement/ledger/journals?bizType=DISPUTE&bizNo=" + disputeNo, null);
            assertThat(posting(js, "DISPUTE_HOLD", "D")).isEqualByComparingTo(money(a.cents()));
            assertThat(posting(js, "DISPUTE_FEE", "D")).isEqualByComparingTo("15.00");
        });
        // 用户风控打标（变更 iteration-4 #133）：按付款买家记拒付风险事件
        long buyerA = jdbc.sql("SELECT user_id FROM trade_order WHERE order_no = ?")
                .param(a.orderNo())
                .query(Long.class)
                .single();
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(jdbc.sql(
                                        "SELECT COUNT(*) FROM chargeback_risk_event WHERE user_id = ? AND kind = 'DISPUTE'"
                                                + " AND ref_no = ?")
                                .params(buyerA, disputeNo)
                                .query(Long.class)
                                .single())
                        .isEqualTo(1L));
        // 运营邮件（含举证截止）
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(mails("ops@example.test"))
                        .anySatisfy(s -> assertThat(s).contains(disputeNo)));

        // 重放：DUPLICATE，不重复记流水
        HttpResponse<String> replay = webhook(created);
        assertThat(replay.statusCode()).isEqualTo(200);
        assertThat(replay.body()).contains("DUPLICATE");
        assertThat(events.of(DisputeOpened.class).stream()
                        .filter(e -> e.disputeNo().equals(disputeNo)))
                .hasSize(1);

        // 后台：列表、证据草稿、经 stripe-mock 提交、提交记录
        JsonNode list = adminOk("GET", "/api/admin/v1/payment/disputes?keyword=" + a.parent(), null);
        assertThat(list.get("items")).hasSize(1);
        assertThat(list.get("items").get(0).get("amount").get("amount").asString())
                .isEqualTo(money(a.cents()).toPlainString());
        HttpResponse<String> bad = admin.send(
                "PUT",
                "/api/admin/v1/payment/disputes/" + disputeNo + "/evidence",
                "{\"fields\":{\"card_number\":\"4242\"}}",
                true);
        assertThat(bad.statusCode()).isEqualTo(400);
        adminOk(
                "PUT",
                "/api/admin/v1/payment/disputes/" + disputeNo + "/evidence",
                Map.of(
                        "fields",
                        Map.of(
                                "product_description",
                                "Desk lamp " + tag,
                                "uncategorized_text",
                                "Order not shipped yet; shipment on hold.")));
        // 接受拒付须双人复核：同一人发起与复核 403
        adminOk("POST", "/api/admin/v1/payment/disputes/" + disputeNo + "/accept", Map.of("remark", "low value"));
        HttpResponse<String> self = admin.send(
                "POST", "/api/admin/v1/payment/disputes/" + disputeNo + "/accept/review", "{\"approved\":true}", true);
        assertThat(self.statusCode()).as(self.body()).isEqualTo(403);
        assertThat(self.body()).contains("PAY_DISPUTE_REVIEW_REQUIRED");
        assertThat(jdbc.sql(
                                "SELECT COUNT(*) FROM operation_log WHERE target_id = ? AND action LIKE 'payment:dispute:%'")
                        .param(disputeNo)
                        .query(Long.class)
                        .single())
                .isGreaterThanOrEqualTo(3);

        // 举证截止前 3 天提醒（变更 iteration-4 #132）：截止调到 2 天后，worker 任务发一次 DisputeEvidenceDue → 运营邮件；重跑不重复
        jdbc.sql(
                        "UPDATE pay_dispute SET evidence_due_by = DATE_ADD(UTC_TIMESTAMP(3), INTERVAL 2 DAY) WHERE dispute_no = ?")
                .param(disputeNo)
                .update();
        Object paymentJobs = appContext
                .getAutowireCapableBeanFactory()
                .createBean(Class.forName("com.yuanyuan.payment.application.PaymentJobs"));
        java.lang.reflect.Method remind = paymentJobs.getClass().getMethod("disputeEvidenceReminder");
        remind.setAccessible(true);
        remind.invoke(paymentJobs);
        remind.invoke(paymentJobs);
        assertThat(jdbc.sql("SELECT evidence_reminded_at FROM pay_dispute WHERE dispute_no = ?")
                        .param(disputeNo)
                        .query(java.time.LocalDateTime.class)
                        .optional())
                .isPresent();
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(mails("ops@example.test").stream()
                                .filter(m -> m.startsWith("Chargeback evidence due soon: " + disputeNo)))
                        .hasSize(1));
        // 生成证据草稿（变更 iteration-4 #134）：只补空字段，运营已填的 product_description / uncategorized_text 保留
        JsonNode assembled =
                adminOk("POST", "/api/admin/v1/payment/disputes/" + disputeNo + "/evidence/assemble", Map.of());
        List<String> filled = new ArrayList<>();
        assembled.get("filledFields").forEach(n -> filled.add(n.asString()));
        assertThat(filled)
                .contains("customer_name", "customer_email_address", "shipping_address", "refund_policy_disclosure")
                .doesNotContain("product_description", "uncategorized_text", "shipping_tracking_number");
        assertThat(assembled.get("unavailable").toString()).contains("customer_purchase_ip");
        JsonNode draft = assembled.get("detail").get("evidenceDraft");
        assertThat(draft.get("product_description").asString()).isEqualTo("Desk lamp " + tag);
        assertThat(draft.get("shipping_address").asString()).isNotBlank();
        // 覆盖模式：汇总结果覆盖同名字段（未出库：说明未发货）
        JsonNode over = adminOk(
                "POST",
                "/api/admin/v1/payment/disputes/" + disputeNo + "/evidence/assemble",
                Map.of("overwrite", true));
        assertThat(over.get("detail")
                        .get("evidenceDraft")
                        .get("uncategorized_text")
                        .asString())
                .contains(a.parent())
                .contains("No package has left the warehouse");
        assertThat(over.get("detail")
                        .get("evidenceDraft")
                        .get("product_description")
                        .asString())
                .contains("Disputebrand Lamp " + tag);
        assertThat(jdbc.sql(
                                "SELECT COUNT(*) FROM operation_log WHERE target_id = ? AND action = 'payment:dispute:evidence_assemble'")
                        .param(disputeNo)
                        .query(Long.class)
                        .single())
                .isEqualTo(2L);
        JsonNode submitted = adminOk("POST", "/api/admin/v1/payment/disputes/" + disputeNo + "/evidence/submit", null);
        assertThat(submitted.get("submissions")).hasSize(1);
        assertThat(submitted.get("submissions").get(0).get("status").asString()).isEqualTo("SENT");
        assertThat(submitted.get("dispute").get("evidenceSubmittedAt").isNull()).isFalse();
        // 提交后不可再改
        assertThat(admin.send(
                                "PUT",
                                "/api/admin/v1/payment/disputes/" + disputeNo + "/evidence",
                                "{\"fields\":{\"uncategorized_text\":\"x\"}}",
                                true)
                        .statusCode())
                .isEqualTo(409);
        // 败诉：被扣回、解除暂停、账本与税务冲回
        Map<String, Object> stockBefore = stockOf(offer, warehouse);
        jdbc.sql("UPDATE trade_order SET tax_estimated = 0 WHERE order_no = ?")
                .param(a.orderNo())
                .update();
        HttpResponse<String> lost = webhook(disputeEvent(
                "charge.dispute.closed", dp, a, "lost", List.of(bt("txn_" + tag + "a1", -a.cents(), 1500))));
        assertThat(lost.statusCode()).as(lost.body()).isEqualTo(200);
        await().atMost(Duration.ofSeconds(30))
                .untilAsserted(() -> assertThat(events.of(DisputeClosed.class)).anySatisfy(e -> {
                    assertThat(e.disputeNo()).isEqualTo(disputeNo);
                    assertThat(e.outcome()).isEqualTo("LOST");
                }));
        // 测试监听器在发布时（支付事务提交前）收到事件：按提交后的数据等待
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
            assertThat(refundHold(a.parent())).isZero();
            assertThat(jdbc.sql(
                                    "SELECT t.dispute_lost_amount FROM pay_transaction t JOIN pay_order o ON o.pay_no = t.pay_no"
                                            + " WHERE o.parent_order_no = ? AND t.status = 'SUCCEEDED'")
                            .param(a.parent())
                            .query(BigDecimal.class)
                            .single())
                    .isEqualByComparingTo(money(a.cents()));
        });
        Map<String, Object> order = jdbc.sql(
                        "SELECT tax_amount, regulatory_fee_amount FROM trade_order WHERE order_no = ?")
                .param(a.orderNo())
                .query()
                .singleRow();
        BigDecimal taxSide =
                ((BigDecimal) order.get("tax_amount")).add((BigDecimal) order.get("regulatory_fee_amount"));
        await().atMost(Duration.ofSeconds(20)).ignoreExceptions().untilAsserted(() -> {
            JsonNode js =
                    adminOk("GET", "/api/admin/v1/settlement/ledger/journals?bizType=DISPUTE&bizNo=" + disputeNo, null);
            assertThat(posting(js, "DISPUTE_HOLD", "C")).isEqualByComparingTo(money(a.cents()));
            assertThat(posting(js, "SALES_TAX_PAYABLE", "D")).isEqualByComparingTo(taxSide);
            assertThat(posting(js, "DISPUTE_LOSS", "D"))
                    .isEqualByComparingTo(money(a.cents()).subtract(taxSide));
        });
        await().atMost(Duration.ofSeconds(20)).ignoreExceptions().untilAsserted(() -> {
            Map<String, Object> td = jdbc.sql(
                            "SELECT status, amount, tax_amount FROM trade_order_dispute WHERE order_no = ? AND dispute_no = ?")
                    .params(a.orderNo(), disputeNo)
                    .query()
                    .singleRow();
            assertThat(td.get("status")).isEqualTo("LOST");
            assertThat((BigDecimal) td.get("amount")).isEqualByComparingTo(money(a.cents()));
            assertThat((BigDecimal) td.get("tax_amount")).isEqualByComparingTo(taxSide);
        });
        // 税务冲回：幂等键 拒付号-1，按行提交的税额之和 = 子单税额（州规定费用那份不提交）
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() ->
                        assertThat(REVERSALS).anySatisfy(r -> assertThat(r[1]).isEqualTo(disputeNo + "-1")));
        Object[] rev = REVERSALS.stream()
                .filter(r -> (disputeNo + "-1").equals(r[1]))
                .findFirst()
                .orElseThrow();
        assertThat(rev[0]).isEqualTo(a.orderNo());
        @SuppressWarnings("unchecked")
        List<TaxProvider.TaxReverseLine> lines = (List<TaxProvider.TaxReverseLine>) rev[2];
        assertThat(lines.stream().map(TaxProvider.TaxReverseLine::taxAmount).reduce(Money.zero(), Money::plus))
                .isEqualTo(Money.usd((BigDecimal) order.get("tax_amount")));
        // 交易暂停解除
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(holds(a.orderNo(), "DISPUTE")).isZero());
        // 败诉后未出库子单取消（变更 iteration-4 #130）：发货单拦截、库存回可售、子单 CLOSED（DISPUTE_LOST）、退款账本不动
        await().atMost(Duration.ofSeconds(30)).ignoreExceptions().untilAsserted(() -> {
            Map<String, Object> o = jdbc.sql(
                            "SELECT status, close_reason, refund_status, refunded_amount FROM trade_order WHERE order_no = ?")
                    .param(a.orderNo())
                    .query()
                    .singleRow();
            assertThat(o.get("status")).isEqualTo("CLOSED");
            assertThat(o.get("close_reason")).isEqualTo("DISPUTE_LOST");
            assertThat(o.get("refund_status")).isEqualTo("CHARGEBACK");
            assertThat((BigDecimal) o.get("refunded_amount")).isEqualByComparingTo("0");
        });
        assertThat(jdbc.sql("SELECT status FROM delivery_order WHERE delivery_no = ?")
                        .param(deliveryNo)
                        .query(String.class)
                        .single())
                .isEqualTo("INTERCEPTED");
        assertThat(jdbc.sql("SELECT COUNT(*) FROM order_log WHERE order_no = ? AND event = 'DISPUTE_LOST'")
                        .param(a.orderNo())
                        .query(Long.class)
                        .single())
                .isEqualTo(1L);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM order_refund_detail WHERE order_no = ?")
                        .param(a.orderNo())
                        .query(Long.class)
                        .single())
                .isZero();
        Map<String, Object> stockAfter = stockOf(offer, warehouse);
        assertThat((BigDecimal) stockAfter.get("available"))
                .isEqualByComparingTo(((BigDecimal) stockBefore.get("available")).add(BigDecimal.ONE));
        assertThat((BigDecimal) stockAfter.get("committed"))
                .isEqualByComparingTo(((BigDecimal) stockBefore.get("committed")).subtract(BigDecimal.ONE));
        assertThat(jdbc.sql("SELECT status FROM order_allocation WHERE order_no = ?")
                        .param(a.orderNo())
                        .query(String.class)
                        .list())
                .containsOnly("RELEASED");
        // 结算：合同负债冲到 DISPUTE_LOSS（借 DEFERRED_REVENUE 贷 DISPUTE_LOSS），余额为 0；拒付损失凭证不重复
        await().atMost(Duration.ofSeconds(20)).ignoreExceptions().untilAsserted(() -> {
            JsonNode rr =
                    adminOk("GET", "/api/admin/v1/settlement/ledger/revenue-recognition?orderNo=" + a.orderNo(), null);
            assertThat(new BigDecimal(rr.get("deferredBalance").get("amount").asString()))
                    .isEqualByComparingTo("0");
            JsonNode pay =
                    adminOk("GET", "/api/admin/v1/settlement/ledger/journals?bizType=PAY&bizNo=" + a.orderNo(), null);
            JsonNode cancelJs = adminOk(
                    "GET", "/api/admin/v1/settlement/ledger/journals?bizType=DISPUTE&bizNo=" + a.orderNo(), null);
            assertThat(posting(cancelJs, "DEFERRED_REVENUE", "D"))
                    .isGreaterThan(BigDecimal.ZERO)
                    .isEqualByComparingTo(posting(pay, "DEFERRED_REVENUE", "C"));
            assertThat(posting(cancelJs, "DISPUTE_LOSS", "C"))
                    .isEqualByComparingTo(posting(cancelJs, "DEFERRED_REVENUE", "D"));
        });
        // 买家订单详情：已取消、说明经发卡行退回
        JsonNode detail = body(a.buyer().get("/api/buyer/v1/orders/" + a.orderNo()));
        assertThat(detail.toString()).contains("DISPUTE_LOST");
        // 巡检：该子单零差异（组合 4 按“账本已退 + 拒付扣回 ≥ 实付”）
        consistency.run(LocalDate.now(ZoneId.of("America/Los_Angeles")));
        assertThat(jdbc.sql("SELECT COUNT(*) FROM consistency_diff WHERE order_no = ?")
                        .param(a.orderNo())
                        .query(Long.class)
                        .single())
                .isZero();
        lostOrderNo = a.orderNo();
        assertThat(jdbc.sql("SELECT status FROM pay_dispute WHERE dispute_no = ?")
                        .param(disputeNo)
                        .query(String.class)
                        .single())
                .isEqualTo("LOST");
    }

    // ---------------------------------------------------------------- 2. 问询 → 拒付 → 欺诈预警取消（退款暂停）→ 胜诉解除

    @Test
    @Order(2)
    void inquiryThenDisputeWithFraudWarningAndWonDisputeReleasesEverything() throws Exception {
        Paid c = placeAndPay("dispute.c." + tag + "@example.test", "ctoken_dp_c");
        String deliveryNo = await().atMost(Duration.ofSeconds(20)).until(() -> deliveryOf(c.orderNo()), d -> d != null);
        String dp = "dp_" + tag + "c";

        // 问询：只记录，不扣款不暂停
        HttpResponse<String> inquiry =
                webhook(disputeEvent("charge.dispute.created", dp, c, "warning_needs_response", List.of()));
        assertThat(inquiry.statusCode()).isEqualTo(200);
        await().atMost(Duration.ofSeconds(20))
                .ignoreExceptions()
                .untilAsserted(() -> assertThat(jdbc.sql("SELECT inquiry FROM pay_dispute WHERE channel_dispute_id = ?")
                                .param(dp)
                                .query(Integer.class)
                                .single())
                        .isEqualTo(1));
        assertThat(refundHold(c.parent())).isZero();
        assertThat(flows(c.parent())).doesNotContainKey("DISPUTE:-1");
        assertThat(events.of(DisputeOpened.class).stream()
                        .filter(e -> e.parentOrderNo().equals(c.parent())))
                .isEmpty();

        // 转正式拒付
        webhook(disputeEvent(
                "charge.dispute.updated", dp, c, "needs_response", List.of(bt("txn_" + tag + "c1", -c.cents(), 1500))));
        await().atMost(Duration.ofSeconds(30))
                .ignoreExceptions()
                .untilAsserted(() -> assertThat(events.of(DisputeOpened.class))
                        .anySatisfy(e -> assertThat(e.parentOrderNo()).isEqualTo(c.parent())));
        String disputeNo = disputeNo(dp);
        await().atMost(Duration.ofSeconds(20))
                .ignoreExceptions()
                .untilAsserted(
                        () -> assertThat(jdbc.sql("SELECT dispute_hold FROM delivery_order WHERE delivery_no = ?")
                                        .param(deliveryNo)
                                        .query(String.class)
                                        .single())
                                .isEqualTo(disputeNo));

        // 早期欺诈预警：子单已有进行中的拒付（钱已由拒付扣回）→ 不取消、不退款，转人工复核
        String warning = "issfr_" + tag + "c";
        HttpResponse<String> efw = webhook(efwEvent(warning, c));
        assertThat(efw.statusCode()).as(efw.body()).isEqualTo(200);
        await().atMost(Duration.ofSeconds(30))
                .ignoreExceptions()
                .untilAsserted(() -> assertThat(jdbc.sql(
                                        "SELECT COUNT(*) FROM order_log WHERE order_no = ? AND event = 'EFW_MANUAL_REVIEW'")
                                .param(c.orderNo())
                                .query(Long.class)
                                .single())
                        .isEqualTo(1L));
        assertThat(events.of(OrderCancelRequested.class).stream()
                        .filter(e -> e.orderNo().equals(c.orderNo())))
                .isEmpty();

        // 胜诉：返还余额交易 → DISPUTE_REVERSAL，解除发货拦截与交易暂停，恢复自动打单
        webhook(disputeEvent(
                "charge.dispute.closed",
                dp,
                c,
                "won",
                List.of(bt("txn_" + tag + "c1", -c.cents(), 1500), bt("txn_" + tag + "c2", c.cents(), 0))));
        await().atMost(Duration.ofSeconds(30))
                .ignoreExceptions()
                .untilAsserted(() -> assertThat(events.of(DisputeClosed.class)).anySatisfy(e -> {
                    assertThat(e.disputeNo()).isEqualTo(disputeNo);
                    assertThat(e.outcome()).isEqualTo("WON");
                }));
        await().atMost(Duration.ofSeconds(20))
                .ignoreExceptions()
                .untilAsserted(
                        () -> assertThat(flows(c.parent())).containsEntry("DISPUTE_REVERSAL:1", money(c.cents())));
        await().atMost(Duration.ofSeconds(20))
                .ignoreExceptions()
                .untilAsserted(
                        () -> assertThat(jdbc.sql("SELECT dispute_hold FROM delivery_order WHERE delivery_no = ?")
                                        .param(deliveryNo)
                                        .query(String.class)
                                        .optional()
                                        .orElse(null))
                                .isNull());
        assertThat(jdbc.sql("SELECT status FROM trade_order_dispute WHERE order_no = ? AND dispute_no = ?")
                        .params(c.orderNo(), disputeNo)
                        .query(String.class)
                        .single())
                .isEqualTo("WON");
        assertThat(jdbc.sql("SELECT dispute_hold FROM delivery_order WHERE delivery_no = ?")
                        .param(deliveryNo)
                        .query(String.class)
                        .optional()
                        .orElse(null))
                .isNull();
        assertThat(holds(c.orderNo(), "DISPUTE")).isZero();
        assertThat(refundHold(c.parent())).isZero();
        // 胜诉不记损失、不冲税
        assertThat(REVERSALS).noneSatisfy(r -> assertThat(String.valueOf(r[1])).startsWith(disputeNo));
    }

    // ---------------------------------------------------------------- 3. 已出库的欺诈预警转人工

    @Test
    @Order(3)
    void fraudWarningCancelsUnshippedOrderAndShippedOrderGoesToManualReview() throws Exception {
        // 未出库：系统取消请求 → 售后系统单先拦截再经 stripe-mock 退款 → 子单关闭
        Paid e1 = placeAndPay("dispute.e." + tag + "@example.test", "ctoken_dp_e");
        HttpResponse<String> efwE = webhook(efwEvent("issfr_" + tag + "e", e1));
        assertThat(efwE.statusCode()).as(efwE.body()).isEqualTo(200);
        await().atMost(Duration.ofSeconds(30))
                .untilAsserted(() -> assertThat(events.of(OrderCancelRequested.class))
                        .anySatisfy(e -> {
                            assertThat(e.orderNo()).isEqualTo(e1.orderNo());
                            assertThat(e.reason()).isEqualTo("EARLY_FRAUD_WARNING");
                        }));
        await().atMost(Duration.ofSeconds(30)).ignoreExceptions().untilAsserted(() -> {
            Map<String, Object> as = jdbc.sql("SELECT status, system_trigger FROM aftersale_order WHERE order_no = ?")
                    .param(e1.orderNo())
                    .query()
                    .singleRow();
            assertThat(as.get("system_trigger")).isEqualTo("EARLY_FRAUD_WARNING");
            assertThat(as.get("status")).isEqualTo("REFUNDED");
            assertThat(jdbc.sql("SELECT status FROM trade_order WHERE order_no = ?")
                            .param(e1.orderNo())
                            .query(String.class)
                            .single())
                    .isEqualTo("CLOSED");
        });

        Paid s = placeAndPay("dispute.d." + tag + "@example.test", "ctoken_dp_d");
        // 模拟已出库（出库与发货链路由履约测试覆盖）
        jdbc.sql("UPDATE trade_order SET outbound_at = UTC_TIMESTAMP(3) WHERE order_no = ?")
                .param(s.orderNo())
                .update();
        String warning = "issfr_" + tag + "d";
        String efwPayload = efwEvent(warning, s);
        assertThat(webhook(efwPayload).statusCode()).isEqualTo(200);
        assertThat(webhook(efwPayload).body()).contains("DUPLICATE");
        // 不同事件号、同一预警号（如补拉）也只处理一次
        assertThat(webhook(efwEvent(warning, s)).statusCode()).isEqualTo(200);
        await().atMost(Duration.ofSeconds(30))
                .untilAsserted(() -> assertThat(jdbc.sql(
                                        "SELECT COUNT(*) FROM order_log WHERE order_no = ? AND event = 'EFW_MANUAL_REVIEW'")
                                .param(s.orderNo())
                                .query(Long.class)
                                .single())
                        .isEqualTo(1L));
        assertThat(events.of(EarlyFraudWarningReceived.class).stream()
                        .filter(e -> e.warningId().equals(warning)))
                .hasSize(1);
        assertThat(events.of(OrderCancelRequested.class).stream()
                        .filter(e -> e.orderNo().equals(s.orderNo())))
                .isEmpty();
        assertThat(jdbc.sql("SELECT cancel_request_no FROM trade_order WHERE order_no = ?")
                        .param(s.orderNo())
                        .query(String.class)
                        .optional()
                        .orElse(null))
                .isNull();
    }

    // ---------------------------------------------------------------- 4. 账本

    @Test
    @Order(4)
    void channelDisputeCallsMatchStripeMock() {
        // 渠道层调用形态（stripe-mock 按 OpenAPI 校验参数）：查询、暂存证据（submit = false）、接受拒付
        var q = channelPayments.queryDispute("stripe", "dp_" + tag + "q");
        assertThat(q.channelDisputeId()).isNotBlank();
        assertThat(q.amount()).isNotNull();
        var saved = channelPayments.submitDisputeEvidence(
                new com.yuanyuan.channel.payment.api.ChannelPaymentApi.DisputeEvidenceCommand(
                        "stripe",
                        "dp_" + tag + "q",
                        "DE" + tag,
                        Map.of(
                                "uncategorized_text",
                                "note",
                                "shipping_tracking_number",
                                "1Z999",
                                "not_a_field",
                                "dropped"),
                        false));
        assertThat(saved.status()).isNotBlank();
        assertThat(channelPayments.acceptDispute("stripe", "dp_" + tag + "q").channelDisputeId())
                .isNotBlank();
    }

    @Test
    @Order(5)
    void disputeHoldClearsAndLedgerBalances() throws Exception {
        JsonNode balances = adminOk("GET", "/api/admin/v1/settlement/ledger/balances?accountPrefix=DISPUTE_HOLD", null);
        BigDecimal total = BigDecimal.ZERO;
        for (JsonNode b : balances) {
            total = total.add(new BigDecimal(b.get("balance").get("amount").asString()));
        }
        assertThat(total).isEqualByComparingTo("0");
        String today = LocalDate.now(ZoneId.of("America/Los_Angeles")).toString();
        adminOk("GET", "/api/admin/v1/settlement/ledger/daily-summary?businessDay=" + today, null);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM channel_event WHERE process_status = 'FAILED'")
                        .query(Long.class)
                        .single())
                .isZero();
    }

    // ---------------------------------------------------------------- 工具

    static Map<String, Object> bt(String id, long amount, long fee) {
        Map<String, Object> m = new HashMap<>();
        m.put("id", id);
        m.put("object", "balance_transaction");
        m.put("amount", amount);
        m.put("fee", fee);
        m.put("currency", "usd");
        return m;
    }

    String disputeEvent(String type, String disputeId, Paid p, String status, List<Map<String, Object>> bts) {
        Map<String, Object> obj = new HashMap<>();
        obj.put("id", disputeId);
        obj.put("object", "dispute");
        obj.put("amount", p.cents());
        obj.put("currency", "usd");
        obj.put("charge", p.charge());
        obj.put("payment_intent", p.pi());
        obj.put("reason", "fraudulent");
        obj.put("status", status);
        obj.put(
                "evidence_details",
                Map.of("due_by", Instant.now().plus(Duration.ofDays(7)).getEpochSecond()));
        obj.put("balance_transactions", bts);
        return event(type, obj);
    }

    String efwEvent(String warningId, Paid p) {
        Map<String, Object> obj = new HashMap<>();
        obj.put("id", warningId);
        obj.put("object", "radar.early_fraud_warning");
        obj.put("charge", p.charge());
        obj.put("payment_intent", p.pi());
        obj.put("fraud_type", "made_with_stolen_card");
        obj.put("actionable", true);
        return event("radar.early_fraud_warning.created", obj);
    }

    String event(String type, Map<String, Object> obj) {
        Map<String, Object> evt = new HashMap<>();
        evt.put("id", "evt_" + UUID.randomUUID());
        evt.put("object", "event");
        evt.put("type", type);
        evt.put("created", Instant.now().getEpochSecond());
        evt.put("data", Map.of("object", obj));
        return json.writeValueAsString(evt);
    }

    static BigDecimal money(long cents) {
        return BigDecimal.valueOf(cents).movePointLeft(2);
    }

    static BigDecimal posting(JsonNode journals, String account, String dir) {
        BigDecimal sum = BigDecimal.ZERO;
        for (JsonNode j : journals) {
            for (JsonNode p : j.get("postings")) {
                if (account.equals(p.get("accountCode").asString())
                        && dir.equals(p.get("direction").asString())) {
                    sum = sum.add(new BigDecimal(p.get("amount").get("amount").asString()));
                }
            }
        }
        return sum;
    }

    /** 测试监听器在发布时（支付事务提交前）就收到事件，按提交后的行等待。 */
    String disputeNo(String channelDisputeId) {
        return await().atMost(Duration.ofSeconds(20))
                .until(
                        () -> jdbc.sql(
                                        "SELECT dispute_no FROM pay_dispute WHERE channel_dispute_id = ? AND inquiry = 0")
                                .param(channelDisputeId)
                                .query(String.class)
                                .optional()
                                .orElse(null),
                        n -> n != null);
    }

    int refundHold(String parent) {
        return jdbc.sql("SELECT t.refund_hold FROM pay_transaction t JOIN pay_order o ON o.pay_no = t.pay_no"
                        + " WHERE o.parent_order_no = ? AND t.status = 'SUCCEEDED'")
                .param(parent)
                .query(Integer.class)
                .single();
    }

    /** pay_flow 按“类型:方向”汇总。 */
    Map<String, BigDecimal> flows(String parent) {
        Map<String, BigDecimal> out = new HashMap<>();
        jdbc.sql("SELECT f.type, f.direction, f.amount FROM pay_flow f JOIN pay_order o ON o.pay_no = f.pay_no"
                        + " WHERE o.parent_order_no = ?")
                .param(parent)
                .query((rs, i) -> {
                    out.merge(rs.getString(1) + ":" + rs.getInt(2), rs.getBigDecimal(3), BigDecimal::add);
                    return null;
                })
                .list();
        return out;
    }

    Map<String, Object> stockOf(String offerId, long warehouseId) {
        return jdbc.sql("SELECT available, committed FROM stock WHERE offer_id = ? AND warehouse_id = ?")
                .params(Long.parseLong(offerId), warehouseId)
                .query()
                .singleRow();
    }

    int holds(String orderNo, String reason) {
        return jdbc.sql("SELECT COUNT(*) FROM auto_complete_hold WHERE order_no = ? AND reason = ?")
                .params(orderNo, reason)
                .query(Integer.class)
                .single();
    }

    String deliveryOf(String orderNo) {
        return jdbc.sql("SELECT delivery_no FROM delivery_order WHERE order_no = ? ORDER BY id LIMIT 1")
                .param(orderNo)
                .query(String.class)
                .optional()
                .orElse(null);
    }

    Paid placeAndPay(String email, String confirmationToken) throws Exception {
        Browser buyer = new Browser();
        login(buyer, email);
        String addressId = createAddress(buyer);
        HttpResponse<String> add =
                buyer.post("/api/buyer/v1/cart/items", "{\"offerId\":\"" + offer + "\",\"quantity\":\"1\"}");
        assertThat(add.statusCode()).as(add.body()).isEqualTo(200);
        JsonNode cart = body(buyer.get("/api/buyer/v1/cart"));
        List<String> ids = new ArrayList<>();
        cart.get("components").forEach(c -> {
            if ("line".equals(c.get("type").asString())) {
                ids.add("\"" + c.get("data").get("cartItemId").asString() + "\"");
            }
        });
        HttpResponse<String> created = buyer.post(
                "/api/buyer/v1/checkout/sessions",
                "{\"source\":\"FROM_CART\",\"cartItemIds\":[" + String.join(",", ids) + "],\"addressId\":\"" + addressId
                        + "\"}");
        assertThat(created.statusCode()).as(created.body()).isEqualTo(200);
        JsonNode page = body(created);
        String sid = page.get("sid").asString();
        JsonNode comps = page.get("components");
        String token = comps.get("submitBar").get("data").get("submitToken").asString();
        String pay =
                comps.get("summary").get("data").get("payAmount").get("amount").asString();
        HttpResponse<String> r = buyer.post(
                "/api/buyer/v1/checkout/sessions/" + sid + "/submit",
                "{\"expectVersion\":" + page.get("version").asLong() + ",\"submitToken\":\"" + token
                        + "\",\"expectedPayAmount\":{\"amount\":\"" + pay + "\",\"currency\":\"USD\"},"
                        + "\"paymentMethod\":{\"methodType\":\"CARD\",\"confirmationRef\":\"" + confirmationToken
                        + "\"}}");
        assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
        String parent = body(r).get("parentOrderNo").asString();
        String orderNo = body(r).get("orderNos").get(0).asString();
        long cents = new BigDecimal(pay).movePointRight(2).longValueExact();
        String pi = paymentIntentOf(parent);
        String charge = "ch_" + tag + confirmationToken;
        HttpResponse<String> hook = webhook("{\"id\":\"evt_" + UUID.randomUUID() + "\",\"object\":\"event\","
                + "\"type\":\"payment_intent.succeeded\",\"created\":"
                + Instant.now().getEpochSecond()
                + ",\"data\":{\"object\":{\"id\":\"" + pi + "\",\"object\":\"payment_intent\",\"amount\":" + cents
                + ",\"amount_received\":" + cents
                + ",\"currency\":\"usd\",\"status\":\"succeeded\",\"latest_charge\":\""
                + charge + "\",\"metadata\":{}}}}");
        assertThat(hook.statusCode()).as(hook.body()).isEqualTo(200);
        await().atMost(Duration.ofSeconds(30))
                .untilAsserted(() -> assertThat(jdbc.sql("SELECT status FROM trade_order WHERE order_no = ?")
                                .param(orderNo)
                                .query(String.class)
                                .single())
                        .isEqualTo("WAIT_SHIP"));
        return new Paid(buyer, orderNo, parent, pi, charge, cents);
    }

    static JsonNode action(JsonNode detail, String code) {
        for (JsonNode a : detail.get("actions")) {
            if (code.equals(a.get("code").asString())) {
                return a;
            }
        }
        throw new AssertionError("no action " + code + " in " + detail.get("actions"));
    }

    String offer(String family, String sku, String title) throws Exception {
        Map<String, Object> product = new HashMap<>();
        product.put("requestId", "dp-" + tag + "-" + sku);
        product.put("familyId", family);
        product.put("type", "GOODS");
        product.put("modelNumber", "DP-" + tag + "-" + sku);
        product.put("title", title);
        product.put("variantAttrs", List.of());
        product.put("attrs", List.of());
        product.put("weightLb", 3);
        product.put("mainImage", "http://localhost:9100/shop-media/product/" + sku + ".jpg");
        String productId = adminOk("POST", "/api/admin/v1/product-library/products", product)
                .get("productId")
                .asString();
        Map<String, Object> o = new HashMap<>();
        o.put("sellerSku", "DP-" + tag + "-" + sku);
        o.put("productId", productId);
        o.put("fulfillmentType", "PHYSICAL");
        o.put(
                "returnPolicy",
                Map.of("returnable", true, "returnDays", 30, "buyerPaysReturnShipping", true, "policyVersion", "v1"));
        o.put("publishIntent", true);
        String offerId =
                adminOk("POST", "/api/admin/v1/offers", o).get("offerId").asString();
        await().atMost(Duration.ofSeconds(20))
                .until(() -> jdbc.sql("SELECT COUNT(*) FROM stock WHERE offer_id = ?")
                                .param(Long.parseLong(offerId))
                                .query(Long.class)
                                .single()
                        > 0);
        adminOk("POST", "/api/admin/v1/product-reviews/offers/" + offerId + "/content-review", Map.of("approve", true));
        return offerId;
    }

    long createWarehouse(String code, String name, String state, String city, String zip, String tz) throws Exception {
        JsonNode r = adminOk(
                "POST",
                "/api/admin/v1/inventory/warehouses",
                json.readTree("{\"code\":\"" + code + "\",\"name\":\"" + name
                        + "\",\"type\":\"SELF_OPERATED\",\"operatorType\":\"PLATFORM\",\"line1\":\"1 Main St\",\"city\":\""
                        + city + "\",\"state\":\"" + state + "\",\"postalCode\":\"" + zip + "\",\"timezone\":\"" + tz
                        + "\",\"cutoffTime\":\"14:00\",\"handlingDays\":1,\"capabilities\":[],\"priority\":1}"));
        return Long.parseLong(r.get("warehouseId").asString());
    }

    void inbound(long warehouseId, String offerId, int qty) throws Exception {
        String no = adminOk(
                        "POST",
                        "/api/admin/v1/inventory/adjustments",
                        Map.of(
                                "requestId", UUID.randomUUID().toString(),
                                "warehouseId", String.valueOf(warehouseId),
                                "type", "INBOUND",
                                "supplierName", "Dispute Supplier",
                                "lines",
                                        List.of(Map.of(
                                                "offerId",
                                                offerId,
                                                "quantity",
                                                String.valueOf(qty),
                                                "unitCost",
                                                "15.00"))))
                .get("adjustmentNo")
                .asString();
        adminOk("POST", "/api/admin/v1/inventory/adjustments/" + no + "/confirm", null);
    }

    void adminLogin(Browser b) throws Exception {
        JsonNode first = body(b.post(
                "/api/admin/v1/auth/login",
                "{\"email\":\"admin@example.test\",\"password\":\"Test-Admin-Password-1\"}"));
        HttpResponse<String> enrolled = b.post(
                "/api/admin/v1/auth/mfa/enroll",
                "{\"enrollToken\":\"" + first.get("enrollToken").asString() + "\",\"totp\":\""
                        + AccountFlowIntegrationTest.totp(
                                first.get("totpSecret").asString(), 0) + "\"}");
        assertThat(enrolled.statusCode()).as(enrolled.body()).isEqualTo(200);
    }

    JsonNode adminOk(String method, String path, Object payload) throws Exception {
        String text = payload == null ? null : json.writeValueAsString(payload);
        HttpResponse<String> r = admin.send(method, path, text, !"GET".equals(method));
        assertThat(r.statusCode()).as(method + " " + path + " → " + r.body()).isBetween(200, 299);
        return r.body().isEmpty() ? null : json.readTree(r.body());
    }

    String login(Browser b, String email) throws Exception {
        HttpResponse<String> sent = b.post("/api/buyer/v1/auth/otp/send", "{\"email\":\"" + email + "\"}");
        assertThat(sent.statusCode()).as(sent.body()).isEqualTo(200);
        String challengeId = body(sent).get("challengeId").asString();
        String code = await().atMost(Duration.ofSeconds(20))
                .until(
                        () -> mails(email).stream()
                                .map(s -> {
                                    Matcher mm = Pattern.compile("(\\d{6})").matcher(s);
                                    return mm.find() ? mm.group(1) : null;
                                })
                                .filter(c -> c != null)
                                .findFirst()
                                .orElse(null),
                        c -> c != null);
        HttpResponse<String> verified = b.post(
                "/api/buyer/v1/auth/otp/verify",
                "{\"challengeId\":\"" + challengeId + "\",\"email\":\"" + email + "\",\"code\":\"" + code + "\"}");
        assertThat(verified.statusCode()).as(verified.body()).isEqualTo(200);
        return body(verified).get("userId").asString();
    }

    String createAddress(Browser b) throws Exception {
        HttpResponse<String> r = b.post(
                "/api/buyer/v1/addresses",
                "{\"address\":{\"receiverName\":\"Dispute Buyer\",\"phone\":\"+13035550100\",\"country\":\"US\","
                        + "\"region\":\"CO\",\"city\":\"Denver\",\"line1\":\"1600 Glenarm Pl\",\"postalCode\":\"80202\"},"
                        + "\"verified\":false}");
        assertThat(r.statusCode()).as(r.body()).isEqualTo(201);
        return body(r).get("id").asString();
    }

    List<String> mails(String to) throws Exception {
        String q = URLEncoder.encode("to:\"" + to + "\"", StandardCharsets.UTF_8);
        HttpResponse<String> r = HttpClient.newHttpClient()
                .send(
                        HttpRequest.newBuilder(URI.create("http://" + MAILPIT.getHost() + ":"
                                        + MAILPIT.getMappedPort(8025) + "/api/v1/search?query=" + q))
                                .GET()
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
        List<String> out = new ArrayList<>();
        for (JsonNode m : json.readTree(r.body()).path("messages")) {
            out.add(m.get("Subject").asString());
        }
        return out;
    }

    String paymentIntentOf(String parent) {
        return jdbc.sql("SELECT t.channel_payment_id FROM pay_transaction t JOIN pay_order o ON o.pay_no = t.pay_no"
                        + " WHERE o.parent_order_no = ? ORDER BY t.attempt_no DESC LIMIT 1")
                .param(parent)
                .query(String.class)
                .single();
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

    JsonNode body(HttpResponse<String> r) {
        return json.readTree(r.body());
    }

    /** 一个浏览器：独立 Cookie 存储，自动带 XSRF 请求头。 */
    class Browser {
        final CookieManager cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        final HttpClient http = HttpClient.newBuilder()
                .cookieHandler(cookies)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();

        HttpResponse<String> get(String path) throws Exception {
            return send("GET", path, null, false);
        }

        HttpResponse<String> post(String path, String body) throws Exception {
            return send("POST", path, body, true);
        }

        HttpResponse<String> send(String method, String path, String body, boolean withCsrf) throws Exception {
            if (cookie("XSRF-TOKEN") == null) {
                http.send(
                        HttpRequest.newBuilder(uri("/api/buyer/v1/auth/providers"))
                                .GET()
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
                http.send(
                        HttpRequest.newBuilder(uri("/api/admin/v1/session"))
                                .GET()
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
            }
            HttpRequest.Builder b = HttpRequest.newBuilder(uri(path))
                    .header("Content-Type", "application/json")
                    .header("User-Agent", "Mozilla/5.0 (Macintosh; Intel Mac OS X 14_5) Chrome/130.0 Safari/537.36")
                    .method(
                            method,
                            body == null
                                    ? HttpRequest.BodyPublishers.noBody()
                                    : HttpRequest.BodyPublishers.ofString(body));
            if (withCsrf) {
                b.header("X-XSRF-TOKEN", cookie("XSRF-TOKEN"));
            }
            return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
        }

        String cookie(String name) {
            return cookies.getCookieStore().getCookies().stream()
                    .filter(c -> c.getName().equals(name) && !c.getValue().isEmpty())
                    .map(java.net.HttpCookie::getValue)
                    .findFirst()
                    .orElse(null);
        }

        URI uri(String path) {
            return URI.create("http://localhost:" + port + path);
        }
    }
}
