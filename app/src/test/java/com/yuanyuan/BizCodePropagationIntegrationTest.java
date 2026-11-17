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
 * 业务身份全链路传递（平台 SPI 计划 A7，变更 platform-spi #65；不用替身：MySQL + Redis + stripe-mock + Mailpit + easypost-mock）：
 * 一笔实物订单从下单 → 支付 → 自动打单与出库 → 签收 → 退货到仓 → 退款，沿途 trade_order、pay_order、refund_order、
 * fulfillment_order、delivery_order、aftersale_order、ledger_journal、cs_case 每张单据的 biz_code 都与订单一致。
 *
 * <p>落单后、支付回调前把子单与支付单的身份改成已登记但解析器当前产生不了的 {@code dropship.self.vsmall.2c}（直发要等供应链 S1
 * 才会解析出来），证明下游各单据是沿事件与单据拷贝订单的身份，而不是按卖家与履约类型各自重算。随后核对经营指标按业务身份筛选
 * （含子身份）与指标的 biz 标签。场景准备与工具方法取自 {@link FulfillmentReturnChainIntegrationTest}。
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.flyway.enabled=true", "management.server.port=0"})
@ActiveProfiles({"web", "test"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class BizCodePropagationIntegrationTest {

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
        r.add("shop.channel.easypost.base-url", BizCodePropagationIntegrationTest::mockBase);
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

    @Autowired
    com.yuanyuan.report.api.OpsDashboardApi dashboard;

    @Autowired
    io.micrometer.core.instrument.MeterRegistry meters;

    static final String BIZ = "dropship.self.vsmall.2c";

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
        String root = adminOk("POST", "/api/admin/v1/catalog/categories", Map.of("name", "BizA7 Home " + tag))
                .get("id")
                .asString();
        String leaf = adminOk(
                        "POST",
                        "/api/admin/v1/catalog/categories",
                        Map.of("parentId", root, "name", "BizA7 Kitchen " + tag, "taxCode", "txcd_99999999"))
                .get("id")
                .asString();
        String brand = adminOk("POST", "/api/admin/v1/catalog/brands", Map.of("name", "BizA7brand " + tag))
                .get("id")
                .asString();
        kettle = offer(leaf, brand, "KTL", "BizA7 Kettle " + tag, 3, "129.00");
        filter = offer(leaf, brand, "FLT", "BizA7 Filter " + tag, 1, "25.00");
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
                        "{\"name\":\"BizA7 flat " + tag + "\",\"deliveryBy\":\"PLATFORM\",\"chargeMode\":\"FIXED\","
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
        login(buyer, "biza7." + scenario + "." + tag + "@example.test");
        addressId = createAddress(buyer, "Unit " + scenario.toUpperCase(java.util.Locale.ROOT));
    }

    // ---------------------------------------------------------------- B. 冷静期内取消立即退款

    // ---------------------------------------------------------------- 1. 下单 → 支付 → 发货 → 签收 → 退货退款

    @Test
    @Order(1)
    void everyDocumentAlongTheChainCarriesTheOrderBizCode() throws Exception {
        coolingMinutes(0);
        newBuyer("biz");
        String orderNo = placeAndPay(Map.of(kettle, 1), "ctoken_biz_a").get(0);
        String parent = column("SELECT parent_order_no FROM trade_order WHERE order_no = ?", orderNo);
        long itemId = lng("SELECT item_id FROM order_item WHERE order_no = ?", orderNo);
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(deliveryStatuses(orderNo)).containsExactly("PENDING_LABEL"));

        // 打单、扫码出库、轨迹签收
        jobs.autoLabel();
        assertThat(deliveryStatuses(orderNo)).containsExactly("LABELED");
        JsonNode pkg = outboundPackage(orderNo);
        String tracking = pkg.get("trackingNo").asString();
        String packageNo = pkg.get("packageNo").asString();
        HttpResponse<String> scanned =
                admin.post("/api/admin/v1/fulfillment/outbound/scan", "{\"trackingNo\":\"" + tracking + "\"}");
        assertThat(scanned.statusCode()).as(scanned.body()).isEqualTo(200);
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(column("SELECT status FROM trade_order WHERE order_no = ?", orderNo))
                        .isEqualTo("SHIPPED"));
        advance(tracking, "in_transit");
        advance(tracking, "delivered");
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(events.of(OrderDelivered.class))
                        .anySatisfy(e -> assertThat(e.orderNo()).isEqualTo(orderNo)));

        // 买家就该订单联系客服：工单取订单身份
        HttpResponse<String> kase = buyer.post(
                "/api/buyer/v1/cs/cases",
                "{\"requestId\":\"" + UUID.randomUUID() + "\",\"subType\":\"OTHER\",\"orderNo\":\"" + orderNo
                        + "\",\"subject\":\"Kettle question\",\"content\":\"How do I descale it?\"}");
        assertThat(kase.statusCode()).as(kase.body()).isBetween(200, 201);
        String caseNo = body(kase).get("caseNo").asString();

        // 退货：自动批准、预付面单 → 退货揽收、签收 → 后台验收可二次销售 → 退款
        String no = applyReturn(orderNo, itemId, 1);
        JsonNode label = await().atMost(Duration.ofSeconds(20))
                .until(
                        () -> body(buyer.get("/api/buyer/v1/aftersales/" + no + "/return-label")),
                        l -> l.hasNonNull("trackingNo"));
        String returnTracking = label.get("trackingNo").asString();
        advance(returnTracking, "in_transit");
        advance(returnTracking, "delivered");
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(
                        () -> assertThat(column("SELECT sub_node FROM aftersale_order WHERE aftersale_no = ?", no))
                                .isEqualTo("RECEIVED"));
        JsonNode inspected = adminOk(
                "POST",
                "/api/admin/v1/aftersales/" + no + "/inspect",
                Map.of("result", "RESELLABLE", "remark", "sealed", "restockItemIds", List.of(String.valueOf(itemId))));
        assertThat(inspected.get("status").asString()).isEqualTo("REFUNDING");
        await().atMost(Duration.ofSeconds(30))
                .untilAsserted(() -> assertThat(column("SELECT status FROM aftersale_order WHERE aftersale_no = ?", no))
                        .isEqualTo("REFUNDED"));
        String refundNo = column("SELECT refund_no FROM aftersale_order WHERE aftersale_no = ?", no);

        // 每张单据的 biz_code 与订单一致
        assertThat(column("SELECT biz_code FROM trade_order WHERE order_no = ?", orderNo))
                .isEqualTo(BIZ);
        assertThat(column("SELECT biz_code FROM pay_order WHERE parent_order_no = ?", parent))
                .isEqualTo(BIZ);
        assertThat(column("SELECT biz_code FROM refund_order WHERE refund_no = ?", refundNo))
                .isEqualTo(BIZ);
        assertThat(column("SELECT biz_code FROM fulfillment_order WHERE order_no = ?", orderNo))
                .isEqualTo(BIZ);
        assertThat(jdbc.sql("SELECT biz_code FROM delivery_order WHERE order_no = ?")
                        .param(orderNo)
                        .query(String.class)
                        .list())
                .isNotEmpty()
                .containsOnly(BIZ);
        assertThat(column("SELECT biz_code FROM aftersale_order WHERE aftersale_no = ?", no))
                .isEqualTo(BIZ);
        assertThat(column("SELECT biz_code FROM cs_case WHERE case_no = ?", caseNo))
                .isEqualTo(BIZ);

        // 凭证：付款与收款流水、转收入、出库成本、退款、退货入库冲回成本，凭证业务号为订单、父单、包裹、售后、退款或支付流水号
        List<String> bizNos = new ArrayList<>(List.of(orderNo, parent, packageNo, no, refundNo));
        String payNo = column("SELECT pay_no FROM pay_order WHERE parent_order_no = ?", parent);
        bizNos.addAll(jdbc.sql("SELECT flow_no FROM pay_flow WHERE pay_no = ?")
                .param(payNo)
                .query(String.class)
                .list());
        bizNos.addAll(jdbc.sql("SELECT biz_no FROM pay_flow WHERE pay_no = ? AND biz_no IS NOT NULL")
                .param(payNo)
                .query(String.class)
                .list());
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            List<Map<String, Object>> journals = jdbc.sql(
                            "SELECT biz_type, biz_no, biz_code FROM ledger_journal" + " WHERE biz_no IN (:nos)")
                    .param("nos", bizNos)
                    .query()
                    .listOfRows();
            assertThat(journals)
                    .extracting(j -> (String) j.get("biz_type"))
                    .contains("PAY", "REVENUE", "COGS", "REFUND");
            assertThat(journals)
                    .as("ledger_journal biz_code")
                    .allSatisfy(
                            j -> assertThat(j.get("biz_code")).as(j.toString()).isEqualTo(BIZ));
        });
        // 沿途子单级事件带同一身份
        assertThat(events.of(OrderShipped.class))
                .filteredOn(e -> e.orderNo().equals(orderNo))
                .isNotEmpty()
                .allSatisfy(e -> assertThat(e.bizCode()).isEqualTo(BIZ));
        assertThat(events.of(AftersaleRefunded.class))
                .filteredOn(e -> e.orderNo().equals(orderNo))
                .isNotEmpty()
                .allSatisfy(e -> assertThat(e.bizCode()).isEqualTo(BIZ));
        orders.add(orderNo);
    }

    // ---------------------------------------------------------------- 2. 经营指标按业务身份筛选与指标标签

    @Test
    @Order(2)
    void dashboardFiltersByBizIdentitySubtreeAndMetricsCarryTheBizTag() throws Exception {
        LocalDate today = LocalDate.now(LA);
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(
                                dashboard.metrics(today, 1L, BIZ).last7Days().paidOrders())
                        .isGreaterThanOrEqualTo(1));
        var all = dashboard.metrics(today, 1L, null).last7Days();
        var self = dashboard.metrics(today, 1L, "self.vsmall.2c").last7Days();
        var dropship = dashboard.metrics(today, 1L, BIZ).last7Days();
        var voucher = dashboard.metrics(today, 1L, "voucher.self.vsmall.2c").last7Days();
        // 选中节点含子身份：self.vsmall.2c 包含 dropship.self.vsmall.2c；兄弟身份不含
        assertThat(self.paidOrders()).isGreaterThanOrEqualTo(dropship.paidOrders());
        assertThat(all.paidOrders()).isGreaterThanOrEqualTo(self.paidOrders());
        assertThat(voucher.paidOrders()).isZero();
        assertThat(voucher.buyers()).isZero();
        assertThat(dropship.buyers()).isGreaterThanOrEqualTo(1);
        assertThat(dropship.refundAmount().amount()).isPositive();
        assertThat(dropship.paySuccessRate()).isNotNull();

        // 后台接口：可选身份随工作台返回，未登记的编码 400
        JsonNode view = adminOk("GET", "/api/admin/v1/dashboard?bizCode=" + BIZ, null);
        assertThat(view.get("metrics").get("last7Days").get("paidOrders").asInt())
                .isEqualTo(dropship.paidOrders());
        assertThat(view.get("bizIdentities").toString()).contains(BIZ, "self.vsmall.2c");
        HttpResponse<String> unknown = admin.get("/api/admin/v1/dashboard?bizCode=nope.vsmall.2c");
        assertThat(unknown.statusCode()).as(unknown.body()).isEqualTo(400);

        // 指标 biz 标签：支付成功、打单按支付单 / 发货单身份计数
        assertThat(meters.find("shop_payments")
                        .tag("outcome", "succeeded")
                        .tag("biz", BIZ)
                        .counters())
                .isNotEmpty();
        assertThat(meters.find("shop_label_attempts").tag("biz", BIZ).counters())
                .isNotEmpty();
        assertThat(meters.find("shop_refunds").tag("biz", BIZ).counters()).isNotEmpty();
    }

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
        // 落单与建支付单时按解析规则得到 self.vsmall.2c；支付回调前改成解析器产生不了的身份，下游单据若与之一致即为拷贝
        assertThat(column("SELECT biz_code FROM trade_order WHERE parent_order_no = ?", parent))
                .isEqualTo("self.vsmall.2c");
        assertThat(column("SELECT biz_code FROM pay_order WHERE parent_order_no = ?", parent))
                .isEqualTo("self.vsmall.2c");
        jdbc.sql("UPDATE trade_order SET biz_code = ? WHERE parent_order_no = ?")
                .params(BIZ, parent)
                .update();
        jdbc.sql("UPDATE pay_order SET biz_code = ? WHERE parent_order_no = ?")
                .params(BIZ, parent)
                .update();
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
        product.put("requestId", "biza7-" + tag + "-" + sku);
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
                        "reason", "biza7 chain",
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
                json.readTree("{\"code\":\"EX" + tag + "\",\"name\":\"BizA7 Edison NJ " + tag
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
                                "supplierName", "BizA7 Supplier",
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
