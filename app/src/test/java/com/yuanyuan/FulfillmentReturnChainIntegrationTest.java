package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.yuanyuan.aftersale.api.AftersaleBuyerApi;
import com.yuanyuan.channel.tax.api.TaxProvider;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.cs.api.CsCaseInternalApi;
import com.yuanyuan.events.aftersale.AftersaleRefunded;
import com.yuanyuan.events.fulfillment.OrderDelivered;
import com.yuanyuan.events.fulfillment.OrderShipped;
import com.yuanyuan.events.fulfillment.ReturnShipmentScanned;
import com.yuanyuan.events.fulfillment.ReturnShipmentSigned;
import com.yuanyuan.events.fulfillment.ReturnToSenderReceived;
import com.yuanyuan.events.promotion.CouponReturned;
import com.yuanyuan.events.trade.OrderCancelRequested;
import com.yuanyuan.fulfillment.api.FulfillmentApi;
import com.yuanyuan.fulfillment.application.FulfillmentJobs;
import com.yuanyuan.inventory.api.StockApi;
import com.yuanyuan.payment.api.PaymentApi;
import com.yuanyuan.promotion.api.PromotionCalcApi;
import com.yuanyuan.report.application.AmountCheckService;
import com.yuanyuan.report.application.ConsistencyCheckService;
import com.yuanyuan.report.application.InventoryReconService;
import com.yuanyuan.report.application.ReconciliationService;
import com.yuanyuan.settlement.api.LedgerQueryApi;
import com.yuanyuan.trade.api.TradeInternalApi;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.text.Normalizer;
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
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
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
 * 迭代 3 退出标准全链路（切片 6），不用替身：MySQL + Redis + stripe-mock v0.206.0 + Mailpit + easypost-mock（从
 * deploy/docker/easypost-mock 构建，不连真实 EasyPost / Stripe）。交易、库存、履约、物流渠道、营销、售后、客服、支付、结算全部为真实实现
 * （{@link #everyCollaboratorIsTheRealImplementation} 先断言）。
 *
 * <ol>
 *   <li>B 冷静期内取消（默认冷静期 30 分钟，打单前）：CANCEL_AFTER_PAY → OrderCancelRequested(BUYER_CANCEL_IN_COOLING) → 售后系统单拦截
 *       → stripe-mock 原路退款 → 子单 CLOSED / ALL_REFUNDED、发货单取消、库存 committed 释放、支付单已退 = 实付；账本：收入未确认，退款全部冲合同负债
 *   <li>A 下单 → 自动打单（发货设置冷静期经后台调为 0，worker 任务 FulfillmentJobs.autoLabel 直接调用，面单来自 easypost-mock）→ 后台扫码出库
 *       （库存 SHIP、OrderShipped、合同负债转收入）→ 轨迹 webhook（模拟服务推进 + 自签 X-Hmac-Signature）签收 → 退货政策内自动批准、预付退货面单
 *       → 退货揽收（金额超过首扫即退上限，不退款）→ 退货签收（签收地 = 退货仓）→ 后台验收可二次销售 → stripe-mock 退款 → 回补可售；账本：退款冲收入
 *   <li>C 满减 + 券（范围限定本类商品）→ 支付后券 USED → 打单、出库、签收 → 部分退货（一行 2 件退 1 件）→ 退款金额 = 该行金额明细之和 × 1/2
 *       向下取整（独立计算，不回显售后的结果），优惠按组件拆回，营销记已退分摊、券不退回
 *   <li>链路结束：钱货互锁禁止组合巡检（ConsistencyCheckService）零差异、当日分录借贷平衡（daily-summary）、事件发布登记无未完成项
 * </ol>
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.flyway.enabled=true", "management.server.port=0"})
@ActiveProfiles({"web", "test"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class FulfillmentReturnChainIntegrationTest {

    static final String STRIPE_WEBHOOK_SECRET = "whsec_test_local_only";
    static final String EASYPOST_WEBHOOK_SECRET = "easypost_whsec_test_local_only";
    static final String WAREHOUSE_ZIP = "08817";
    static final ZoneId LA = ZoneId.of("America/Los_Angeles");

    @SuppressWarnings("resource")
    static final GenericContainer<?> STRIPE_MOCK = new GenericContainer<>("stripe/stripe-mock:v0.206.0")
            .withExposedPorts(12111)
            .waitingFor(Wait.forListeningPort());

    @SuppressWarnings("resource")
    static final GenericContainer<?> MAILPIT = new GenericContainer<>("axllent/mailpit:v1.31.6")
            .withExposedPorts(1025, 8025)
            .waitingFor(Wait.forHttp("/livez").forPort(8025));

    @SuppressWarnings("resource")
    static final GenericContainer<?> EASYPOST = new GenericContainer<>(new ImageFromDockerfile(
                            "shop-easypost-mock-it", false)
                    .withFileFromPath(
                            ".", Path.of("../deploy/docker/easypost-mock").toAbsolutePath()))
            .withExposedPorts(12112)
            .waitingFor(Wait.forHttp("/_mock/health"));

    @DynamicPropertySource
    static void externals(DynamicPropertyRegistry r) {
        STRIPE_MOCK.start();
        MAILPIT.start();
        EASYPOST.start();
        r.add(
                "shop.channel.stripe.base-url",
                () -> "http://" + STRIPE_MOCK.getHost() + ":" + STRIPE_MOCK.getMappedPort(12111));
        r.add("shop.channel.stripe.api-key", () -> "sk_test_123");
        r.add("spring.mail.host", MAILPIT::getHost);
        r.add("spring.mail.port", () -> MAILPIT.getMappedPort(1025));
        r.add("shop.channel.easypost.base-url", FulfillmentReturnChainIntegrationTest::mockBase);
    }

    static String mockBase() {
        return "http://" + EASYPOST.getHost() + ":" + EASYPOST.getMappedPort(12112);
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
        ChainEvents exitChainEvents() {
            return new ChainEvents();
        }
    }

    /** 链路上的关键事件（发布时同步收到）。 */
    static class ChainEvents {
        final List<DomainEvent> received = new CopyOnWriteArrayList<>();

        @RecordedAfterCommit
        public void on(DomainEvent e) {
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
    ConsistencyCheckService consistency;

    @Autowired
    AmountCheckService amountCheck;

    @Autowired
    ReconciliationService reconciliation;

    @Autowired
    InventoryReconService inventoryRecon;

    final JsonMapper json = JsonMapper.builder().build();
    final HttpClient raw = HttpClient.newHttpClient();
    final String tag = UUID.randomUUID().toString().substring(0, 6);
    final List<String> orders = new ArrayList<>();
    FulfillmentJobs jobs;
    Browser admin;
    Browser buyer;
    String addressId;
    long warehouse;
    String kettle; // $129，超过首扫即退上限（$100）：A 必须到仓验收后退款
    String filter; // $25
    JsonNode originalSetting;

    // ---------------------------------------------------------------- 0. 没有替身 + 后台准备

    @Test
    @Order(0)
    void everyCollaboratorIsTheRealImplementation() throws Exception {
        Map<Class<?>, String> expected = new HashMap<>();
        expected.put(PaymentApi.class, "com.yuanyuan.payment.");
        expected.put(TaxProvider.class, "com.yuanyuan.channel.tax.");
        expected.put(FulfillmentApi.class, "com.yuanyuan.fulfillment.");
        expected.put(StockApi.class, "com.yuanyuan.inventory.");
        expected.put(PromotionCalcApi.class, "com.yuanyuan.promotion.");
        expected.put(LedgerQueryApi.class, "com.yuanyuan.settlement.");
        expected.put(TradeInternalApi.class, "com.yuanyuan.trade.");
        expected.put(AftersaleBuyerApi.class, "com.yuanyuan.aftersale.");
        expected.put(CsCaseInternalApi.class, "com.yuanyuan.cs.");
        expected.forEach((api, pkg) -> {
            Map<String, ?> beans = ctx.getBeansOfType(api);
            assertThat(beans).as(api.getSimpleName()).hasSize(1);
            Class<?> impl = AopUtils.getTargetClass(beans.values().iterator().next());
            assertThat(impl.getName())
                    .as(api.getSimpleName())
                    .startsWith(pkg)
                    .doesNotContain("Stub", "Pending", "Test");
        });

        jobs = ctx.getAutowireCapableBeanFactory().createBean(FulfillmentJobs.class);
        admin = new Browser();
        adminLogin(admin);
        warehouse = createWarehouse();
        String root = adminOk("POST", "/api/admin/v1/catalog/categories", Map.of("name", "Exit3 Home " + tag))
                .get("id")
                .asString();
        String leaf = adminOk(
                        "POST",
                        "/api/admin/v1/catalog/categories",
                        Map.of("parentId", root, "name", "Exit3 Kitchen " + tag, "taxCode", "txcd_99999999"))
                .get("id")
                .asString();
        String brand = adminOk("POST", "/api/admin/v1/catalog/brands", Map.of("name", "Exit3brand " + tag))
                .get("id")
                .asString();
        kettle = offer(leaf, brand, "KTL", "Exit3 Kettle " + tag, 3, "129.00");
        filter = offer(leaf, brand, "FLT", "Exit3 Filter " + tag, 1, "25.00");
        inbound(kettle, 20);
        inbound(filter, 20);
        for (String o : List.of(kettle, filter)) {
            await().atMost(Duration.ofSeconds(20))
                    .untilAsserted(() -> assertThat(adminOk("GET", "/api/admin/v1/offers/" + o, null)
                                    .get("status")
                                    .asString())
                            .isEqualTo("ON_SHELF"));
        }
        adminOk(
                "POST",
                "/api/admin/v1/fulfillment/freight-templates",
                json.readTree(
                        "{\"name\":\"Exit3 flat " + tag + "\",\"deliveryBy\":\"PLATFORM\",\"chargeMode\":\"FIXED\","
                                + "\"isDefault\":true,\"rules\":[{\"serviceLevel\":\"STANDARD\",\"regionType\":\"ALL\","
                                + "\"undeliverable\":false,\"firstUnit\":\"1\",\"firstFee\":{\"amount\":\"6.99\",\"currency\":\"USD\"},"
                                + "\"priority\":10}]}"));
        originalSetting = adminOk("GET", "/api/admin/v1/fulfillment/settings", null);
        assertThat(originalSetting.get("coolingMinutes").asInt()).isEqualTo(30);
    }

    /**
     * 每个场景一个新买家：退款滥用判定按账号的退款率计（risk.refund.rate 0.5 且 ≥ $200 列入名单、medium-rate 0.3 不再“低风险”），
     * 同一买家连续退款会让后面的退货转人工、不再首扫即退——那是风控的正确行为，但不是本场景要核对的。
     * 退款风险按合并身份统计（共享地址的账号合并计数，变更 iteration-4 #323），每个场景的地址也各不相同（line2 = 场景）。
     */
    void newBuyer(String scenario) throws Exception {
        // stripe-mock 的测试卡指纹固定，各场景的买家会经支付方式身份合并；本类核对的是单个买家的退款链路，场景间不应互相影响
        jdbc.sql("DELETE FROM risk_identity_link").update();
        buyer = new Browser();
        login(buyer, "exit3." + scenario + "." + tag + "@example.test");
        addressId = createAddress(buyer, "Unit " + scenario.toUpperCase(java.util.Locale.ROOT));
    }

    // ---------------------------------------------------------------- B. 冷静期内取消立即退款

    @Test
    @Order(1)
    void coolingPeriodCancelRefundsImmediately() throws Exception {
        newBuyer("b");
        BigDecimal committedBefore = stock(kettle, "committed");
        BigDecimal availableBefore = stock(kettle, "available");
        String orderNo = placeAndPay(Map.of(kettle, 1), "ctoken_exit3_b").get(0);
        BigDecimal paid = dec("SELECT pay_amount FROM trade_order WHERE order_no = ?", orderNo);
        assertThat(stock(kettle, "committed")).isEqualByComparingTo(committedBefore.add(BigDecimal.ONE));
        // 默认冷静期内：发货单已建、等待自动打单（auto_label_at = 支付 + 30 分钟），未买面单
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(deliveryStatuses(orderNo)).containsExactly("PENDING_LABEL"));
        assertThat(count("SELECT COUNT(*) FROM package WHERE order_no = ?", orderNo))
                .isZero();
        JsonNode cancel = action(body(buyer.get("/api/buyer/v1/orders/" + orderNo)), "CANCEL_AFTER_PAY");
        assertThat(cancel.get("enabled").asBoolean()).isTrue();
        assertThat(Instant.parse(cancel.get("deadline").asString()))
                .isAfter(Instant.now().plus(Duration.ofMinutes(25)));

        HttpResponse<String> r =
                buyer.post("/api/buyer/v1/orders/" + orderNo + "/cancel", "{\"reason\":\"changed mind\"}");
        assertThat(r.statusCode()).as(r.body()).isEqualTo(204);
        assertThat(events.of(OrderCancelRequested.class)).anySatisfy(e -> {
            assertThat(e.orderNo()).isEqualTo(orderNo);
            assertThat(e.reason()).isEqualTo("BUYER_CANCEL_IN_COOLING");
        });

        // 售后系统单：拦截（发货单取消）→ stripe-mock 退款成功 → 子单关闭
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            Map<String, Object> t = row(
                    "SELECT status, close_reason, refund_status, refunded_amount FROM trade_order WHERE order_no = ?",
                    orderNo);
            assertThat(t.get("status")).isEqualTo("CLOSED");
            assertThat(t.get("close_reason")).isEqualTo("ALL_REFUNDED");
            assertThat(t.get("refund_status")).isEqualTo("FULL");
            assertThat((BigDecimal) t.get("refunded_amount")).isEqualByComparingTo(paid);
        });
        Map<String, Object> as = row(
                "SELECT aftersale_no, status, system_trigger, refund_total, refund_no FROM aftersale_order"
                        + " WHERE order_no = ?",
                orderNo);
        assertThat(as.get("status")).isEqualTo("REFUNDED");
        assertThat(as.get("system_trigger")).isEqualTo("BUYER_CANCEL_IN_COOLING");
        assertThat((BigDecimal) as.get("refund_total")).isEqualByComparingTo(paid); // 商品 + 税 + 运费全退
        assertRefundSucceeded((String) as.get("refund_no"), paid);
        assertThat(dec(
                        "SELECT refunded_amount FROM pay_order WHERE parent_order_no = ?",
                        column("SELECT parent_order_no FROM trade_order WHERE order_no = ?", orderNo)))
                .isEqualByComparingTo(paid);
        assertThat(deliveryStatuses(orderNo)).containsOnly("INTERCEPTED");
        assertThat(count("SELECT COUNT(*) FROM package WHERE order_no = ?", orderNo))
                .isZero(); // 从未买面单
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(stock(kettle, "committed")).isEqualByComparingTo(committedBefore));
        assertThat(stock(kettle, "available")).isEqualByComparingTo(availableBefore);

        // 账本：未发货，收入未确认；退款全部冲合同负债，合同负债余额为 0
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
            JsonNode rr =
                    adminOk("GET", "/api/admin/v1/settlement/ledger/revenue-recognition?orderNo=" + orderNo, null);
            assertThat(money(rr, "recognized")).isEqualByComparingTo("0");
            assertThat(rr.get("point").isNull()).isTrue();
            assertThat(money(rr, "refundedBeforeRecognition")).isEqualByComparingTo(money(rr, "deferredBooked"));
            assertThat(money(rr, "deferredBalance")).isEqualByComparingTo("0");
        });
        assertBalanced(journals(orderNo, "REFUND"));
        orders.add(orderNo);
    }

    // ---------------------------------------------------------------- A. 自动打单 → 出库 → 签收 → 退货 → 到仓退款

    @Test
    @Order(2)
    void autoLabelShipDeliverReturnAndRefundAtWarehouse() throws Exception {
        coolingMinutes(0);
        newBuyer("a");
        String orderNo = placeAndPay(Map.of(kettle, 1), "ctoken_exit3_a").get(0);
        long itemId = lng("SELECT item_id FROM order_item WHERE order_no = ?", orderNo);
        BigDecimal paid = dec("SELECT pay_amount FROM trade_order WHERE order_no = ?", orderNo);
        BigDecimal committed = stock(kettle, "committed");
        BigDecimal available = stock(kettle, "available");
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(deliveryStatuses(orderNo)).containsExactly("PENDING_LABEL"));

        // 自动打单：冷静期 0 → 本次任务即买面单（easypost-mock）
        jobs.autoLabel();
        assertThat(deliveryStatuses(orderNo)).containsExactly("LABELED");
        JsonNode pkg = outboundPackage(orderNo);
        String tracking = pkg.get("trackingNo").asString();
        assertThat(tracking).startsWith("9400");
        assertThat(body(buyer.get("/api/buyer/v1/orders/" + orderNo))
                        .get("status")
                        .asString())
                .isEqualTo("WAIT_SHIP");

        // 扫码出库：库存 committed − 1 + SHIP 流水，OrderShipped → SHIPPED，合同负债转收入
        HttpResponse<String> scanned =
                admin.post("/api/admin/v1/fulfillment/outbound/scan", "{\"trackingNo\":\"" + tracking + "\"}");
        assertThat(scanned.statusCode()).as(scanned.body()).isEqualTo(200);
        assertThat(body(scanned).get("allShipped").asBoolean()).isTrue();
        assertThat(stock(kettle, "committed")).isEqualByComparingTo(committed.subtract(BigDecimal.ONE));
        assertThat(count(
                        "SELECT COUNT(*) FROM stock_log WHERE biz_type = 'SHIP' AND biz_no = ?",
                        pkg.get("packageNo").asString()))
                .isEqualTo(1);
        assertThat(events.of(OrderShipped.class))
                .anySatisfy(e -> assertThat(e.orderNo()).isEqualTo(orderNo));
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(column("SELECT status FROM trade_order WHERE order_no = ?", orderNo))
                        .isEqualTo("SHIPPED"));
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
            JsonNode rr =
                    adminOk("GET", "/api/admin/v1/settlement/ledger/revenue-recognition?orderNo=" + orderNo, null);
            assertThat(rr.get("point").asString()).isEqualTo("SHIPPED");
            assertThat(money(rr, "recognized")).isPositive().isEqualByComparingTo(money(rr, "deferredBooked"));
            assertThat(money(rr, "deferredBalance")).isEqualByComparingTo("0");
        });
        JsonNode revenue = journals(orderNo, "REVENUE").get(0);
        assertBalanced(List.of(revenue));
        assertThat(posting(revenue, "DEFERRED_REVENUE", "D"))
                .isEqualByComparingTo(posting(revenue, "SELF_REVENUE", "C"));
        // 自营 COGS（检查表 D3，变更 iteration-4 #400）：包裹出库按 SHIP 流水的移动加权成本（入库单价 15.00）借 SELF_COGS 贷 INVENTORY_ASSET
        String packageNo = pkg.get("packageNo").asString();
        assertThat(dec("SELECT unit_cost FROM stock_log WHERE biz_type = 'SHIP' AND biz_no = ?", packageNo))
                .isEqualByComparingTo("15.00");
        JsonNode cogs = await().atMost(Duration.ofSeconds(20))
                .ignoreExceptions()
                .until(() -> journals(packageNo, "COGS").get(0), j -> true);
        assertBalanced(List.of(cogs));
        assertThat(posting(cogs, "SELF_COGS", "D")).isEqualByComparingTo("15.00");
        assertThat(posting(cogs, "INVENTORY_ASSET", "C")).isEqualByComparingTo("15.00");

        // 轨迹：模拟服务推进 + 自签 webhook → 揽收、签收 → OrderDelivered、行签收时间
        advance(tracking, "in_transit");
        advance(tracking, "delivered");
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
            assertThat(events.of(OrderDelivered.class))
                    .anySatisfy(e -> assertThat(e.orderNo()).isEqualTo(orderNo));
            assertThat(column("SELECT signed_at FROM order_item WHERE item_id = ?", itemId))
                    .isNotNull();
        });
        assertThat(deliveryStatuses(orderNo)).containsExactly("DELIVERED");

        // 退货：政策内自动批准、预付面单（商品为卖家包邮退，不扣面单费）
        JsonNode el = body(buyer.get("/api/buyer/v1/aftersales/eligibility?orderNo=" + orderNo + "&itemId=" + itemId));
        assertThat(el.get("policyIn").asBoolean()).isTrue();
        assertThat(el.get("returnMethods").toString()).contains("PREPAID_LABEL");
        String no = applyReturn(orderNo, itemId, 1);
        JsonNode label = await().atMost(Duration.ofSeconds(20))
                .until(
                        () -> body(buyer.get("/api/buyer/v1/aftersales/" + no + "/return-label")),
                        l -> l.hasNonNull("trackingNo"));
        String returnTracking = label.get("trackingNo").asString();

        // 退货揽收：退款额 > 首扫即退上限，不退款，等到仓
        advance(returnTracking, "in_transit");
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(events.of(ReturnShipmentScanned.class))
                        .anySatisfy(e -> assertThat(e.aftersaleNo()).isEqualTo(no)));
        Thread.sleep(500);
        assertThat(column("SELECT status FROM aftersale_order WHERE aftersale_no = ?", no))
                .isNotIn("REFUNDING", "REFUNDED");
        assertThat(count("SELECT COUNT(*) FROM refund_order WHERE biz_type = 'AFTERSALE' AND biz_no = ?", no))
                .isZero();

        // 退货签收（签收地 = 退货仓）→ 待验收 → 后台验收可二次销售 → 退款
        advance(returnTracking, "delivered");
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
            assertThat(events.of(ReturnShipmentSigned.class)).anySatisfy(e -> {
                assertThat(e.aftersaleNo()).isEqualTo(no);
                assertThat(e.signedZip()).isEqualTo(WAREHOUSE_ZIP);
                assertThat(e.riskFlag()).isNull();
            });
            assertThat(column("SELECT sub_node FROM aftersale_order WHERE aftersale_no = ?", no))
                    .isEqualTo("RECEIVED");
        });
        assertThat(count("SELECT COUNT(*) FROM refund_order WHERE biz_type = 'AFTERSALE' AND biz_no = ?", no))
                .isZero();
        BigDecimal expected = lineDetailSum(orderNo, itemId); // 整行退：行金额明细之和（商品 + 税），不含运费
        JsonNode inspected = adminOk(
                "POST",
                "/api/admin/v1/aftersales/" + no + "/inspect",
                Map.of("result", "RESELLABLE", "remark", "sealed", "restockItemIds", List.of(String.valueOf(itemId))));
        assertThat(inspected.get("status").asString()).isEqualTo("REFUNDING");
        await().atMost(Duration.ofSeconds(30))
                .untilAsserted(() -> assertThat(column("SELECT status FROM aftersale_order WHERE aftersale_no = ?", no))
                        .isEqualTo("REFUNDED"));
        Map<String, Object> as = row("SELECT refund_total, refund_no FROM aftersale_order WHERE aftersale_no = ?", no);
        assertThat((BigDecimal) as.get("refund_total")).isEqualByComparingTo(expected);
        assertRefundSucceeded((String) as.get("refund_no"), expected);
        // 回补可售（出库的那件退回）
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() ->
                        assertThat(stock(kettle, "available")).isEqualByComparingTo(available.add(BigDecimal.ONE)));
        assertThat(stock(kettle, "defective")).isEqualByComparingTo("0");
        // 退货入仓可售：RESTORE 流水按原出库成本记 unit_cost，ReturnRestocked → 冲回 COGS（借 INVENTORY_ASSET 贷 SELF_COGS）
        assertThat(dec("SELECT unit_cost FROM stock_log WHERE biz_type = 'RESTORE' AND biz_no = ?", no))
                .isEqualByComparingTo("15.00");
        JsonNode cogsBack = await().atMost(Duration.ofSeconds(20))
                .ignoreExceptions()
                .until(() -> journals(no, "COGS").get(0), j -> true);
        assertBalanced(List.of(cogsBack));
        assertThat(posting(cogsBack, "INVENTORY_ASSET", "D")).isEqualByComparingTo("15.00");
        assertThat(posting(cogsBack, "SELF_COGS", "C")).isEqualByComparingTo("15.00");
        // 交易：退款账本、部分退款（运费未退）、交付后不关单
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
            Map<String, Object> t =
                    row("SELECT status, refund_status, refunded_amount FROM trade_order WHERE order_no = ?", orderNo);
            assertThat((BigDecimal) t.get("refunded_amount")).isEqualByComparingTo(expected);
            assertThat(t.get("refund_status")).isEqualTo("PARTIAL");
            assertThat(t.get("status")).isEqualTo("SHIPPED");
        });
        assertThat(expected).isLessThan(paid);
        // 账本：已确认收入，退款冲收入
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
            JsonNode rr =
                    adminOk("GET", "/api/admin/v1/settlement/ledger/revenue-recognition?orderNo=" + orderNo, null);
            assertThat(money(rr, "refundedBeforeRecognition")).isEqualByComparingTo("0");
            assertThat(money(rr, "refundedAfterRecognition")).isPositive();
        });
        JsonNode refundJournal = journals(orderNo, "REFUND").get(0);
        assertBalanced(List.of(refundJournal));
        assertThat(posting(refundJournal, "SELF_REVENUE", "D")).isPositive();
        assertThat(posting(refundJournal, "DEFERRED_REVENUE", "D")).isEqualByComparingTo("0");
        assertThat(posting(refundJournal, "REFUND_SUSPENSE", "C")).isEqualByComparingTo(expected);
        orders.add(orderNo);
    }

    // ---------------------------------------------------------------- C. 满减 + 券，部分退货

    @Test
    @Order(3)
    void thresholdPromotionPlusCouponPartialReturnRefundsTheProratedAmount() throws Exception {
        coolingMinutes(0);
        newBuyer("c");
        Map<String, Object> scope = Map.of("offerIds", List.of(kettle, filter));
        String promotionId = adminOk(
                        "POST",
                        "/api/admin/v1/promotion/promotions",
                        Map.of(
                                "type",
                                "ORDER_THRESHOLD",
                                "name",
                                "Exit3 spend 100 save 10 " + tag,
                                "scope",
                                scope,
                                "tiers",
                                List.of(Map.of(
                                        "threshold", Map.of("amount", "100.00", "currency", "USD"),
                                        "discount", Map.of("amount", "10.00", "currency", "USD"))),
                                "startAt",
                                Instant.now().minusSeconds(60).toString(),
                                "budget",
                                Map.of("amount", "1000.00", "currency", "USD")))
                .get("id")
                .asString();
        adminOk("POST", "/api/admin/v1/promotion/promotions/" + promotionId + "/status", Map.of("status", "ACTIVE"));
        Map<String, Object> template = new HashMap<>();
        template.put("name", "Exit3 $5 off " + tag);
        template.put("type", "AMOUNT_OFF");
        template.put("faceValue", Map.of("amount", "5.00", "currency", "USD"));
        template.put("scope", scope);
        template.put("validityType", "RELATIVE");
        template.put("validDays", 30);
        template.put("distribution", "CLAIM");
        template.put("perUserLimit", 1);
        template.put("budget", Map.of("amount", "500.00", "currency", "USD"));
        String templateId = adminOk("POST", "/api/admin/v1/promotion/templates", template)
                .get("id")
                .asString();
        adminOk("POST", "/api/admin/v1/promotion/templates/" + templateId + "/status", Map.of("status", "ACTIVE"));
        try {
            String couponId = body(buyer.post(
                            "/api/buyer/v1/coupons/claim",
                            "{\"templateId\":\"" + templateId + "\",\"requestId\":\"claim-" + tag + "\"}"))
                    .get("couponId")
                    .asString();

            // 下单：水壶 × 1 + 滤芯 × 2 = 179.00，满减 10 + 券 5，自动选券
            String orderNo =
                    placeAndPay(Map.of(kettle, 1, filter, 2), "ctoken_exit3_c").get(0);
            String parent = column("SELECT parent_order_no FROM trade_order WHERE order_no = ?", orderNo);
            assertThat(dec("SELECT discount_amount FROM trade_order WHERE order_no = ?", orderNo))
                    .isEqualByComparingTo("15.00");
            assertThat(dec(
                            "SELECT COALESCE(SUM(amount), 0) FROM order_amount_detail WHERE order_no = ? AND type = 'ORDER_PROMO'",
                            orderNo))
                    .isEqualByComparingTo("-10.00");
            assertThat(dec(
                            "SELECT COALESCE(SUM(amount), 0) FROM order_amount_detail WHERE order_no = ? AND type = 'COUPON'",
                            orderNo))
                    .isEqualByComparingTo("-5.00");
            await().atMost(Duration.ofSeconds(20))
                    .untilAsserted(() -> assertThat(column("SELECT status FROM coupon WHERE id = ?", couponId))
                            .isEqualTo("USED"));

            // 打单、出库、签收（同一发货单一个包裹）
            jobs.autoLabel();
            String tracking = outboundPackage(orderNo).get("trackingNo").asString();
            assertThat(admin.post("/api/admin/v1/fulfillment/outbound/scan", "{\"trackingNo\":\"" + tracking + "\"}")
                            .statusCode())
                    .isEqualTo(200);
            advance(tracking, "in_transit");
            advance(tracking, "delivered");
            long filterItem = lng(
                    "SELECT item_id FROM order_item WHERE order_no = ? AND offer_id = ?",
                    orderNo,
                    Long.parseLong(filter));
            await().atMost(Duration.ofSeconds(20))
                    .untilAsserted(
                            () -> assertThat(column("SELECT signed_at FROM order_item WHERE item_id = ?", filterItem))
                                    .isNotNull());

            // 独立计算期望：滤芯行（2 件）金额明细之和 × 1 / 2，向下取整到分（专题“价格与金额一致性”§5 按件上限）
            Map<String, BigDecimal> lineDetail = new HashMap<>();
            jdbc.sql("SELECT type, SUM(amount) AS amount FROM order_amount_detail WHERE order_no = ? AND item_id = ?"
                            + " GROUP BY type")
                    .params(orderNo, filterItem)
                    .query()
                    .listOfRows()
                    .forEach(r -> lineDetail.put((String) r.get("type"), (BigDecimal) r.get("amount")));
            assertThat(lineDetail).containsKeys("ITEM_PRICE", "ORDER_PROMO", "COUPON", "TAX");
            assertThat(lineDetail.get("ITEM_PRICE")).isEqualByComparingTo("50.00");
            BigDecimal lineTotal = lineDetail.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add);
            BigDecimal expected = lineTotal.divide(BigDecimal.valueOf(2), 2, RoundingMode.DOWN);

            String no = applyReturn(orderNo, filterItem, 1);
            String returnTracking = await().atMost(Duration.ofSeconds(20))
                    .until(
                            () -> body(buyer.get("/api/buyer/v1/aftersales/" + no + "/return-label")),
                            l -> l.hasNonNull("trackingNo"))
                    .get("trackingNo")
                    .asString();
            advance(returnTracking, "in_transit");
            // 本单退款 ≤ $100、买家低风险：首扫即退（到仓后补验收）
            await().atMost(Duration.ofSeconds(30))
                    .untilAsserted(
                            () -> assertThat(column("SELECT status FROM aftersale_order WHERE aftersale_no = ?", no))
                                    .isEqualTo("REFUNDED"));
            Map<String, Object> as =
                    row("SELECT refund_total, refund_no FROM aftersale_order WHERE aftersale_no = ?", no);
            assertThat((BigDecimal) as.get("refund_total")).isEqualByComparingTo(expected);
            assertRefundSucceeded((String) as.get("refund_no"), expected);

            // 退款账本按组件拆回：优惠为负、不超过原值，合计 = 退款额
            await().atMost(Duration.ofSeconds(20))
                    .untilAsserted(() -> assertThat(dec(
                                    "SELECT COALESCE(SUM(amount), 0) FROM order_refund_detail WHERE order_no = ? AND item_id = ?",
                                    orderNo,
                                    filterItem))
                            .isEqualByComparingTo(expected));
            Map<String, BigDecimal> refunded = new HashMap<>();
            jdbc.sql(
                            "SELECT component, SUM(amount) AS amount FROM order_refund_detail WHERE order_no = ? AND item_id = ?"
                                    + " GROUP BY component")
                    .params(orderNo, filterItem)
                    .query()
                    .listOfRows()
                    .forEach(r -> refunded.put((String) r.get("component"), (BigDecimal) r.get("amount")));
            for (String c : List.of("ORDER_PROMO", "COUPON")) {
                assertThat(refunded.get(c)).as(c).isNegative();
                assertThat(refunded.get(c).abs())
                        .as(c)
                        .isLessThanOrEqualTo(lineDetail.get(c).abs());
                // 按比例（一半）向零取整，尾差不超过 1 分
                assertThat(refunded.get(c)
                                .subtract(lineDetail.get(c).divide(BigDecimal.valueOf(2), 2, RoundingMode.DOWN))
                                .abs())
                        .as(c)
                        .isLessThanOrEqualTo(new BigDecimal("0.01"));
            }
            assertThat(dec("SELECT refunded_amount FROM trade_order WHERE order_no = ?", orderNo))
                    .isEqualByComparingTo(expected);
            assertThat(column("SELECT refund_status FROM trade_order WHERE order_no = ?", orderNo))
                    .isEqualTo("PARTIAL");

            // 营销：记已退分摊（满减与券各自），券不退回（部分退款）
            await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
                assertThat(count("SELECT COUNT(*) FROM promotion_refund WHERE parent_order_no = ?", parent))
                        .isEqualTo(1);
                assertThat(dec(
                                "SELECT refunded_amount FROM promotion_usage WHERE parent_order_no = ? AND promo_kind = 'ORDER_PROMO'",
                                parent))
                        .isEqualByComparingTo(refunded.get("ORDER_PROMO").negate());
                assertThat(dec(
                                "SELECT refunded_amount FROM promotion_usage WHERE parent_order_no = ? AND promo_kind = 'COUPON'",
                                parent))
                        .isEqualByComparingTo(refunded.get("COUPON").negate());
            });
            assertThat(column("SELECT status FROM coupon WHERE id = ?", couponId))
                    .isEqualTo("USED");
            assertThat(events.of(CouponReturned.class))
                    .noneSatisfy(e -> assertThat(e.couponId()).isEqualTo(Long.parseLong(couponId)));
            assertThat(events.of(AftersaleRefunded.class))
                    .anySatisfy(e -> assertThat(e.aftersaleNo()).isEqualTo(no));
            assertBalanced(journals(orderNo, "REFUND"));

            // 到仓补验收（已退款的单签收后不迁移状态，后台仍可验收）：回补可售
            BigDecimal available = stock(filter, "available");
            advance(returnTracking, "delivered");
            await().atMost(Duration.ofSeconds(20))
                    .untilAsserted(() -> assertThat(
                                    column("SELECT signed_zip FROM return_shipment WHERE aftersale_no = ?", no))
                            .isEqualTo(WAREHOUSE_ZIP));
            assertThat(adminOk("GET", "/api/admin/v1/aftersales/" + no, null)
                            .get("actions")
                            .toString())
                    .contains("INSPECT");
            adminOk(
                    "POST",
                    "/api/admin/v1/aftersales/" + no + "/inspect",
                    Map.of(
                            "result",
                            "RESELLABLE",
                            "remark",
                            "ok",
                            "restockItemIds",
                            List.of(String.valueOf(filterItem))));
            await().atMost(Duration.ofSeconds(20))
                    .untilAsserted(() ->
                            assertThat(stock(filter, "available")).isEqualByComparingTo(available.add(BigDecimal.ONE)));
            assertThat(count("SELECT COUNT(*) FROM refund_order WHERE biz_type = 'AFTERSALE' AND biz_no = ?", no))
                    .isEqualTo(1); // 补验收不再退款
            orders.add(orderNo);
        } finally {
            adminOk("POST", "/api/admin/v1/promotion/promotions/" + promotionId + "/status", Map.of("status", "ENDED"));
            adminOk("POST", "/api/admin/v1/promotion/templates/" + templateId + "/status", Map.of("status", "ENDED"));
        }
    }

    // ---------------------------------------------------------------- 链路结束：巡检、借贷平衡、事件

    @Test
    @Order(4)
    void consistencyCheckFindsNoViolationsAndLedgerBalances() throws Exception {
        assertThat(orders).hasSize(3);
        assertNoStuckEventListeners();
        // 巡检范围是当日（洛杉矶）有变化的已付款子单：先确认三张子单都在范围内，“零命中”才有意义
        LocalDate today = LocalDate.now(LA);
        assertThat(count(
                        "SELECT COUNT(*) FROM trade_order WHERE paid_at IS NOT NULL AND updated_at >= ? AND updated_at < ?",
                        // 库内 DATETIME 为 UTC，与巡检服务一样按 UTC 的 LocalDateTime 比较（Timestamp 会按 JVM 时区换算）
                        java.time.LocalDateTime.ofInstant(today.atStartOfDay(LA).toInstant(), java.time.ZoneOffset.UTC),
                        java.time.LocalDateTime.ofInstant(
                                today.plusDays(1).atStartOfDay(LA).toInstant(), java.time.ZoneOffset.UTC)))
                .isGreaterThanOrEqualTo(3);
        assertThat(consistency.run(today)).isEmpty();
        assertThat(count("SELECT COUNT(*) FROM consistency_diff")).isZero();
        // 迭代 4：金额一致性巡检（父单应付 / 支付 / 渠道流水 / 账本；退款 = 交易退款账本 − 扣减项 / 退款单 / 渠道流水 / 账本）在真实链路上零差异
        assertThat(amountCheck.run(today)).isEmpty();
        assertThat(count("SELECT COUNT(*) FROM amount_check_diff")).isZero();
        // 一期收尾切片 O（#383）：库存每日对账在真实链路（预占、扣减、出库、拦截释放、退货回补、补发）上零差异
        assertThat(inventoryRecon.run(today)).as("inventory reconciliation").isEmpty();
        inventoryReconFlagsSeededDiffs(today);
        var snapshot = reconciliation.snapshot(today);
        assertThat(snapshot.zeroDiff()).as(snapshot.toString()).isTrue();
        // 当日分录发生额：借贷不平时接口返回 500 SETTLE_LEDGER_UNBALANCED
        JsonNode summary =
                adminOk("GET", "/api/admin/v1/settlement/ledger/daily-summary?businessDay=" + LocalDate.now(LA), null);
        assertThat(summary.size()).isPositive();
        BigDecimal debit = BigDecimal.ZERO;
        BigDecimal credit = BigDecimal.ZERO;
        for (JsonNode b : summary) {
            debit = debit.add(money(b, "debit"));
            credit = credit.add(money(b, "credit"));
        }
        assertThat(debit).isEqualByComparingTo(credit);
        financeReportsAndReconciliationViaAdmin(today);
        dashboardShowsTodosAndBusinessMetrics();
    }

    // ---------------------------------------------------------------- D. 退回发件人：按承运商原因决定重发或退款

    /**
     * 一期收尾切片 F（变更 iteration-4 #394，检查表 F1）：真实链路从轨迹 webhook 到售后。出库后轨迹推进到 return_to_sender，
     * 承运商文字为地址原因（status_detail 为通用的 return）→ 仓库扫到退回件，ReturnToSenderReceived.returnReason = ADDRESS
     * → 售后系统单停在 RTS_CHOICE 等买家选择免费重发或退款（#382）；拒收（status_detail = refused）→ REFUSED，直接退款、不提供重发。
     * 放在巡检（Order 4）之后，不影响其“三张子单零差异”的前提。
     */
    @Test
    @Order(5)
    void returnToSenderForAnAddressProblemOffersRedeliveryButRefusalRefunds() throws Exception {
        coolingMinutes(0);
        newBuyer("d");
        String address = returnedToSender(
                "ctoken_exit3_d",
                "return_to_sender&status_detail=return&message="
                        + URLEncoder.encode("Return to Sender - Insufficient Address", StandardCharsets.UTF_8));
        assertThat(events.of(ReturnToSenderReceived.class))
                .filteredOn(e -> e.orderNo().equals(address))
                .singleElement()
                .satisfies(e -> assertThat(e.returnReason()).isEqualTo("ADDRESS"));
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(column(
                                "SELECT sub_node FROM aftersale_order WHERE order_no = ? AND system_trigger = 'RETURN_TO_SENDER'",
                                address))
                        .isEqualTo("RTS_CHOICE"));

        String refused = returnedToSender("ctoken_exit3_e", "return_to_sender&status_detail=refused");
        assertThat(events.of(ReturnToSenderReceived.class))
                .filteredOn(e -> e.orderNo().equals(refused))
                .singleElement()
                .satisfies(e -> assertThat(e.returnReason()).isEqualTo("REFUSED"));
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(count(
                                "SELECT COUNT(*) FROM aftersale_order WHERE order_no = ? AND system_trigger = 'RETURN_TO_SENDER'",
                                refused))
                        .isEqualTo(1));
        assertThat(column(
                        "SELECT sub_node FROM aftersale_order WHERE order_no = ? AND system_trigger = 'RETURN_TO_SENDER'",
                        refused))
                .isNotEqualTo("RTS_CHOICE");
    }

    // ---------------------------------------------------------------- F. FTC 二次延迟（迭代 6 切片 6C，变更 iteration-5 #170–#175）

    /**
     * 首次延迟登录态同意 → 二次通知（须明确同意、截止 = 旧期限、邮件带免登录链接）→ 打开链接只读、上一次通知的令牌失效、伪造令牌 404 →
     * 经链接同意后再取消 → 售后系统单拦截 + stripe-mock 全额退款；另一单不回复 → 截止后不能再回复 → 任务自动取消并全额退款；后台看到每一次的状态。
     */
    @Test
    @Order(6)
    void renewedDelayNeedsExpressConsentThroughSignedLinkOtherwiseAutoCancelsAndRefunds() throws Exception {
        newBuyer("ftc");
        String email = "exit3.ftc." + tag + "@example.test";
        String waits = placeAndPay(Map.of(filter, 1), "ctoken_exit3_ftc1").get(0);
        String silent = placeAndPay(Map.of(filter, 1), "ctoken_exit3_ftc2").get(0);
        for (String o : List.of(waits, silent)) {
            await().atMost(Duration.ofSeconds(20))
                    .untilAsserted(() -> assertThat(deliveryStatuses(o)).containsExactly("PENDING_LABEL"));
            shipByIn(o, Duration.ofHours(1));
        }
        jobs.shipOverdue();
        for (String o : List.of(waits, silent)) {
            JsonNode first = body(buyer.get("/api/buyer/v1/orders/" + o + "/delay-notices"))
                    .get(0);
            assertThat(first.get("consentRequired").asBoolean()).isFalse();
            HttpResponse<String> ok = buyer.post(
                    "/api/buyer/v1/orders/" + o + "/delay-notices/respond",
                    "{\"deliveryNo\":\"" + first.get("deliveryNo").asString()
                            + "\",\"seq\":1,\"response\":\"CONSENT\"}");
            assertThat(ok.statusCode()).as(ok.body()).isEqualTo(200);
        }

        // 二次延迟：期限两天后到，已进入提前量（上次通知改到 10 天前，提前量上限不起作用）
        Map<String, Instant> oldShipBy = new HashMap<>();
        for (String o : List.of(waits, silent)) {
            jdbc.sql("UPDATE delivery_delay_notice SET sent_at = ? WHERE order_no = ?")
                    .params(utc(Instant.now().minus(Duration.ofDays(10))), o)
                    .update();
            oldShipBy.put(o, shipByIn(o, Duration.ofDays(2)));
        }
        jobs.shipOverdue();
        String waitsToken = token(waits, 2);
        String firstToken = token(waits, 1);
        String silentToken = token(silent, 2);

        // 上一次的同意不算这一次
        assertThat(column("SELECT delay_consent FROM delivery_order WHERE order_no = ?", waits))
                .isEqualTo("NONE");
        // 邮件正文的入口是免登录链接
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(mailBodies(email, "Action needed"))
                        .anySatisfy(b -> assertThat(b.replace("=\r\n", "")).contains("/delay-response?token=")));

        Browser stranger = new Browser();
        String path = "/api/buyer/v1/delay-responses";
        HttpResponse<String> opened =
                stranger.get(path + "?token=" + URLEncoder.encode(waitsToken, StandardCharsets.UTF_8));
        assertThat(opened.statusCode()).as(opened.body()).isEqualTo(200);
        assertThat(opened.headers().firstValue("Cache-Control").orElse("")).contains("no-store");
        assertThat(opened.body()).doesNotContain(email, "Unit FTC");
        JsonNode view = body(opened);
        assertThat(view.get("orderNo").asString()).isEqualTo(waits);
        assertThat(view.get("consentRequired").asBoolean()).isTrue();
        assertThat(view.get("outcome").asString()).isEqualTo("PENDING");
        assertThat(view.get("lines").get(0).get("title").asString()).contains("Exit3 Filter");
        // 截止 = 旧期限；打开链接不改变任何状态
        assertThat(Instant.parse(view.get("consentDeadlineAt").asString()))
                .isCloseTo(
                        oldShipBy.get(waits),
                        org.assertj.core.api.Assertions.within(1, java.time.temporal.ChronoUnit.SECONDS));
        assertThat(column("SELECT response FROM delivery_delay_notice WHERE order_no = ? AND seq = 2", waits))
                .isNull();

        assertThat(stranger.get(path + "?token=forged.token").statusCode()).isEqualTo(404);
        String bad = "{\"token\":\"" + waitsToken + "x\",\"response\":\"CANCEL\"}";
        assertThat(stranger.post(path, bad).statusCode()).isEqualTo(404);
        // 上一次通知的令牌只读，不能回复
        JsonNode stale = body(stranger.get(path + "?token=" + URLEncoder.encode(firstToken, StandardCharsets.UTF_8)));
        assertThat(stale.get("respondable").asBoolean()).isFalse();
        assertThat(stale.get("canCancel").asBoolean()).isFalse();
        assertThat(stranger.post(path, "{\"token\":\"" + firstToken + "\",\"response\":\"CANCEL\"}")
                        .statusCode())
                .isEqualTo(409);

        // 经链接同意（重复同一回复幂等），同意后发货前仍可取消
        for (int i = 0; i < 2; i++) {
            HttpResponse<String> consent =
                    stranger.post(path, "{\"token\":\"" + waitsToken + "\",\"response\":\"CONSENT\"}");
            assertThat(consent.statusCode()).as(consent.body()).isEqualTo(200);
            assertThat(body(consent).get("outcome").asString()).isEqualTo("CONSENTED");
        }
        assertThat(column("SELECT response_source FROM delivery_delay_notice WHERE order_no = ? AND seq = 2", waits))
                .isEqualTo("EMAIL_LINK");
        assertThat(column("SELECT delay_consent FROM delivery_order WHERE order_no = ?", waits))
                .isEqualTo("EXPRESS");
        HttpResponse<String> cancel = stranger.post(path, "{\"token\":\"" + waitsToken + "\",\"response\":\"CANCEL\"}");
        assertThat(cancel.statusCode()).as(cancel.body()).isEqualTo(200);
        assertThat(body(cancel).get("outcome").asString()).isEqualTo("DECLINED");
        assertRefundedInFull(waits);

        // 不回复：过截止不能再回复（读时判定，任务还没跑），任务自动取消并全额退款
        jdbc.sql("UPDATE delivery_delay_notice SET consent_deadline_at = ? WHERE order_no = ? AND seq = 2")
                .params(utc(Instant.now().minus(Duration.ofMinutes(1))), silent)
                .update();
        assertThat(stranger.post(path, "{\"token\":\"" + silentToken + "\",\"response\":\"CONSENT\"}")
                        .statusCode())
                .isEqualTo(409);
        jobs.delayConsent();
        assertRefundedInFull(silent);
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(
                        () -> assertThat(mailBodies(email, "has been canceled")).isNotEmpty());

        // 后台：每一次通知的结果与来源
        JsonNode adminWaits = adminOk("GET", "/api/admin/v1/fulfillment/orders/" + waits + "/delay-notices", null);
        assertThat(adminWaits.get(0).get("outcome").asString()).isEqualTo("CONSENTED");
        assertThat(adminWaits.get(0).get("consent").asString()).isEqualTo("EXPRESS");
        assertThat(adminWaits.get(0).get("responseSource").asString()).isEqualTo("BUYER_LOGIN");
        assertThat(adminWaits.get(1).get("outcome").asString()).isEqualTo("DECLINED");
        assertThat(adminWaits.get(1).get("responseSource").asString()).isEqualTo("EMAIL_LINK");
        JsonNode adminSilent = adminOk("GET", "/api/admin/v1/fulfillment/orders/" + silent + "/delay-notices", null);
        assertThat(adminSilent.get(1).get("outcome").asString()).isEqualTo("AUTO_CANCELED");
        assertThat(adminSilent.get(1).get("responseSource").asString()).isEqualTo("SYSTEM");
    }

    /** 把子单的当前发货期限改到 from now + d（承诺期限同步，避免落入超 30 天分支）；返回新期限。 */
    Instant shipByIn(String orderNo, Duration d) {
        Instant at = Instant.now().plus(d).truncatedTo(java.time.temporal.ChronoUnit.MILLIS);
        jdbc.sql("UPDATE delivery_order SET current_ship_by = ?, promised_ship_by = ? WHERE order_no = ?")
                .params(utc(at), utc(at), orderNo)
                .update();
        return at;
    }

    /** 库里一律 UTC；JDBC 的 Timestamp 按 JVM 时区写，这里显式给 UTC 墙上时间。 */
    static java.time.LocalDateTime utc(Instant at) {
        return java.time.LocalDateTime.ofInstant(at, java.time.ZoneOffset.UTC);
    }

    String token(String orderNo, int seq) {
        return events.of(com.yuanyuan.events.fulfillment.DelayNoticeSent.class).stream()
                .filter(e -> e.orderNo().equals(orderNo) && e.seq() == seq)
                .findFirst()
                .orElseThrow()
                .respondToken();
    }

    void assertRefundedInFull(String orderNo) {
        BigDecimal paid = dec("SELECT pay_amount FROM trade_order WHERE order_no = ?", orderNo);
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            Map<String, Object> t =
                    row("SELECT status, refund_status, refunded_amount FROM trade_order WHERE order_no = ?", orderNo);
            assertThat(t.get("status")).isEqualTo("CLOSED");
            assertThat(t.get("refund_status")).isEqualTo("FULL");
            assertThat((BigDecimal) t.get("refunded_amount")).isEqualByComparingTo(paid);
        });
        assertThat(column("SELECT system_trigger FROM aftersale_order WHERE order_no = ?", orderNo))
                .isEqualTo("SHIPMENT_DELAY");
        assertThat(deliveryStatuses(orderNo)).containsExactly("INTERCEPTED");
    }

    /** Mailpit 中发给该地址、主题含 subjectPart 的邮件正文。 */
    List<String> mailBodies(String email, String subjectPart) throws Exception {
        String base = "http://" + MAILPIT.getHost() + ":" + MAILPIT.getMappedPort(8025);
        String q = URLEncoder.encode("to:\"" + email + "\"", StandardCharsets.UTF_8);
        HttpResponse<String> found = raw.send(
                HttpRequest.newBuilder(URI.create(base + "/api/v1/search?query=" + q))
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        List<String> out = new ArrayList<>();
        for (JsonNode m : json.readTree(found.body()).get("messages")) {
            if (m.get("Subject").asString().contains(subjectPart)) {
                HttpResponse<String> full = raw.send(
                        HttpRequest.newBuilder(URI.create(
                                        base + "/api/v1/message/" + m.get("ID").asString()))
                                .GET()
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
                out.add(json.readTree(full.body()).get("Text").asString());
            }
        }
        return out;
    }

    /** 工作台“退回发件人途中”待办计数（直接取履约的 TodoCountApi，绕开 web-admin 30 秒缓存）。 */
    long returnedToSenderTodo() {
        return ctx.getBeansOfType(com.yuanyuan.common.todo.TodoCountApi.class).values().stream()
                .filter(c -> c.types().contains("RETURNED_TO_SENDER"))
                .findFirst()
                .orElseThrow()
                .countTodo(com.yuanyuan.common.todo.TodoScope.OPS, null, List.of("RETURNED_TO_SENDER"))
                .get("RETURNED_TO_SENDER");
    }

    /** 下单付款 → 自动打单 → 出库 → 揽收 → 按给定参数推进到退回发件人 → 仓库扫到退回件；返回子单号。 */
    String returnedToSender(String confirmationToken, String rtsQuery) throws Exception {
        String orderNo = placeAndPay(Map.of(filter, 1), confirmationToken).get(0);
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(deliveryStatuses(orderNo)).containsExactly("PENDING_LABEL"));
        jobs.autoLabel();
        String tracking = outboundPackage(orderNo).get("trackingNo").asString();
        HttpResponse<String> shipped =
                admin.post("/api/admin/v1/fulfillment/outbound/scan", "{\"trackingNo\":\"" + tracking + "\"}");
        assertThat(shipped.statusCode()).as(shipped.body()).isEqualTo(200);
        advance(tracking, "in_transit");
        advance(tracking, rtsQuery);
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(column(
                                "SELECT p.track_status FROM package p JOIN delivery_order d ON d.delivery_no = p.biz_no"
                                        + " WHERE d.order_no = ? AND p.direction = 'OUTBOUND'",
                                orderNo))
                        .isEqualTo("RETURN_TO_SENDER"));
        // 退回途中买家看到 “Returning to sender”（变更 iteration-5 #746）；暂停原因由 PackageReturnedToSender 异步写入，等它落库
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(body(buyer.get("/api/buyer/v1/orders/" + orderNo))
                                .get("returningToSender")
                                .asBoolean())
                        .isTrue());
        // 退回件不走扫码出库（变更 iteration-5 #747）：出库扫描拒绝并提示走退回签收
        HttpResponse<String> wrongDesk =
                admin.post("/api/admin/v1/fulfillment/outbound/scan", "{\"trackingNo\":\"" + tracking + "\"}");
        assertThat(wrongDesk.statusCode()).as(wrongDesk.body()).isEqualTo(409);
        assertThat(body(wrongDesk).get("code").asString()).isEqualTo("FUL_STATE_INVALID");
        long pendingBefore = returnedToSenderTodo();
        HttpResponse<String> back = admin.post(
                "/api/admin/v1/fulfillment/return-to-sender/receive", "{\"trackingNo\":\"" + tracking + "\"}");
        assertThat(back.statusCode()).as(back.body()).isEqualTo(200);
        // 退回签收后工作台“退回发件人途中”待办减一
        assertThat(returnedToSenderTodo()).isEqualTo(pendingBefore - 1);
        assertThat(body(back).get("orderNo").asString()).isEqualTo(orderNo);
        assertThat(body(back).get("alreadyReceived").asBoolean()).isFalse();
        HttpResponse<String> again = admin.post(
                "/api/admin/v1/fulfillment/return-to-sender/receive", "{\"trackingNo\":\"" + tracking + "\"}");
        assertThat(body(again).get("alreadyReceived").asBoolean()).isTrue();
        return orderNo;
    }

    /**
     * 一期收尾切片 O（变更 iteration-4 #386、#387）：工作台按权限返回全部待办卡片且各来源可用（计数非空），经营指标来自真实链路的
     * OrderPaid / AftersaleRefunded 累加：今日订单数 = 已付子单数、GMV 与退款为正、支付成功率与退款率有值、类目下钻带名称。
     */
    void dashboardShowsTodosAndBusinessMetrics() throws Exception {
        JsonNode d = adminOk("GET", "/api/admin/v1/dashboard", null);
        java.util.Set<String> types = new java.util.HashSet<>();
        for (JsonNode t : d.get("todos")) {
            types.add(t.get("type").asString());
            assertThat(t.get("count").isNull()).as(t.toString()).isFalse();
        }
        assertThat(types)
                .contains(
                        "LABEL_FAILED",
                        "WAIT_SELLER_AUDIT",
                        "STOCK_LOW",
                        "STOCK_COST_MISSING",
                        "REFUND_EXCEPTION_OPEN",
                        "CASE_UNASSIGNED",
                        "SUBMISSION_PENDING_REVIEW",
                        "CONSISTENCY_DIFF_OPEN",
                        "CLAIM_DEADLINE_SOON");
        JsonNode today = d.get("metrics").get("today");
        long paidToday = count(
                "SELECT COUNT(*) FROM trade_order WHERE paid_at IS NOT NULL AND paid_at >= ?",
                java.time.LocalDateTime.ofInstant(
                        LocalDate.now(LA).atStartOfDay(LA).toInstant(), java.time.ZoneOffset.UTC));
        assertThat(today.get("paidOrders").asLong()).isEqualTo(paidToday);
        assertThat(money(today, "gmv")).isPositive();
        assertThat(money(today, "refundAmount")).isPositive();
        assertThat(new BigDecimal(today.get("paySuccessRate").asString())).isPositive();
        assertThat(new BigDecimal(today.get("refundRate").asString())).isPositive();
        assertThat(d.get("metrics").get("daily")).hasSize(7);
        assertThat(d.get("metrics")
                        .get("topCategories")
                        .get(0)
                        .get("categoryName")
                        .asString())
                .isNotBlank();
    }

    /**
     * 库存对账发现人为造成的差异：库存行少一条流水（LEDGER 当日确认），committed 多出（COMMITTED 首日只记未确认，前一业务日也有才确认）；
     * 多出的 1 件按均价计价而账面没有，账实核对 VALUATION 同样报出（切片 D2 #408，与 COMMITTED 一样连续两日才确认）；
     * 复原后重跑同一业务日清掉未处置差异。
     */
    void inventoryReconFlagsSeededDiffs(LocalDate today) {
        Map<String, Object> row = jdbc.sql("SELECT offer_id, warehouse_id FROM stock ORDER BY id LIMIT 1")
                .query()
                .singleRow();
        long offer = ((Number) row.get("offer_id")).longValue();
        long wh = ((Number) row.get("warehouse_id")).longValue();
        jdbc.sql("UPDATE stock SET committed = committed + 1 WHERE offer_id = ? AND warehouse_id = ?")
                .params(offer, wh)
                .update();
        try {
            var diffs = inventoryRecon.run(today.minusDays(1));
            assertThat(diffs)
                    .extracting(d -> d.type().name())
                    .containsExactlyInAnyOrder("LEDGER", "COMMITTED", "VALUATION");
            assertThat(count(
                            "SELECT COUNT(*) FROM inventory_recon_diff WHERE business_day = ? AND confirmed = 1",
                            today.minusDays(1)))
                    .isEqualTo(1);
            inventoryRecon.run(today);
            assertThat(count(
                            "SELECT COUNT(*) FROM inventory_recon_diff WHERE business_day = ? AND confirmed = 1",
                            today))
                    .isEqualTo(3);
            assertThat(inventoryRecon.openConfirmed()).isEqualTo(4);
        } finally {
            jdbc.sql("UPDATE stock SET committed = committed - 1 WHERE offer_id = ? AND warehouse_id = ?")
                    .params(offer, wh)
                    .update();
        }
        assertThat(inventoryRecon.run(today)).isEmpty();
        assertThat(count("SELECT COUNT(*) FROM inventory_recon_diff WHERE business_day = ?", today))
                .isZero();
        jdbc.sql("DELETE FROM inventory_recon_diff").update();
    }

    /** 迭代 4 切片 1：财务报表、CSV 导出（审计）与每日对账汇总经管理后台接口，口径与账本交叉核对一致。 */
    void financeReportsAndReconciliationViaAdmin(LocalDate today) throws Exception {
        String range = "from=" + today + "&to=" + today;
        JsonNode tax = adminOk("GET", "/api/admin/v1/reports/finance/sales-tax?granularity=DAY&" + range, null);
        assertThat(tax.get("rows").size()).isPositive();
        for (JsonNode c : tax.get("checks")) {
            assertThat(c.get("matched").asBoolean()).as(c.toString()).isTrue();
        }
        JsonNode revenue = adminOk("GET", "/api/admin/v1/reports/finance/daily-revenue?" + range, null);
        for (JsonNode c : revenue.get("checks")) {
            assertThat(c.get("matched").asBoolean()).as(c.toString()).isTrue();
        }
        JsonNode day = revenue.get("rows").get(0);
        assertThat(money(day, "revenueRecognized")).isPositive();
        assertThat(money(day, "refundPaid")).isPositive();
        JsonNode ledger = adminOk("GET", "/api/admin/v1/reports/finance/ledger-balances?" + range, null);
        assertThat(ledger.get("balanced").asBoolean()).isTrue();
        HttpResponse<String> csv =
                admin.send("GET", "/api/admin/v1/reports/finance/ledger-balances.csv?" + range, null, false);
        assertThat(csv.statusCode()).as(csv.body()).isEqualTo(200);
        assertThat(csv.headers().firstValue("Content-Type").orElse("")).startsWith("text/csv");
        assertThat(csv.headers().firstValue("X-Content-SHA256").orElse("")).hasSize(64);
        assertThat(csv.body()).startsWith("account_code,account_name,opening,debit,credit,closing,currency");
        assertThat(count("SELECT COUNT(*) FROM operation_log WHERE action = 'report:finance:export'"))
                .isEqualTo(1);
        // 按支付方式拆分（迭代 5 切片 5E）：本链路全部经 stripe 收款与退款
        JsonNode methods = adminOk("GET", "/api/admin/v1/reports/finance/payment-methods?" + range, null);
        assertThat(methods.get("totals").toString()).contains("\"provider\":\"stripe\"");
        JsonNode stripeTotal = null;
        for (JsonNode t : methods.get("totals")) {
            if ("stripe".equals(t.get("provider").asString())) {
                stripeTotal = t;
            }
        }
        assertThat(money(stripeTotal, "collected")).isPositive();
        assertThat(money(stripeTotal, "refunded")).isPositive();
        HttpResponse<String> methodsCsv =
                admin.send("GET", "/api/admin/v1/reports/finance/payment-methods.csv?" + range, null, false);
        assertThat(methodsCsv.statusCode()).as(methodsCsv.body()).isEqualTo(200);
        assertThat(methodsCsv.body()).startsWith("business_day,provider,method,payments,collected");
        assertThat(admin.send("GET", "/api/admin/v1/reports/finance/unknown.csv?" + range, null, false)
                        .statusCode())
                .isEqualTo(404);
        assertThat(admin.send("GET", "/api/admin/v1/reports/finance/daily-revenue?from=bad&to=" + today, null, false)
                        .statusCode())
                .isEqualTo(400);
        assertThat(admin.send("GET", "/api/admin/v1/reports/finance/sales-tax?granularity=WEEK&" + range, null, false)
                        .statusCode())
                .isEqualTo(400);
        JsonNode recon = adminOk("GET", "/api/admin/v1/reports/reconciliation?businessDay=" + today, null);
        assertThat(recon.get("snapshot").asBoolean()).isTrue();
        assertThat(recon.get("summary").get("zeroDiff").asBoolean()).isTrue();
        assertThat(recon.get("zeroDiffStreak").asInt()).isEqualTo(1);
        assertThat(adminOk("GET", "/api/admin/v1/reports/reconciliation", null)
                        .get("businessDay")
                        .asString())
                .isEqualTo(today.minusDays(1).toString());
    }

    @AfterAll
    void restoreSetting() throws Exception {
        if (admin != null && originalSetting != null) {
            coolingMinutes(originalSetting.get("coolingMinutes").asInt());
        }
    }

    // ---------------------------------------------------------------- 工具：业务步骤

    /** 下单并经 stripe-mock + 自签 payment_intent.succeeded 付款；返回子单号。 */
    List<String> placeAndPay(Map<String, Integer> lines, String confirmationToken) throws Exception {
        for (Map.Entry<String, Integer> l : lines.entrySet()) {
            HttpResponse<String> add = buyer.post(
                    "/api/buyer/v1/cart/items",
                    "{\"offerId\":\"" + l.getKey() + "\",\"quantity\":\"" + l.getValue() + "\"}");
            assertThat(add.statusCode()).as(add.body()).isEqualTo(200);
        }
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
        JsonNode comps = page.get("components");
        String pay =
                comps.get("summary").get("data").get("payAmount").get("amount").asString();
        HttpResponse<String> r = buyer.post(
                "/api/buyer/v1/checkout/sessions/" + page.get("sid").asString() + "/submit",
                "{\"expectVersion\":" + page.get("version").asLong() + ",\"submitToken\":\""
                        + comps.get("submitBar").get("data").get("submitToken").asString()
                        + "\",\"expectedPayAmount\":{\"amount\":\"" + pay + "\",\"currency\":\"USD\"},"
                        + "\"paymentMethod\":{\"methodType\":\"CARD\",\"confirmationRef\":\"" + confirmationToken
                        + "\"}}");
        assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
        String parent = body(r).get("parentOrderNo").asString();
        List<String> orderNos = new ArrayList<>();
        body(r).get("orderNos").forEach(n -> orderNos.add(n.asString()));
        long cents = new BigDecimal(pay).movePointRight(2).longValueExact();
        HttpResponse<String> hook = stripeWebhook("{\"id\":\"evt_" + UUID.randomUUID()
                + "\",\"object\":\"event\",\"api_version\":\"2026-09-30.preview\",\"type\":\"payment_intent.succeeded\","
                + "\"created\":" + Instant.now().getEpochSecond() + ",\"data\":{\"object\":{\"id\":\""
                + paymentIntentOf(parent) + "\",\"object\":\"payment_intent\",\"amount\":" + cents
                + ",\"amount_received\":" + cents
                + ",\"currency\":\"usd\",\"status\":\"succeeded\",\"latest_charge\":\"ch_"
                + tag + confirmationToken + "\",\"metadata\":{}}}}");
        assertThat(hook.statusCode()).as(hook.body()).isEqualTo(200);
        await().atMost(Duration.ofSeconds(30))
                .untilAsserted(() -> assertThat(orderNos)
                        .allSatisfy(o -> assertThat(column("SELECT status FROM trade_order WHERE order_no = ?", o))
                                .isEqualTo("WAIT_SHIP")));
        assertThat(orderNos).hasSize(1);
        // 账本：付款凭证借贷平衡
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(
                        () -> assertThat(journals(orderNos.get(0), "PAY")).isNotEmpty());
        assertBalanced(journals(orderNos.get(0), "PAY"));
        return orderNos;
    }

    String applyReturn(String orderNo, long itemId, int qty) throws Exception {
        HttpResponse<String> applied = buyer.post(
                "/api/buyer/v1/aftersales",
                "{\"orderNo\":\"" + orderNo + "\",\"type\":\"RETURN_REFUND\",\"items\":[{\"itemId\":\"" + itemId
                        + "\",\"quantity\":\"" + qty + "\"}],\"reasonCode\":\"NO_LONGER_NEEDED\","
                        + "\"returnMethod\":\"PREPAID_LABEL\"}");
        assertThat(applied.statusCode()).as(applied.body()).isEqualTo(200);
        assertThat(body(applied).get("status").asString()).isEqualTo("WAIT_BUYER_RETURN"); // 政策内自动批准
        return body(applied).get("aftersaleNo").asString();
    }

    void coolingMinutes(int minutes) throws Exception {
        JsonNode s = adminOk("GET", "/api/admin/v1/fulfillment/settings", null);
        if (s.get("coolingMinutes").asInt() == minutes) {
            return;
        }
        HttpResponse<String> r = admin.send(
                "PUT",
                "/api/admin/v1/fulfillment/settings",
                "{\"autoLabelEnabled\":" + s.get("autoLabelEnabled").asBoolean() + ",\"coolingMinutes\":" + minutes
                        + ",\"labelMode\":\"" + s.get("labelMode").asString() + "\",\"shipTrigger\":\""
                        + s.get("shipTrigger").asString() + "\",\"showTrackingBeforePickup\":"
                        + s.get("showTrackingBeforePickup").asBoolean() + ",\"version\":"
                        + s.get("version").asInt()
                        + "}",
                true);
        assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
    }

    JsonNode outboundPackage(String orderNo) throws Exception {
        for (JsonNode p : adminOk("GET", "/api/admin/v1/fulfillment/orders/" + orderNo + "/packages", null)) {
            if ("OUTBOUND".equals(p.get("direction").asString())) {
                return p;
            }
        }
        throw new AssertionError("no outbound package for " + orderNo);
    }

    void assertRefundSucceeded(String refundNo, BigDecimal amount) {
        Map<String, Object> r = row("SELECT status, amount FROM refund_order WHERE refund_no = ?", refundNo);
        assertThat(r.get("status")).isEqualTo("SUCCEEDED");
        assertThat((BigDecimal) r.get("amount")).isEqualByComparingTo(amount);
    }

    BigDecimal lineDetailSum(String orderNo, long itemId) {
        return dec(
                "SELECT COALESCE(SUM(amount), 0) FROM order_amount_detail WHERE order_no = ? AND item_id = ?",
                orderNo,
                itemId);
    }

    List<String> deliveryStatuses(String orderNo) {
        return jdbc.sql("SELECT status FROM delivery_order WHERE order_no = ?")
                .param(orderNo)
                .query(String.class)
                .list();
    }

    BigDecimal stock(String offerId, String col) {
        return jdbc.sql("SELECT " + col + " FROM stock WHERE offer_id = ? AND warehouse_id = ?")
                .params(Long.parseLong(offerId), warehouse)
                .query(BigDecimal.class)
                .single();
    }

    // ---------------------------------------------------------------- 工具：账本

    List<JsonNode> journals(String orderNo, String bizType) throws Exception {
        List<JsonNode> out = new ArrayList<>();
        adminOk("GET", "/api/admin/v1/settlement/ledger/journals?bizType=" + bizType + "&bizNo=" + orderNo, null)
                .forEach(out::add);
        assertThat(out).as(bizType + " journal of " + orderNo).isNotEmpty();
        return out;
    }

    static void assertBalanced(List<JsonNode> journals) {
        for (JsonNode j : journals) {
            assertThat(sum(j, "D")).as(j.get("journalNo").asString()).isEqualByComparingTo(sum(j, "C"));
        }
    }

    static BigDecimal sum(JsonNode journal, String direction) {
        BigDecimal s = BigDecimal.ZERO;
        for (JsonNode p : journal.get("postings")) {
            if (direction.equals(p.get("direction").asString())) {
                s = s.add(new BigDecimal(p.get("amount").get("amount").asString()));
            }
        }
        return s;
    }

    static BigDecimal posting(JsonNode journal, String account, String direction) {
        BigDecimal s = BigDecimal.ZERO;
        for (JsonNode p : journal.get("postings")) {
            if (account.equals(p.get("accountCode").asString())
                    && direction.equals(p.get("direction").asString())) {
                s = s.add(new BigDecimal(p.get("amount").get("amount").asString()));
            }
        }
        return s;
    }

    static BigDecimal money(JsonNode node, String field) {
        JsonNode m = node.get(field);
        return m == null || m.isNull()
                ? BigDecimal.ZERO
                : new BigDecimal(m.get("amount").asString());
    }

    void assertNoStuckEventListeners() {
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(
                                jdbc.sql("SELECT listener_id FROM EVENT_PUBLICATION WHERE completion_date IS NULL"
                                                + " AND listener_id NOT LIKE 'com.yuanyuan.search.%'")
                                        .query(String.class)
                                        .list())
                        .isEmpty());
    }

    // ---------------------------------------------------------------- 工具：数据库只读

    String column(String sql, Object... params) {
        List<String> v =
                jdbc.sql(sql).params(params).query((rs, i) -> rs.getString(1)).list();
        return v.isEmpty() ? null : v.get(0);
    }

    BigDecimal dec(String sql, Object... params) {
        return jdbc.sql(sql).params(params).query(BigDecimal.class).single();
    }

    long lng(String sql, Object... params) {
        return jdbc.sql(sql).params(params).query(Long.class).single();
    }

    long count(String sql, Object... params) {
        return lng(sql, params);
    }

    Map<String, Object> row(String sql, Object... params) {
        return jdbc.sql(sql).params(params).query().singleRow();
    }

    String paymentIntentOf(String parent) {
        return column(
                "SELECT t.channel_payment_id FROM pay_transaction t JOIN pay_order o ON o.pay_no = t.pay_no"
                        + " WHERE o.parent_order_no = ? ORDER BY t.attempt_no DESC LIMIT 1",
                parent);
    }

    // ---------------------------------------------------------------- 工具：外部渠道（自签 webhook）

    HttpResponse<String> stripeWebhook(String payload) throws Exception {
        long ts = Instant.now().getEpochSecond();
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(STRIPE_WEBHOOK_SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        String sig = HexFormat.of().formatHex(mac.doFinal((ts + "." + payload).getBytes(StandardCharsets.UTF_8)));
        return raw.send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/webhooks/stripe"))
                        .header("Content-Type", "application/json")
                        .header("Stripe-Signature", "t=" + ts + ",v1=" + sig)
                        .POST(HttpRequest.BodyPublishers.ofString(payload))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    /**
     * 推进模拟服务的轨迹，并把它返回的 tracker 包成 EasyPost Event 自签投递到 /webhooks/logistics/easypost
     * （模拟服务回调不到测试进程的随机端口；dev 上由模拟服务自己投递到网关）。
     */
    void advance(String tracking, String status) throws Exception {
        HttpResponse<String> adv = raw.send(
                HttpRequest.newBuilder(
                                URI.create(mockBase() + "/_mock/trackers/" + tracking + "/advance?status=" + status))
                        .POST(HttpRequest.BodyPublishers.noBody())
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(adv.statusCode()).as(adv.body()).isEqualTo(200);
        String event = "{\"id\":\"evt_" + UUID.randomUUID()
                + "\",\"object\":\"Event\",\"mode\":\"test\",\"description\":\"tracker.updated\",\"result\":"
                + json.writeValueAsString(json.readTree(adv.body()).get("tracker")) + "}";
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(
                Normalizer.normalize(EASYPOST_WEBHOOK_SECRET, Normalizer.Form.NFKD)
                        .getBytes(StandardCharsets.UTF_8),
                "HmacSHA256"));
        String sig = "hmac-sha256-hex=" + HexFormat.of().formatHex(mac.doFinal(event.getBytes(StandardCharsets.UTF_8)));
        HttpResponse<String> r = raw.send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/webhooks/logistics/easypost"))
                        .header("Content-Type", "application/json")
                        .header("X-Hmac-Signature", sig)
                        .POST(HttpRequest.BodyPublishers.ofString(event))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
        assertThat(body(r).get("status").asString()).isEqualTo("PUBLISHED");
    }

    // ---------------------------------------------------------------- 工具：后台与买家

    static JsonNode action(JsonNode detail, String code) {
        for (JsonNode a : detail.get("actions")) {
            if (code.equals(a.get("code").asString())) {
                return a;
            }
        }
        throw new AssertionError("no action " + code + " in " + detail.get("actions"));
    }

    String offer(String leaf, String brand, String sku, String title, int weightLb, String price) throws Exception {
        String family = adminOk(
                        "POST",
                        "/api/admin/v1/product-library/families",
                        Map.of("categoryId", leaf, "brandId", brand, "name", title, "variantAttrIds", List.of()))
                .get("id")
                .asString();
        Map<String, Object> product = new HashMap<>();
        product.put("requestId", "exit3-" + tag + "-" + sku);
        product.put("familyId", family);
        product.put("type", "GOODS");
        product.put("modelNumber", "EXIT3-" + tag + "-" + sku);
        product.put("title", title);
        product.put("variantAttrs", List.of());
        product.put("attrs", List.of());
        product.put("weightLb", weightLb);
        product.put("mainImage", "http://localhost:9100/shop-media/product/" + sku + ".jpg");
        String productId = adminOk("POST", "/api/admin/v1/product-library/products", product)
                .get("productId")
                .asString();
        Map<String, Object> o = new HashMap<>();
        o.put("sellerSku", "EXIT3-" + tag + "-" + sku);
        o.put("productId", productId);
        o.put("fulfillmentType", "PHYSICAL");
        // 卖家包邮退：买家原因退货也不扣面单费，退款额只由金额明细决定
        o.put(
                "returnPolicy",
                Map.of("returnable", true, "returnDays", 30, "buyerPaysReturnShipping", false, "policyVersion", "v1"));
        o.put("publishIntent", true);
        String offerId =
                adminOk("POST", "/api/admin/v1/offers", o).get("offerId").asString();
        await().atMost(Duration.ofSeconds(20))
                .until(() -> count("SELECT COUNT(*) FROM stock WHERE offer_id = ?", Long.parseLong(offerId)) > 0);
        adminOk("POST", "/api/admin/v1/product-reviews/offers/" + offerId + "/content-review", Map.of("approve", true));
        adminOk(
                "POST",
                "/api/admin/v1/prices/changes",
                Map.of(
                        "requestId", UUID.randomUUID().toString(),
                        "reason", "exit3 chain",
                        "items",
                                List.of(Map.of(
                                        "offerId",
                                        offerId,
                                        "type",
                                        "REGULAR",
                                        "amount",
                                        Map.of("amount", price, "currency", "USD")))));
        return offerId;
    }

    long createWarehouse() throws Exception {
        JsonNode r = adminOk(
                "POST",
                "/api/admin/v1/inventory/warehouses",
                json.readTree("{\"code\":\"EX" + tag + "\",\"name\":\"Exit3 Edison NJ " + tag
                        + "\",\"type\":\"SELF_OPERATED\",\"operatorType\":\"PLATFORM\",\"line1\":\"1 Main St\","
                        + "\"city\":\"Edison\",\"state\":\"NJ\",\"postalCode\":\"" + WAREHOUSE_ZIP
                        + "\",\"timezone\":\"America/New_York\",\"cutoffTime\":\"14:00\",\"handlingDays\":1,"
                        + "\"capabilities\":[],\"priority\":1}"));
        return Long.parseLong(r.get("warehouseId").asString());
    }

    void inbound(String offerId, int qty) throws Exception {
        String no = adminOk(
                        "POST",
                        "/api/admin/v1/inventory/adjustments",
                        Map.of(
                                "requestId", UUID.randomUUID().toString(),
                                "warehouseId", String.valueOf(warehouse),
                                "type", "INBOUND",
                                "supplierName", "Exit3 Supplier",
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

    void login(Browser b, String email) throws Exception {
        HttpResponse<String> sent = b.post("/api/buyer/v1/auth/otp/send", "{\"email\":\"" + email + "\"}");
        assertThat(sent.statusCode()).as(sent.body()).isEqualTo(200);
        String challengeId = body(sent).get("challengeId").asString();
        String code = await().atMost(Duration.ofSeconds(20))
                .until(
                        () -> mails(email).stream()
                                .map(s -> {
                                    Matcher m = Pattern.compile("(\\d{6})").matcher(s);
                                    return m.find() ? m.group(1) : null;
                                })
                                .filter(c -> c != null)
                                .findFirst()
                                .orElse(null),
                        c -> c != null);
        HttpResponse<String> verified = b.post(
                "/api/buyer/v1/auth/otp/verify",
                "{\"challengeId\":\"" + challengeId + "\",\"email\":\"" + email + "\",\"code\":\"" + code + "\"}");
        assertThat(verified.statusCode()).as(verified.body()).isEqualTo(200);
    }

    String createAddress(Browser b, String line2) throws Exception {
        HttpResponse<String> r = b.post(
                "/api/buyer/v1/addresses",
                "{\"address\":{\"receiverName\":\"Exit Buyer\",\"phone\":\"+13035550100\",\"country\":\"US\","
                        + "\"region\":\"CO\",\"city\":\"Denver\",\"line1\":\"1600 Glenarm Pl\",\"line2\":\"" + line2
                        + "\",\"postalCode\":\"80202\"},"
                        + "\"verified\":false}");
        assertThat(r.statusCode()).as(r.body()).isEqualTo(201);
        return body(r).get("id").asString();
    }

    List<String> mails(String to) throws Exception {
        String q = URLEncoder.encode("to:\"" + to + "\"", StandardCharsets.UTF_8);
        HttpResponse<String> r = raw.send(
                HttpRequest.newBuilder(URI.create("http://" + MAILPIT.getHost() + ":" + MAILPIT.getMappedPort(8025)
                                + "/api/v1/search?query=" + q))
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        List<String> out = new ArrayList<>();
        for (JsonNode m : json.readTree(r.body()).path("messages")) {
            out.add(m.get("Subject").asString());
        }
        return out;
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
