package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.events.aftersale.AftersaleRefunded;
import com.yuanyuan.events.fulfillment.ReturnShipmentSigned;
import com.yuanyuan.events.payment.RefundSucceeded;
import com.yuanyuan.events.trade.OrderCancelRequested;
import com.yuanyuan.events.trade.OrderClosed;
import com.yuanyuan.fulfillment.api.FulfillmentApi;
import com.yuanyuan.inventory.api.StockApi;
import com.yuanyuan.payment.api.PaymentApi;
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
import java.time.LocalDateTime;
import java.time.ZoneOffset;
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
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 售后退出标准链路（MySQL + Redis + stripe-mock v0.206.0 + Mailpit，真实 HTTP）：交易、库存、支付、商品、价格为真实实现；
 * 履约的拦截、暂停与退货面单用 {@link AftersaleTestDoubles.Fulfillment} 包装真实实现以控制结果（建履约单、运费与预计送达仍走真实实现），
 * 交易 TradeInternalApi（切片 4）与履约为真实实现，客服工单为真实实现（切片 5）。
 *
 * <ol>
 *   <li>后台建仓、商品、设价、入库、固定运费；买家 OTP 登录、下单，经 stripe-mock + 自签 payment_intent.succeeded 支付
 *   <li>冷静期内一键取消：订单页可执行操作 CANCEL_AFTER_PAY（截止 = 冷静期末）→ 交易发 OrderCancelRequested → 售后系统单先拦截 →
 *       经 stripe-mock 原路退款（同步成功）→ 退款成功；子单关闭（ALL_REFUNDED、refund_status = FULL）、库存释放、支付单已退 = 实付；
 *       自签 refund.updated webhook 重放不重复退款
 *   <li>美式退货到仓退款：模拟出库与签收 → 买家资格查询与申请（政策内自动批准、预付面单）→ 下载退货标签 → 退货签收 → 后台异常队列、
 *       退款试算与验收（可二次销售）→ stripe-mock 退款 → 退货入库回补可售
 * </ol>
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.flyway.enabled=true", "management.server.port=0"})
@ActiveProfiles({"web", "test"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class AftersaleChainIntegrationTest {

    static final String WEBHOOK_SECRET = "whsec_test_local_only";
    static final String BUYER_EMAIL = "aftersale.buyer@example.test";
    static final AftersaleTestDoubles.Fulfillment FULFILLMENT = new AftersaleTestDoubles.Fulfillment();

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
        @Primary
        FulfillmentApi aftersaleChainFulfillment(ApplicationContext ctx) {
            return FULFILLMENT.create(AftersaleTestDoubles.real(ctx, FulfillmentApi.class));
        }

        @Bean
        ChainEvents aftersaleChainEvents() {
            return new ChainEvents();
        }
    }

    static class ChainEvents {
        final List<DomainEvent> received = new CopyOnWriteArrayList<>();

        @RecordedAfterCommit
        public void on(OrderCancelRequested e) {
            received.add(e);
        }

        @RecordedAfterCommit
        public void on(RefundSucceeded e) {
            received.add(e);
        }

        @RecordedAfterCommit
        public void on(AftersaleRefunded e) {
            received.add(e);
        }

        @RecordedAfterCommit
        public void on(OrderClosed e) {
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
    ApplicationContext ctx;

    @Autowired
    TransactionTemplate tx;

    @Autowired
    ApplicationEventPublisher publisher;

    @Autowired
    StockApi stockApi;

    final JsonMapper json = JsonMapper.builder().build();
    final String tag = UUID.randomUUID().toString().substring(0, 6);
    Browser admin;
    Browser buyer;
    String addressId;
    long warehouse;
    String offer;

    // ---------------------------------------------------------------- 0. 后台准备

    @Test
    @Order(0)
    void adminSetsUpWarehouseProductPriceStockAndFreight() throws Exception {
        assertThat(ctx.getBeansOfType(PaymentApi.class).values())
                .allSatisfy(b -> assertThat(b.getClass().getName()).doesNotContain("Proxy"));
        admin = new Browser();
        adminLogin(admin);
        warehouse = createWarehouse("AF" + tag, "Edison NJ " + tag, "NJ", "Edison", "08817", "America/New_York");
        String root = adminOk("POST", "/api/admin/v1/catalog/categories", Map.of("name", "Kitchen " + tag))
                .get("id")
                .asString();
        String leaf = adminOk(
                        "POST",
                        "/api/admin/v1/catalog/categories",
                        Map.of("parentId", root, "name", "Kettles " + tag, "taxCode", "txcd_99999999"))
                .get("id")
                .asString();
        String brand = adminOk("POST", "/api/admin/v1/catalog/brands", Map.of("name", "Afterbrand " + tag))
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
                                "Kettle " + tag,
                                "variantAttrIds",
                                List.of()))
                .get("id")
                .asString();
        offer = offer(family, "KTL", "Afterbrand Kettle " + tag);
        adminOk(
                "POST",
                "/api/admin/v1/prices/changes",
                Map.of(
                        "requestId", UUID.randomUUID().toString(),
                        "reason", "aftersale chain",
                        "items",
                                List.of(Map.of(
                                        "offerId",
                                        offer,
                                        "type",
                                        "REGULAR",
                                        "amount",
                                        Map.of("amount", "40.00", "currency", "USD")))));
        inbound(warehouse, offer, 10);
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(adminOk("GET", "/api/admin/v1/offers/" + offer, null)
                                .get("status")
                                .asString())
                        .isEqualTo("ON_SHELF"));
        adminOk(
                "POST",
                "/api/admin/v1/fulfillment/freight-templates",
                json.readTree(
                        "{\"name\":\"Aftersale flat " + tag + "\",\"deliveryBy\":\"PLATFORM\",\"chargeMode\":\"FIXED\","
                                + "\"isDefault\":true,\"rules\":[{\"serviceLevel\":\"STANDARD\",\"regionType\":\"ALL\","
                                + "\"undeliverable\":false,\"firstUnit\":\"1\",\"firstFee\":{\"amount\":\"6.99\",\"currency\":\"USD\"},"
                                + "\"priority\":10},{\"serviceLevel\":\"EXPEDITED\",\"regionType\":\"ALL\",\"undeliverable\":false,"
                                + "\"firstUnit\":\"1\",\"firstFee\":{\"amount\":\"14.99\",\"currency\":\"USD\"},\"priority\":10}]}"));
        buyer = new Browser();
        login(buyer, BUYER_EMAIL);
        addressId = createAddress(buyer);
    }

    // ---------------------------------------------------------------- 1. 冷静期内一键取消立即退款

    @Test
    @Order(1)
    void coolingPeriodCancelRefundsImmediatelyThroughStripe() throws Exception {
        String orderNo = placeAndPay(2, "ctoken_af_cancel");
        BigDecimal paid = jdbc.sql("SELECT pay_amount FROM trade_order WHERE order_no = ?")
                .param(orderNo)
                .query(BigDecimal.class)
                .single();
        assertThat(stock("committed")).isEqualByComparingTo("2");

        // 订单页：付款后取消可用，截止为冷静期末（支付后 30 分钟）
        JsonNode detail = body(buyer.get("/api/buyer/v1/orders/" + orderNo));
        JsonNode cancel = action(detail, "CANCEL_AFTER_PAY");
        assertThat(cancel.get("enabled").asBoolean()).isTrue();
        assertThat(Instant.parse(cancel.get("deadline").asString()))
                .isAfter(Instant.now().plus(Duration.ofMinutes(25)));

        // 钱货互锁：拦截发生时还没有任何退款单
        List<Long> refundsAtIntercept = new CopyOnWriteArrayList<>();
        FULFILLMENT.onIntercept = no -> refundsAtIntercept.add(
                jdbc.sql("SELECT COUNT(*) FROM refund_order WHERE biz_type = 'AFTERSALE' AND biz_no = ?")
                        .param(no)
                        .query(Long.class)
                        .single());
        HttpResponse<String> r =
                buyer.post("/api/buyer/v1/orders/" + orderNo + "/cancel", "{\"reason\":\"changed mind\"}");
        assertThat(r.statusCode()).as(r.body()).isEqualTo(204);
        assertThat(events.of(OrderCancelRequested.class)).anySatisfy(e -> {
            assertThat(e.orderNo()).isEqualTo(orderNo);
            assertThat(e.reason()).isEqualTo("BUYER_CANCEL_IN_COOLING");
        });
        // 重复点击：不再发事件
        assertThat(buyer.post("/api/buyer/v1/orders/" + orderNo + "/cancel", "{}")
                        .statusCode())
                .isEqualTo(204);

        // 售后系统单：先拦截（暂停打单）再经 stripe-mock 原路退款，退款成功后子单关闭
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            Map<String, Object> t = jdbc.sql(
                            "SELECT status, close_reason, refund_status, refunded_amount FROM trade_order"
                                    + " WHERE order_no = ?")
                    .param(orderNo)
                    .query()
                    .singleRow();
            assertThat(t.get("status")).isEqualTo("CLOSED");
            assertThat(t.get("close_reason")).isEqualTo("ALL_REFUNDED");
            assertThat(t.get("refund_status")).isEqualTo("FULL");
            assertThat((BigDecimal) t.get("refunded_amount")).isEqualByComparingTo(paid);
        });
        Map<String, Object> as = jdbc.sql("SELECT aftersale_no, status, system_trigger, refund_total, refund_no FROM"
                        + " aftersale_order WHERE order_no = ?")
                .param(orderNo)
                .query()
                .singleRow();
        assertThat(as.get("status")).isEqualTo("REFUNDED");
        assertThat(as.get("system_trigger")).isEqualTo("BUYER_CANCEL_IN_COOLING");
        assertThat((BigDecimal) as.get("refund_total")).isEqualByComparingTo(paid); // 商品 + 税 + 运费全退
        assertThat(FULFILLMENT.count("holdDelivery")).isPositive();
        assertThat(FULFILLMENT.count("interceptDelivery")).isPositive();
        assertThat(refundsAtIntercept).containsExactly(0L);
        String refundNo = (String) as.get("refund_no");
        assertThat(jdbc.sql("SELECT status FROM refund_order WHERE refund_no = ?")
                        .param(refundNo)
                        .query(String.class)
                        .single())
                .isEqualTo("SUCCEEDED");
        String parent = jdbc.sql("SELECT parent_order_no FROM trade_order WHERE order_no = ?")
                .param(orderNo)
                .query(String.class)
                .single();
        assertThat(jdbc.sql("SELECT refunded_amount FROM pay_order WHERE parent_order_no = ?")
                        .param(parent)
                        .query(BigDecimal.class)
                        .single())
                .isEqualByComparingTo(paid);
        // 库存：未出库的扣减释放
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(stock("committed")).isEqualByComparingTo("0"));
        assertThat(stock("available")).isEqualByComparingTo("10");
        assertThat(events.of(OrderClosed.class)).anySatisfy(e -> {
            assertThat(e.bizNo()).isEqualTo(orderNo);
            assertThat(e.reason()).isEqualTo("ALL_REFUNDED");
        });

        // 自签 refund.updated webhook 重放：不重复退款
        String refundId = jdbc.sql("SELECT channel_refund_id FROM refund_order WHERE refund_no = ?")
                .param(refundNo)
                .query(String.class)
                .single();
        String evt = "evt_" + UUID.randomUUID();
        HttpResponse<String> hook = webhook("{\"id\":\"" + evt + "\",\"type\":\"refund.updated\",\"created\":"
                + Instant.now().getEpochSecond() + ",\"data\":{\"object\":{\"id\":\"" + refundId
                + "\",\"object\":\"refund\",\"status\":\"succeeded\",\"amount\":"
                + paid.movePointRight(2).longValueExact() + ",\"currency\":\"usd\",\"payment_intent\":\""
                + paymentIntentOf(parent) + "\"}}}");
        assertThat(hook.statusCode()).as(hook.body()).isEqualTo(200);
        // 行由异步监听写入，可能排在搜索索引重试之后：没有行时也要继续等，放宽等待
        await().atMost(Duration.ofSeconds(60))
                .untilAsserted(() -> assertThat(jdbc.sql("SELECT process_status FROM channel_event WHERE event_id = ?")
                                .param(evt)
                                .query(String.class)
                                .optional()
                                .orElse(null))
                        .isEqualTo("DONE"));
        assertThat(events.of(RefundSucceeded.class).stream()
                        .filter(e -> e.bizNo().equals(as.get("aftersale_no"))))
                .hasSize(1);
        assertThat(events.of(AftersaleRefunded.class).stream()
                        .filter(e -> e.aftersaleNo().equals(as.get("aftersale_no"))))
                .hasSize(1);

        // 买家售后列表与详情
        JsonNode list = body(buyer.get("/api/buyer/v1/aftersales?orderNo=" + orderNo));
        assertThat(list.get("items")).hasSize(1);
        JsonNode d = body(buyer.get("/api/buyer/v1/aftersales/" + as.get("aftersale_no")));
        assertThat(d.get("summary").get("status").asString()).isEqualTo("REFUNDED");
        assertThat(d.get("systemTrigger").asString()).isEqualTo("BUYER_CANCEL_IN_COOLING");
        // 已关闭的订单不能再取消
        JsonNode after = body(buyer.get("/api/buyer/v1/orders/" + orderNo));
        assertThat(after.get("status").asString()).isEqualTo("CLOSED");
    }

    // ---------------------------------------------------------------- 2. 退货到仓退款

    @Test
    @Order(2)
    void policyReturnIsAutoApprovedAndRefundedAfterWarehouseInspection() throws Exception {
        String orderNo = placeAndPay(2, "ctoken_af_return");
        long itemId = jdbc.sql("SELECT item_id FROM order_item WHERE order_no = ?")
                .param(orderNo)
                .query(Long.class)
                .single();
        // 模拟出库与签收（履约迭代 3 实现前）：库存出库 + 交易行发货 / 签收时间
        stockApi.ship(new StockApi.ShipCommand(
                "DL" + tag,
                orderNo,
                List.of(new StockApi.ShipLine(itemId, warehouse, com.yuanyuan.common.Quantity.of(2)))));
        LocalDateTime shipped = LocalDateTime.now(ZoneOffset.UTC).minusDays(4);
        jdbc.sql("UPDATE trade_order SET status = 'SHIPPED', stage = 'SHIPPED', shipped_at = ? WHERE order_no = ?")
                .params(shipped, orderNo)
                .update();
        jdbc.sql("UPDATE order_item SET signed_at = ? WHERE order_no = ?")
                .params(shipped.plusDays(2), orderNo)
                .update();
        BigDecimal linePay = jdbc.sql("SELECT pay_amount FROM order_item WHERE item_id = ?")
                .param(itemId)
                .query(BigDecimal.class)
                .single();
        BigDecimal half = linePay.divide(BigDecimal.valueOf(2), 2, java.math.RoundingMode.DOWN);

        JsonNode el = body(buyer.get("/api/buyer/v1/aftersales/eligibility?orderNo=" + orderNo + "&itemId=" + itemId));
        assertThat(el.get("allowedTypes").toString()).contains("RETURN_REFUND");
        assertThat(el.get("returnMethods").toString()).contains("PREPAID_LABEL");
        assertThat(el.get("policyIn").asBoolean()).isTrue();
        String reasons = el.get("reasons").toString();
        assertThat(reasons).contains("NO_LONGER_NEEDED").doesNotContain("PACKAGE_LOST");

        HttpResponse<String> applied = buyer.post(
                "/api/buyer/v1/aftersales",
                "{\"orderNo\":\"" + orderNo
                        + "\",\"type\":\"RETURN_REFUND\",\"items\":[{\"itemId\":\"" + itemId
                        + "\",\"quantity\":\"1\"}],"
                        + "\"reasonCode\":\"NO_LONGER_NEEDED\",\"returnMethod\":\"PREPAID_LABEL\"}");
        assertThat(applied.statusCode()).as(applied.body()).isEqualTo(200);
        String no = body(applied).get("aftersaleNo").asString();
        assertThat(body(applied).get("status").asString()).isEqualTo("WAIT_BUYER_RETURN");
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
            JsonNode label = body(buyer.get("/api/buyer/v1/aftersales/" + no + "/return-label"));
            assertThat(label.get("labelUrl").asString()).startsWith("https://");
        });

        // 退货签收（签收地与退货仓一致）→ 待验收；后台异常队列可见
        tx.executeWithoutResult(s -> publisher.publishEvent(new ReturnShipmentSigned(
                DomainEvent.newEventId(), no, Instant.now(), no, "PKR" + no, Instant.now(), "08817", null)));
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(jdbc.sql("SELECT sub_node FROM aftersale_order WHERE aftersale_no = ?")
                                .param(no)
                                .query(String.class)
                                .single())
                        .isEqualTo("RECEIVED"));
        JsonNode queue = adminOk("GET", "/api/admin/v1/aftersales?queue=WAIT_INSPECT&keyword=" + no, null);
        assertThat(queue.get("total").asLong()).isEqualTo(1L);
        JsonNode adminDetail = adminOk("GET", "/api/admin/v1/aftersales/" + no, null);
        assertThat(adminDetail.get("actions").toString()).contains("INSPECT");
        BigDecimal labelFee =
                new BigDecimal(adminDetail.get("returnLabelFee").get("amount").asString());
        assertThat(labelFee).isEqualByComparingTo("6.50");
        JsonNode preview = adminOk("POST", "/api/admin/v1/aftersales/" + no + "/refund-preview", Map.of());
        assertThat(preview.get("valid").asBoolean()).isTrue();
        assertThat(new BigDecimal(preview.get("refundTotal").get("amount").asString()))
                .isEqualByComparingTo(half.subtract(labelFee));

        JsonNode inspected = adminOk(
                "POST",
                "/api/admin/v1/aftersales/" + no + "/inspect",
                Map.of(
                        "result", "RESELLABLE",
                        "remark", "like new",
                        "restockItemIds", List.of(String.valueOf(itemId))));
        assertThat(inspected.get("status").asString()).isEqualTo("REFUNDING");
        await().atMost(Duration.ofSeconds(30))
                .untilAsserted(() -> assertThat(jdbc.sql("SELECT status FROM aftersale_order WHERE aftersale_no = ?")
                                .param(no)
                                .query(String.class)
                                .single())
                        .isEqualTo("REFUNDED"));
        // 退货入库回补可售：10 − 2 出库 + 1 退回
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(stock("available")).isEqualByComparingTo("9"));
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(jdbc.sql("SELECT refund_status FROM trade_order WHERE order_no = ?")
                                .param(orderNo)
                                .query(String.class)
                                .single())
                        .isEqualTo("PARTIAL"));
        assertThat(jdbc.sql("SELECT status FROM trade_order WHERE order_no = ?")
                        .param(orderNo)
                        .query(String.class)
                        .single())
                .isEqualTo("SHIPPED"); // 交付后部分退款不关单
        JsonNode buyerView = body(buyer.get("/api/buyer/v1/aftersales/" + no));
        assertThat(buyerView.get("returnShipment").get("inspectResult").asString())
                .isEqualTo("RESELLABLE");
        assertThat(buyerView.get("timeline").toString()).contains("INSPECT");
        // 一次验收只留一行时间线：验收日志带上迁移（WAIT_SELLER_RECEIVE → REFUNDING），不再另写一行（变更 iteration-5 #770）
        assertThat(jdbc.sql(
                                "SELECT CONCAT(COALESCE(from_status, '-'), '>', COALESCE(to_status, '-')) FROM aftersale_log"
                                        + " WHERE aftersale_no = ? AND action = 'INSPECT'")
                        .param(no)
                        .query(String.class)
                        .list())
                .containsExactly("WAIT_SELLER_RECEIVE>REFUNDING");

        // 后台：同一行再次申请走代客创建（政策外待审核）→ 拒绝 → 买家联系客服
        JsonNode created = adminOk(
                "POST",
                "/api/admin/v1/aftersales/on-behalf",
                Map.of(
                        "orderNo", orderNo,
                        "type", "REFUND_ONLY_SHIPPED",
                        "items", List.of(Map.of("itemId", String.valueOf(itemId), "quantity", "1")),
                        "reasonCode", "OTHER",
                        "description", "phone request"));
        String cs = created.get("aftersaleNo").asString();
        assertThat(created.get("status").asString()).isEqualTo("WAIT_SELLER_AUDIT");
        adminOk(
                "POST",
                "/api/admin/v1/aftersales/" + cs + "/negotiate",
                Map.of("message", "checking", "internalNote", true));
        adminOk("POST", "/api/admin/v1/aftersales/" + cs + "/reject", Map.of("reason", "outside policy"));
        HttpResponse<String> esc = buyer.post("/api/buyer/v1/aftersales/" + cs + "/escalate", "{\"reason\":\"why?\"}");
        assertThat(esc.statusCode()).as(esc.body()).isEqualTo(200);
        assertThat(body(esc).get("caseNo").asString()).isNotBlank();
        HttpResponse<String> cancelled = buyer.post("/api/buyer/v1/aftersales/" + cs + "/cancel", "{}");
        assertThat(body(cancelled).get("status").asString()).isEqualTo("CLOSED");
        assertThat(adminOk("GET", "/api/admin/v1/aftersales/timeout-configs", null)
                        .size())
                .isPositive();
        JsonNode risk =
                adminOk("GET", "/api/admin/v1/aftersales/buyers/" + buyerUserId(orderNo) + "/refund-risk", null);
        assertThat(risk.get("abuseListed").asBoolean()).isFalse();
    }

    /**
     * 功能收尾 E（变更 iteration-5 #412）：plat.final_sale 下单快照走 ReturnPolicyEngine：买家责任原因不可选也不可提交（无理由窗口 0），质量问题可退、转人工审核。
     */
    @Test
    @Order(3)
    void finalSaleHasNoReturnWindowButQualityIssuesCanStillBeReturned() throws Exception {
        adminOk("POST", "/api/admin/v1/tags/entities/OFFER/" + offer, Map.of("code", "plat.final_sale"));
        String orderNo = placeAndPay(1, "ctoken_af_final");
        long itemId = jdbc.sql("SELECT item_id FROM order_item WHERE order_no = ?")
                .param(orderNo)
                .query(Long.class)
                .single();
        assertThat(jdbc.sql("SELECT ext_attrs FROM order_item WHERE item_id = ?")
                                .param(itemId)
                                .query(String.class)
                                .optional()
                                .orElse("")
                        + jdbc.sql("SELECT tags FROM order_item WHERE item_id = ?")
                                .param(itemId)
                                .query(String.class)
                                .optional()
                                .orElse(""))
                .contains("plat.final_sale");
        stockApi.ship(new StockApi.ShipCommand(
                "DLF" + tag,
                orderNo,
                List.of(new StockApi.ShipLine(itemId, warehouse, com.yuanyuan.common.Quantity.of(1)))));
        LocalDateTime shipped = LocalDateTime.now(ZoneOffset.UTC).minusDays(4);
        jdbc.sql("UPDATE trade_order SET status = 'SHIPPED', stage = 'SHIPPED', shipped_at = ? WHERE order_no = ?")
                .params(shipped, orderNo)
                .update();
        jdbc.sql("UPDATE order_item SET signed_at = ? WHERE order_no = ?")
                .params(shipped.plusDays(2), orderNo)
                .update();

        JsonNode el = body(buyer.get("/api/buyer/v1/aftersales/eligibility?orderNo=" + orderNo + "&itemId=" + itemId));
        assertThat(el.get("allowedTypes").toString()).contains("RETURN_REFUND");
        String reasons = el.get("reasons").toString();
        assertThat(reasons).contains("DEFECTIVE").contains("ARRIVED_LATE").doesNotContain("NO_LONGER_NEEDED");
        // 没有无理由退货：截止日是质量问题 90 天（不是默认 30 天或节日延长），也不提示“政策内自动通过”
        assertThat(Instant.parse(el.get("deadline").asString())
                        .atZone(java.time.ZoneId.of("America/Los_Angeles"))
                        .toLocalDate())
                .isEqualTo(shipped.plusDays(2)
                        .toInstant(ZoneOffset.UTC)
                        .atZone(java.time.ZoneId.of("America/Los_Angeles"))
                        .toLocalDate()
                        .plusDays(90));
        assertThat(el.get("policyIn").asBoolean()).isFalse();

        HttpResponse<String> remorse = buyer.post(
                "/api/buyer/v1/aftersales",
                "{\"orderNo\":\"" + orderNo + "\",\"type\":\"RETURN_REFUND\",\"items\":[{\"itemId\":\"" + itemId
                        + "\",\"quantity\":\"1\"}],\"reasonCode\":\"NO_LONGER_NEEDED\",\"returnMethod\":\"PREPAID_LABEL\"}");
        assertThat(remorse.body()).contains("AFTERSALE_NOT_ELIGIBLE");
        HttpResponse<String> quality = buyer.post(
                "/api/buyer/v1/aftersales",
                "{\"orderNo\":\"" + orderNo + "\",\"type\":\"RETURN_REFUND\",\"items\":[{\"itemId\":\"" + itemId
                        + "\",\"quantity\":\"1\"}],\"reasonCode\":\"ARRIVED_LATE\",\"returnMethod\":\"PREPAID_LABEL\"}");
        assertThat(quality.statusCode()).as(quality.body()).isEqualTo(200);
        assertThat(body(quality).get("status").asString()).isEqualTo("WAIT_SELLER_AUDIT");
        adminOk("DELETE", "/api/admin/v1/tags/entities/OFFER/" + offer + "/plat.final_sale", null);
    }

    // ---------------------------------------------------------------- 3. 零元单（变更 iteration-5 #781）

    /**
     * 补偿券抵扣全部商品、俄勒冈免运费免税：应付 0.00，提交不带支付方式 → 不走 Stripe，支付单内部记“无需支付”（provider internal、
     * method NONE、无 COLLECT 流水）→ 子单待发货、履约单已建；冷静期内取消 → 售后退款 0 直接完成、子单关闭、券回到可用。
     */
    @Test
    @Order(3)
    void zeroPayableOrderSkipsTheChannelAndCancelReturnsTheCoupon() throws Exception {
        // 俄勒冈（无销售税、无州规定费用）运费 0：新的默认运费模板只对 OR 免运费，其他州照旧
        adminOk(
                "POST",
                "/api/admin/v1/fulfillment/freight-templates",
                json.readTree("{\"name\":\"Zero pay " + tag + "\",\"deliveryBy\":\"PLATFORM\",\"chargeMode\":\"FIXED\","
                        + "\"isDefault\":true,\"rules\":[{\"serviceLevel\":\"STANDARD\",\"regionType\":\"STATE\","
                        + "\"regionCodes\":[\"OR\"],\"undeliverable\":false,\"firstUnit\":\"1\","
                        + "\"firstFee\":{\"amount\":\"0.00\",\"currency\":\"USD\"},\"priority\":1},"
                        + "{\"serviceLevel\":\"STANDARD\",\"regionType\":\"ALL\",\"undeliverable\":false,\"firstUnit\":\"1\","
                        + "\"firstFee\":{\"amount\":\"6.99\",\"currency\":\"USD\"},\"priority\":10},"
                        + "{\"serviceLevel\":\"EXPEDITED\",\"regionType\":\"ALL\",\"undeliverable\":false,\"firstUnit\":\"1\","
                        + "\"firstFee\":{\"amount\":\"14.99\",\"currency\":\"USD\"},\"priority\":10}]}"));
        Browser zero = new Browser();
        long userId = Long.parseLong(login(zero, "zero.buyer." + tag + "@example.test"));
        HttpResponse<String> addr = zero.post(
                "/api/buyer/v1/addresses",
                "{\"address\":{\"receiverName\":\"Zero Buyer\",\"phone\":\"+15035550100\",\"country\":\"US\","
                        + "\"region\":\"OR\",\"city\":\"Portland\",\"line1\":\"1120 SW 5th Ave\",\"postalCode\":\"97204\"},"
                        + "\"verified\":false}");
        assertThat(addr.statusCode()).as(addr.body()).isEqualTo(201);
        String zeroAddress = body(addr).get("id").asString();
        long couponId = ctx.getBean(com.yuanyuan.promotion.api.PromotionAdminApi.class)
                .issueCompensationCoupon(new com.yuanyuan.promotion.api.PromotionAdminApi.CompensationCouponCommand(
                        "ZP" + tag, userId, com.yuanyuan.common.Money.usd("40.00"), null, 0))
                .couponId();

        HttpResponse<String> add =
                zero.post("/api/buyer/v1/cart/items", "{\"offerId\":\"" + offer + "\",\"quantity\":\"1\"}");
        assertThat(add.statusCode()).as(add.body()).isEqualTo(200);
        List<String> ids = new ArrayList<>();
        body(zero.get("/api/buyer/v1/cart")).get("components").forEach(c -> {
            if ("line".equals(c.get("type").asString())) {
                ids.add("\"" + c.get("data").get("cartItemId").asString() + "\"");
            }
        });
        HttpResponse<String> created = zero.post(
                "/api/buyer/v1/checkout/sessions",
                "{\"source\":\"FROM_CART\",\"cartItemIds\":[" + String.join(",", ids) + "],\"addressId\":\""
                        + zeroAddress + "\"}");
        assertThat(created.statusCode()).as(created.body()).isEqualTo(200);
        JsonNode page = body(created);
        JsonNode summary = page.get("components").get("summary").get("data");
        assertThat(summary.get("payAmount").get("amount").asString())
                .as(summary.toString())
                .isEqualTo("0.00");
        String token = page.get("components")
                .get("submitBar")
                .get("data")
                .get("submitToken")
                .asString();

        // 不带支付方式提交：直接成功，不经 Stripe
        HttpResponse<String> r = zero.post(
                "/api/buyer/v1/checkout/sessions/" + page.get("sid").asString() + "/submit",
                "{\"expectVersion\":" + page.get("version").asLong() + ",\"submitToken\":\"" + token
                        + "\",\"expectedPayAmount\":{\"amount\":\"0.00\",\"currency\":\"USD\"}}");
        assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
        assertThat(body(r).get("paymentStatus").asString()).as(r.body()).isEqualTo("SUCCEEDED");
        String parent = body(r).get("parentOrderNo").asString();
        String orderNo = body(r).get("orderNos").get(0).asString();
        await().atMost(Duration.ofSeconds(30))
                .untilAsserted(() -> assertThat(jdbc.sql("SELECT status FROM trade_order WHERE order_no = ?")
                                .param(orderNo)
                                .query(String.class)
                                .single())
                        .isEqualTo("WAIT_SHIP"));
        Map<String, Object> pay = jdbc.sql(
                        "SELECT o.pay_no, o.status, o.paid_amount, t.provider, t.method, t.status AS txn_status,"
                                + " t.channel_payment_id FROM pay_order o JOIN pay_transaction t ON t.pay_no = o.pay_no"
                                + " WHERE o.parent_order_no = ?")
                .param(parent)
                .query()
                .singleRow();
        assertThat(pay.get("status")).isEqualTo("PAID");
        assertThat((BigDecimal) pay.get("paid_amount")).isEqualByComparingTo("0");
        assertThat(pay.get("provider")).isEqualTo("internal");
        assertThat(pay.get("method")).isEqualTo("NONE");
        assertThat(pay.get("txn_status")).isEqualTo("SUCCEEDED");
        assertThat(pay.get("channel_payment_id")).isNull();
        // 零额不写 COLLECT 流水（账本不会收到空分录）
        assertThat(jdbc.sql("SELECT COUNT(*) FROM pay_flow WHERE pay_no = ?")
                        .param(pay.get("pay_no"))
                        .query(Long.class)
                        .single())
                .isZero();
        assertThat(jdbc.sql("SELECT pay_status FROM parent_order WHERE parent_order_no = ?")
                        .param(parent)
                        .query(String.class)
                        .single())
                .isEqualTo("PAID");
        await().atMost(Duration.ofSeconds(30))
                .untilAsserted(() -> assertThat(jdbc.sql("SELECT COUNT(*) FROM fulfillment_order WHERE order_no = ?")
                                .param(orderNo)
                                .query(Long.class)
                                .single())
                        .isPositive());
        assertThat(couponStatusOf(couponId)).isEqualTo("USED");
        // 结果页与订单详情：成功、支付方式“无需支付”
        assertThat(body(zero.get("/api/buyer/v1/orders/parents/" + parent + "/payment-result"))
                        .get("status")
                        .asString())
                .isEqualTo("SUCCEEDED");
        JsonNode detail = body(zero.get("/api/buyer/v1/orders/" + orderNo));
        assertThat(detail.get("paymentMethodBrief").asString()).isEqualTo("No payment needed");
        // 同一 submitToken 重放（双击）：返回成功，不再结算
        HttpResponse<String> replay = zero.post(
                "/api/buyer/v1/checkout/sessions/" + page.get("sid").asString() + "/submit",
                "{\"expectVersion\":" + page.get("version").asLong() + ",\"submitToken\":\"" + token
                        + "\",\"expectedPayAmount\":{\"amount\":\"0.00\",\"currency\":\"USD\"}}");
        assertThat(replay.statusCode()).as(replay.body()).isEqualTo(200);
        assertThat(body(replay).get("paymentStatus").asString()).isEqualTo("SUCCEEDED");
        assertThat(jdbc.sql("SELECT COUNT(*) FROM pay_transaction WHERE pay_no = ?")
                        .param(pay.get("pay_no"))
                        .query(Long.class)
                        .single())
                .isEqualTo(1L);

        // 冷静期内取消：售后先拦截，退款总额 0 不调支付直接完成，子单关闭，券回到可用（原券返还或等额补发）
        HttpResponse<String> cancel =
                zero.post("/api/buyer/v1/orders/" + orderNo + "/cancel", "{\"reason\":\"changed mind\"}");
        assertThat(cancel.statusCode()).as(cancel.body()).isEqualTo(204);
        await().atMost(Duration.ofSeconds(30))
                .untilAsserted(() -> assertThat(jdbc.sql("SELECT status FROM trade_order WHERE order_no = ?")
                                .param(orderNo)
                                .query(String.class)
                                .single())
                        .isEqualTo("CLOSED"));
        assertThat(jdbc.sql("SELECT status FROM aftersale_order WHERE order_no = ?")
                        .param(orderNo)
                        .query(String.class)
                        .single())
                .isEqualTo("REFUNDED");
        assertThat(jdbc.sql("SELECT COUNT(*) FROM refund_order WHERE pay_no = ?")
                        .param(pay.get("pay_no"))
                        .query(Long.class)
                        .single())
                .isZero();
        await().atMost(Duration.ofSeconds(30))
                .untilAsserted(() -> assertThat(
                                jdbc.sql("SELECT COUNT(*) FROM coupon WHERE buyer_id = ? AND status = 'AVAILABLE'"
                                                + " AND face_value = 40.00")
                                        .param(userId)
                                        .query(Long.class)
                                        .single())
                        .isEqualTo(1L));
        // 整单退完：原券返还（不是补发）
        assertThat(couponStatusOf(couponId)).isEqualTo("AVAILABLE");
        // 下游监听（结算账本、营销、通知、税务、履约）都已处理完：本单相关的事件发布登记没有未完成的（空分录、空退款单号不会反复重试）
        await().atMost(Duration.ofSeconds(60))
                .untilAsserted(() -> assertThat(
                                jdbc.sql("SELECT listener_id FROM EVENT_PUBLICATION WHERE completion_date IS NULL"
                                                + " AND (serialized_event LIKE ? OR serialized_event LIKE ?)")
                                        .params("%" + parent + "%", "%" + orderNo + "%")
                                        .query(String.class)
                                        .list())
                        .isEmpty());
    }

    String couponStatusOf(long couponId) {
        return jdbc.sql("SELECT status FROM coupon WHERE id = ?")
                .param(couponId)
                .query(String.class)
                .single();
    }

    // ---------------------------------------------------------------- 工具

    String placeAndPay(int qty, String confirmationToken) throws Exception {
        HttpResponse<String> add =
                buyer.post("/api/buyer/v1/cart/items", "{\"offerId\":\"" + offer + "\",\"quantity\":\"" + qty + "\"}");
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
        HttpResponse<String> hook = webhook("{\"id\":\"evt_" + UUID.randomUUID() + "\",\"object\":\"event\","
                + "\"api_version\":\"2026-09-30.preview\",\"type\":\"payment_intent.succeeded\",\"created\":"
                + Instant.now().getEpochSecond() + ",\"data\":{\"object\":{\"id\":\"" + pi
                + "\",\"object\":\"payment_intent\",\"amount\":" + cents + ",\"amount_received\":" + cents
                + ",\"currency\":\"usd\",\"status\":\"succeeded\",\"latest_charge\":\"ch_" + tag + confirmationToken
                + "\",\"metadata\":{}}}}");
        assertThat(hook.statusCode()).as(hook.body()).isEqualTo(200);
        await().atMost(Duration.ofSeconds(30))
                .untilAsserted(() -> assertThat(jdbc.sql("SELECT status FROM trade_order WHERE order_no = ?")
                                .param(orderNo)
                                .query(String.class)
                                .single())
                        .isEqualTo("WAIT_SHIP"));
        return orderNo;
    }

    long buyerUserId(String orderNo) {
        return jdbc.sql("SELECT user_id FROM trade_order WHERE order_no = ?")
                .param(orderNo)
                .query(Long.class)
                .single();
    }

    static JsonNode action(JsonNode detail, String code) {
        for (JsonNode a : detail.get("actions")) {
            if (code.equals(a.get("code").asString())) {
                return a;
            }
        }
        throw new AssertionError("no action " + code + " in " + detail.get("actions"));
    }

    BigDecimal stock(String col) {
        return jdbc.sql("SELECT " + col + " FROM stock WHERE offer_id = ? AND warehouse_id = ?")
                .params(Long.parseLong(offer), warehouse)
                .query(BigDecimal.class)
                .single();
    }

    String offer(String family, String sku, String title) throws Exception {
        Map<String, Object> product = new HashMap<>();
        product.put("requestId", "af-" + tag + "-" + sku);
        product.put("familyId", family);
        product.put("type", "GOODS");
        product.put("modelNumber", "AF-" + tag + "-" + sku);
        product.put("title", title);
        product.put("variantAttrs", List.of());
        product.put("attrs", List.of());
        product.put("weightLb", 3);
        product.put("mainImage", "http://localhost:9100/shop-media/product/" + sku + ".jpg");
        String productId = adminOk("POST", "/api/admin/v1/product-library/products", product)
                .get("productId")
                .asString();
        Map<String, Object> o = new HashMap<>();
        o.put("sellerSku", "AF-" + tag + "-" + sku);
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
                                "supplierName", "Aftersale Supplier",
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
                "{\"address\":{\"receiverName\":\"Return Buyer\",\"phone\":\"+13035550100\",\"country\":\"US\","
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
