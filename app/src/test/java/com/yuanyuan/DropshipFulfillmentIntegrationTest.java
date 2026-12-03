package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.config.application.DbFeatureFlags;
import com.yuanyuan.events.aftersale.AftersaleRefunded;
import com.yuanyuan.events.aftersale.RefundedItem;
import com.yuanyuan.events.fulfillment.DelayNoticeSent;
import com.yuanyuan.events.fulfillment.InterceptResult;
import com.yuanyuan.events.fulfillment.ShipmentDelayed;
import com.yuanyuan.events.supply.PurchaseOrderFailed;
import com.yuanyuan.events.supply.SupplierClaimSettled;
import com.yuanyuan.fulfillment.api.DropshipIssueApi;
import com.yuanyuan.fulfillment.api.FulfillmentApi;
import com.yuanyuan.fulfillment.application.DropshipIssueService;
import com.yuanyuan.fulfillment.application.FulfillmentJobs;
import com.yuanyuan.fulfillment.application.SupplierHandoffService;
import com.yuanyuan.inventory.api.StockManageApi;
import com.yuanyuan.inventory.api.StockManageApi.SyncSupplierStockCommand;
import com.yuanyuan.report.api.FinanceReportApi;
import com.yuanyuan.settlement.api.LedgerQueryApi;
import com.yuanyuan.settlement.api.SettlementOpsApi;
import com.yuanyuan.supply.api.BindingApi;
import com.yuanyuan.supply.api.SourceCatalogApi;
import com.yuanyuan.supply.api.SupplierAdminApi;
import com.yuanyuan.supply.api.SupplyClaimApi;
import com.yuanyuan.supply.api.SupplyError;
import com.yuanyuan.supply.api.SupplyExceptionApi;
import com.yuanyuan.supply.api.SupplyExceptionApi.ExceptionView;
import com.yuanyuan.supply.application.CancelProcessor;
import com.yuanyuan.supply.application.PurchaseOrderSubmitter;
import com.yuanyuan.supply.application.SupplyInboxService;
import java.math.BigDecimal;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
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
import org.springframework.boot.data.redis.autoconfigure.DataRedisConnectionDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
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
 * 直发接入现有履约与逆向（平台 SPI 计划 S6，设计变更 platform-spi #370–#389）。不用替身：MySQL + Redis + stripe-mock + Mailpit + easypost-mock；
 * 货源提供方是 S2 的内存供应商测试包（连接 {@code s6-hook}：建单即受理、webhook 验签；没有声明付款后取消与提交后改址，所以已受理的取消走人工拦截工单）。
 * 交易、支付、库存、履约、售后、供应链全部为真实实现；worker 任务在 web 角色直接调用（交接、提交循环、收件箱、取消处理、超期扫描）。
 *
 * <ol>
 *   <li>冷静期内取消：同步拦截、退款完成，交接任务不为它建采购单
 *   <li>交接后取消：interceptDelivery 待定（pending），供应商侧取消成功 → InterceptResult 行成功、退款完成
 *   <li>交接后取消、供应商拒绝 → InterceptResult 行失败（OUTBOUND），售后关闭
 *   <li>改址：交接前生效（采购单带新地址）；提交后被拒（SUPPLIER_SUBMITTED，前台入口不可改，订单地址不变）
 *   <li>供应商录入运单号 → 订单已发货、买家能看到包裹、easypost-mock 注册 tracker；签收后退货入平台仓（不进虚拟仓）；
 *       「不喜欢」退款无索赔，「破损」退款生成索赔草稿
 *   <li>唯一货源缺货 → 登记新预计发货日 → 超期扫描发 ShipmentDelayed 与 DelayNoticeSent
 *   <li>（S7，Order 9）直发成本入账：开关关闭时只暂存；打开后补记与实时凭证金额等于采购单实付，索赔退回余额冲减成本，当日试算平衡
 *   <li>（S9，Order 10）没有索赔端口的供应商：提交 409 SUP_CLAIM_UNSUPPORTED，线下登记同意赔付 → SupplierClaimSettled(RECEIVABLE)，
 *       账本借 SUPPLIER_CLAIM_RECEIVABLE 贷 DROPSHIP_COGS
 * </ol>
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.flyway.enabled=true",
            "management.server.port=0",
            "S6_IT_WEBHOOK_SECRET=" + DropshipFulfillmentIntegrationTest.SUPPLY_SECRET,
            "shop.biz.connections.s6-hook.provider=memory",
            "shop.biz.connections.s6-hook.credentials[webhookSecret]=env:S6_IT_WEBHOOK_SECRET",
            "shop.biz.connections.s6-hook.settings[auto-pay]=true",
        })
@ActiveProfiles({"web", "test"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class DropshipFulfillmentIntegrationTest {

    static final String SUPPLY_SECRET = "whsec_s6_it_local_only";
    static final String STRIPE_WEBHOOK_SECRET = "whsec_test_local_only";
    static final String EASYPOST_WEBHOOK_SECRET = "easypost_whsec_test_local_only";
    static final String DROPSHIP = "dropship.self.vsmall.2c";
    static final String BUYER_EMAIL = "dropship.buyer@example.test";
    static final long SELLER = 1L;

    @SuppressWarnings("resource")
    static final GenericContainer<?> STRIPE_MOCK = SharedContainers.stripeMock();

    @SuppressWarnings("resource")
    static final GenericContainer<?> MAILPIT = SharedContainers.mailpit();

    @SuppressWarnings("resource")
    static final GenericContainer<?> EASYPOST = SharedContainers.easyPostMock();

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
        r.add("shop.channel.easypost.base-url", DropshipFulfillmentIntegrationTest::easypostBase);
    }

    static String easypostBase() {
        return "http://" + EASYPOST.getHost() + ":" + EASYPOST.getMappedPort(12112);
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
        Recorded dropshipRecorded() {
            return new Recorded();
        }
    }

    /** 只记录事件（事务结束后），不替代任何实现。 */
    static class Recorded {
        final List<DomainEvent> events = new CopyOnWriteArrayList<>();

        @RecordedAfterCommit
        public void on(DomainEvent e) {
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
    DbFeatureFlags flags;

    @Autowired
    Recorded recorded;

    @Autowired
    ApplicationContext ctx;

    @Autowired
    ApplicationEventPublisher publisher;

    @Autowired
    TransactionTemplate tx;

    @Autowired
    StockManageApi stockManage;

    @Autowired
    SupplierAdminApi supplierAdmin;

    @Autowired
    SourceCatalogApi catalog;

    @Autowired
    BindingApi bindings;

    @Autowired
    SupplyExceptionApi supplyExceptions;

    @Autowired
    PurchaseOrderSubmitter submitter;

    @Autowired
    SupplyInboxService inbox;

    @Autowired
    CancelProcessor cancels;

    @Autowired
    SupplierHandoffService handoffs;

    @Autowired
    DropshipIssueService dropshipIssues;

    @Autowired
    FulfillmentApi fulfillment;

    @Autowired
    SettlementOpsApi settlementOps;

    @Autowired
    SupplyClaimApi claimApi;

    @Autowired
    LedgerQueryApi ledgerQuery;

    @Autowired
    FinanceReportApi financeReports;

    FulfillmentJobs jobs;

    final JsonMapper json = JsonMapper.builder().build();
    final String tag = UUID.randomUUID().toString().substring(0, 6);
    final AtomicInteger seq = new AtomicInteger();
    final HttpClient raw = HttpClient.newHttpClient();
    Browser admin;
    Browser buyer;
    String addressId;
    long supplierWh;
    long defaultWh;
    long supplierId;
    String offerD;
    String productD;
    String offerOos;

    // ---------------------------------------------------------------- 0. 准备

    @Test
    @Order(0)
    void setUp() throws Exception {
        for (String f :
                List.of("inventory.supplier-warehouse", "supply.enabled", "supply.po.submit", "supply.handoff")) {
            setFlag(f, true);
        }
        jobs = ctx.getAutowireCapableBeanFactory().createBean(FulfillmentJobs.class);
        defaultWh = jdbc.sql("SELECT id FROM warehouse WHERE seller_id = 1 AND is_default = 1 AND type <> 'SUPPLIER'"
                        + " ORDER BY id LIMIT 1")
                .query(Long.class)
                .single();
        admin = new Browser();
        adminLogin(admin);
        HttpResponse<String> wh = admin.send(
                "POST",
                "/api/admin/v1/inventory/warehouses",
                "{\"code\":\"S6" + tag + "\",\"name\":\"Supplier Ontario " + tag
                        + "\",\"type\":\"SUPPLIER\",\"operatorType\":\"PLATFORM\",\"line1\":\"1 Supplier Way\","
                        + "\"city\":\"Ontario\",\"state\":\"CA\",\"postalCode\":\"91761\","
                        + "\"timezone\":\"America/Los_Angeles\",\"cutoffTime\":\"12:00\",\"handlingDays\":2,"
                        + "\"capabilities\":[],\"isDefault\":false}",
                true);
        assertThat(wh.statusCode()).as(wh.body()).isBetween(200, 299);
        supplierWh = Long.parseLong(body(wh).get("warehouseId").asString());

        String root = adminOk("POST", "/api/admin/v1/catalog/categories", Map.of("name", "Dropship " + tag))
                .get("id")
                .asString();
        String leaf = adminOk(
                        "POST",
                        "/api/admin/v1/catalog/categories",
                        Map.of("parentId", root, "name", "Lamps " + tag, "taxCode", "txcd_99999999"))
                .get("id")
                .asString();
        String brand = adminOk("POST", "/api/admin/v1/catalog/brands", Map.of("name", "S6brand " + tag))
                .get("id")
                .asString();
        String[] d = offer(family(leaf, brand, "Lamp"), "LMP", "Dropship Lamp " + tag);
        offerD = d[0];
        productD = d[1];
        String[] o = offer(family(leaf, brand, "Shade"), "SHD", "Dropship Shade " + tag);
        offerOos = o[0];
        adminOk("POST", "/api/admin/v1/prices/changes", priceChange(offerD, "129.00"));
        adminOk("POST", "/api/admin/v1/prices/changes", priceChange(offerOos, "19.00"));
        syncStock(offerD, productD, "200");
        syncStock(offerOos, o[1], "200");
        for (String id : List.of(offerD, offerOos)) {
            await().atMost(Duration.ofSeconds(20))
                    .untilAsserted(() -> assertThat(adminOk("GET", "/api/admin/v1/offers/" + id, null)
                                    .get("status")
                                    .asString())
                            .isEqualTo("ON_SHELF"));
        }
        adminOk(
                "POST",
                "/api/admin/v1/fulfillment/freight-templates",
                json.readTree("{\"name\":\"S6 flat " + tag + "\",\"deliveryBy\":\"PLATFORM\",\"chargeMode\":\"FIXED\","
                        + "\"isDefault\":true,\"rules\":[{\"serviceLevel\":\"STANDARD\",\"regionType\":\"ALL\","
                        + "\"undeliverable\":false,\"firstUnit\":\"1\",\"firstFee\":{\"amount\":\"5.99\",\"currency\":\"USD\"},"
                        + "\"priority\":10}]}"));

        // 供应链：内存供应商（登记虚拟仓）、连接、货源、绑定、承运商映射
        supplierId = supplierAdmin.createSupplier(new SupplierAdminApi.SaveSupplierCommand(
                "S6" + tag,
                "S6 memory supplier",
                "memory",
                Set.of("DROPSHIP_TO_CONSUMER"),
                "PREPAID_WALLET",
                "US",
                supplierWh,
                2,
                null,
                1L));
        supplierAdmin.createConnection(new SupplierAdminApi.SaveConnectionCommand(
                supplierId, "s6-hook", "secret:test/s6-hook", null, Map.of("note", "it"), null, null, 1L));
        bind(offerD, productD, "LMP-" + tag);
        bind(offerOos, o[1], "OOS-" + tag); // 内存供应商对 OOS- 开头的变体恒拒单缺货
        supplierAdmin.saveCarrierMapping(
                new SupplierAdminApi.SaveCarrierMappingCommand(supplierId, "usps", "USPS", true, 1L));

        buyer = new Browser();
        login(buyer, BUYER_EMAIL);
        addressId = createAddress("CO", "80202", "Denver", "1600 Glenarm Pl");
    }

    // ---------------------------------------------------------------- 1. 冷静期内取消

    @Test
    @Order(1)
    void cancelInCoolingCreatesNoPurchaseOrder() throws Exception {
        String orderNo = placeAndPay(offerD);
        assertThat(column("SELECT biz_code FROM trade_order WHERE order_no = ?", orderNo))
                .isEqualTo(DROPSHIP);
        Map<String, Object> d = delivery(orderNo);
        assertThat(d.get("ship_mode")).isEqualTo("SUPPLIER");
        assertThat(d.get("status")).isEqualTo("PENDING_LABEL");
        assertThat(d.get("auto_label_at")).as("交接时间 = 支付 + 冷静期").isNotNull();
        assertThat(d.get("work_instructions")).isNull();

        HttpResponse<String> r = buyer.post("/api/buyer/v1/orders/" + orderNo + "/cancel", "{\"reason\":\"oops\"}");
        assertThat(r.statusCode()).as(r.body()).isEqualTo(204);
        // 售后单异步建立：建好之前查询抛 EmptyResultDataAccessException，等待期间忽略（S8 门禁前发现的不稳定，断言不变）
        await().atMost(Duration.ofSeconds(30)).ignoreExceptions().untilAsserted(() -> {
            assertThat(column("SELECT status FROM aftersale_order WHERE order_no = ?", orderNo))
                    .isEqualTo("REFUNDED");
            assertThat(column("SELECT status FROM trade_order WHERE order_no = ?", orderNo))
                    .isEqualTo("CLOSED");
        });
        assertThat(delivery(orderNo).get("status")).isEqualTo("INTERCEPTED");
        assertThat(recorded.of(InterceptResult.class))
                .filteredOn(e -> e.orderNo().equals(orderNo))
                .singleElement()
                .satisfies(e -> assertThat(e.lines())
                        .allSatisfy(l -> assertThat(l.success()).isTrue()));

        // 冷静期过后交接任务照常运行：已拦截的发货单不交接
        expireCooling(orderNo);
        handoffs.runDue();
        assertThat(count("SELECT COUNT(*) FROM supply_purchase_order WHERE order_no = ?", orderNo))
                .isZero();
        assertThat(delivery(orderNo).get("supplier_po_no")).isNull();
    }

    // ---------------------------------------------------------------- 2. 交接后取消：供应商侧取消成功

    @Test
    @Order(2)
    void cancelAfterHandoffInterceptsAndReports() throws Exception {
        String orderNo = placeAndPay(offerD);
        String poNo = handOffAndAccept(orderNo);
        String aftersaleNo = cancelAfterCooling(orderNo);

        // 已受理、内存供应商没有声明付款后取消 → 人工拦截工单；运营联系供应商后给出结果
        ExceptionView ticket = interceptTicket(aftersaleNo);
        supplyExceptions.resolve(new SupplyExceptionApi.ResolveCommand(
                ticket.id(), ticket.version(), SupplyExceptionApi.Action.CLOSE, "supplier cancelled", true, 1L));
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            assertThat(recorded.of(InterceptResult.class))
                    .filteredOn(e -> e.aftersaleNo().equals(aftersaleNo))
                    .singleElement()
                    .satisfies(e -> assertThat(e.lines()).singleElement().satisfies(l -> {
                        assertThat(l.success()).isTrue();
                        assertThat(l.intercepted().value()).isEqualByComparingTo("1");
                    }));
            assertThat(column("SELECT status FROM aftersale_order WHERE aftersale_no = ?", aftersaleNo))
                    .isEqualTo("REFUNDED");
        });
        assertThat(delivery(orderNo).get("status")).isEqualTo("INTERCEPTED");
        assertThat(column("SELECT status FROM supply_purchase_order WHERE po_no = ?", poNo))
                .isEqualTo("CANCELLED");
        assertThat(column(
                        "SELECT JSON_EXTRACT(result, '$.pending') FROM delivery_intercept WHERE aftersale_no = ?",
                        aftersaleNo))
                .isEqualTo("false");
    }

    // ---------------------------------------------------------------- 3. 交接后取消：供应商拒绝

    @Test
    @Order(3)
    void supplierRefusingCancelFailsTheInterceptLine() throws Exception {
        String orderNo = placeAndPay(offerD);
        handOffAndAccept(orderNo);
        String aftersaleNo = cancelAfterCooling(orderNo);
        ExceptionView ticket = interceptTicket(aftersaleNo);
        supplyExceptions.resolve(new SupplyExceptionApi.ResolveCommand(
                ticket.id(), ticket.version(), SupplyExceptionApi.Action.CLOSE, "already packed", false, 1L));
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            assertThat(recorded.of(InterceptResult.class))
                    .filteredOn(e -> e.aftersaleNo().equals(aftersaleNo))
                    .singleElement()
                    .satisfies(e -> assertThat(e.lines()).singleElement().satisfies(l -> {
                        assertThat(l.success()).isFalse();
                        assertThat(l.reason()).isEqualTo("OUTBOUND");
                    }));
            // 售后把失败的行移出，整单失败即关闭
            assertThat(column("SELECT status FROM aftersale_order WHERE aftersale_no = ?", aftersaleNo))
                    .isEqualTo("CLOSED");
        });
        assertThat(count("SELECT COUNT(*) FROM aftersale_item WHERE aftersale_no = ?", aftersaleNo))
                .isZero();
        assertThat(delivery(orderNo).get("status")).isEqualTo("PENDING_LABEL");
        assertThat(count("SELECT COUNT(*) FROM refund_order WHERE biz_type = 'AFTERSALE' AND biz_no = ?", aftersaleNo))
                .isZero();
    }

    // ---------------------------------------------------------------- 4. 改址

    @Test
    @Order(4)
    void addressChangeBeforeHandoffAppliesAfterRejected() throws Exception {
        String orderNo = placeAndPay(offerD);
        String parent = column("SELECT parent_order_no FROM trade_order WHERE order_no = ?", orderNo);
        String moved = createAddress("CO", "80203", "Denver", "200 E Colfax Ave");
        HttpResponse<String> changed = buyer.send(
                "POST",
                "/api/buyer/v1/orders/parents/" + parent + "/address-change",
                "{\"addressId\":\"" + moved + "\",\"expectedVersion\":1}",
                true);
        assertThat(changed.statusCode()).as(changed.body()).isEqualTo(200);
        assertThat(delivery(orderNo).get("receiver_zip")).isEqualTo("80203");

        // 交接：采购单带新地址（新地址版本 2 来自改址后的发货单）
        String poNo = handOffAndAccept(orderNo);
        assertThat(column("SELECT ship_to_zip3 FROM supply_purchase_order WHERE po_no = ?", poNo))
                .isEqualTo("802");
        assertThat(intColumn("SELECT address_version FROM supply_purchase_order WHERE po_no = ?", poNo))
                .isEqualTo(2);

        // 已提交给供应商（内存供应商不支持提交后改址）：前台入口不可改；直接调 updateReceiver 得 SUPPLIER_SUBMITTED
        assertThat(fulfillment.checkAddressModifiable(orderNo)).isFalse();
        FulfillmentApi.UpdateReceiverResult r = fulfillment.updateReceiver(new FulfillmentApi.UpdateReceiverCommand(
                "AC-S6-" + tag,
                orderNo,
                new FulfillmentApi.PostalAddressDto(
                        "Dropship Buyer", null, "1 Elm St", null, "Denver", "CO", "80202", "US", "+13035550100"),
                2,
                3,
                false));
        assertThat(r.success()).isFalse();
        assertThat(r.failReason()).isEqualTo("SUPPLIER_SUBMITTED");
        // 买家改址被拒、订单与发货单地址不变
        HttpResponse<String> again = buyer.send(
                "POST",
                "/api/buyer/v1/orders/parents/" + parent + "/address-change",
                "{\"addressId\":\"" + addressId + "\",\"expectedVersion\":2}",
                true);
        assertThat(again.statusCode()).as(again.body()).isBetween(400, 499);
        assertThat(body(again).get("code").asString()).isEqualTo("TRADE_ADDRESS_LOCKED");
        assertThat(intColumn("SELECT address_version FROM trade_order WHERE order_no = ?", orderNo))
                .isEqualTo(2);
        assertThat(delivery(orderNo).get("receiver_zip")).isEqualTo("80203");
        assertThat(column("SELECT ship_to_zip3 FROM supply_purchase_order WHERE po_no = ?", poNo))
                .isEqualTo("802");
    }

    // ---------------------------------------------------------------- 5. 发货、追踪、退货入仓与索赔

    @Test
    @Order(5)
    void supplierShipmentShipsOrderAndSubscribesTracking() throws Exception {
        String orderNo = placeAndPay(offerD);
        String poNo = handOffAndAccept(orderNo);
        String tracking = "9400" + String.format("%018d", System.nanoTime() % 1_000_000_000_000_000_000L);
        shipBySupplier(poNo, tracking, "usps");

        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            assertThat(column("SELECT status FROM trade_order WHERE order_no = ?", orderNo))
                    .isEqualTo("SHIPPED");
            assertThat(delivery(orderNo).get("status")).isEqualTo("SHIPPED");
        });
        JsonNode trackingView = body(buyer.get("/api/buyer/v1/orders/" + orderNo + "/tracking"));
        assertThat(trackingView.toString()).contains(tracking);
        // 提交后经渠道订阅轨迹：easypost-mock 登记了这个运单号
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(raw.send(
                                        HttpRequest.newBuilder(
                                                        URI.create(easypostBase() + "/_mock/trackers/" + tracking))
                                                .GET()
                                                .build(),
                                        HttpResponse.BodyHandlers.ofString())
                                .statusCode())
                        .isEqualTo(200));
        // 直发出库不记库存价值（S1）：出库流水在虚拟仓
        assertThat(count(
                        "SELECT COUNT(*) FROM stock_log WHERE biz_type = 'SHIP' AND warehouse_id = ? AND offer_id = ?",
                        supplierWh,
                        Long.parseLong(offerD)))
                .isPositive();

        // 签收（承运商轨迹）
        advance(tracking, "in_transit");
        advance(tracking, "delivered");
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(delivery(orderNo).get("status")).isEqualTo("DELIVERED"));

        // 买家「不喜欢」退货（商品 $129 高于首扫即退上限 $100，到仓验收后才退款）：退货仓是平台默认仓（不是虚拟仓），到仓验收退款后库存回补在平台仓；不建索赔
        long itemId = longColumn("SELECT item_id FROM order_item WHERE order_no = ?", orderNo);
        HttpResponse<String> applied = buyer.post(
                "/api/buyer/v1/aftersales",
                "{\"orderNo\":\"" + orderNo + "\",\"type\":\"RETURN_REFUND\",\"items\":[{\"itemId\":\"" + itemId
                        + "\",\"quantity\":\"1\"}],\"reasonCode\":\"NO_LONGER_NEEDED\",\"returnMethod\":\"PREPAID_LABEL\"}");
        assertThat(applied.statusCode()).as(applied.body()).isEqualTo(200);
        String no = body(applied).get("aftersaleNo").asString();
        assertThat(longColumn("SELECT return_warehouse_id FROM aftersale_order WHERE aftersale_no = ?", no))
                .isEqualTo(defaultWh)
                .isNotEqualTo(supplierWh);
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
        BigDecimal before = stock(offerD, defaultWh, "available");
        BigDecimal supplierAvailable = stock(offerD, supplierWh, "available");
        JsonNode inspected = adminOk(
                "POST",
                "/api/admin/v1/aftersales/" + no + "/inspect",
                Map.of("result", "RESELLABLE", "remark", "ok", "restockItemIds", List.of(String.valueOf(itemId))));
        assertThat(inspected.get("status").asString()).isEqualTo("REFUNDING");
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            assertThat(column("SELECT status FROM aftersale_order WHERE aftersale_no = ?", no))
                    .isEqualTo("REFUNDED");
            assertThat(stock(offerD, defaultWh, "available")).isEqualByComparingTo(before.add(BigDecimal.ONE));
        });
        assertThat(stock(offerD, supplierWh, "available")).isEqualByComparingTo(supplierAvailable);
        assertThat(count(
                        "SELECT COUNT(*) FROM stock_log WHERE biz_type = 'RESTORE' AND biz_no = ? AND warehouse_id = ?",
                        no,
                        supplierWh))
                .isZero();
        await().atMost(Duration.ofSeconds(10))
                .untilAsserted(() -> assertThat(recorded.of(AftersaleRefunded.class))
                        .filteredOn(e -> e.aftersaleNo().equals(no))
                        .singleElement()
                        .satisfies(e -> assertThat(e.reasonCode()).isEqualTo("NO_LONGER_NEEDED")));
        Thread.sleep(500);
        assertThat(count("SELECT COUNT(*) FROM supply_claim WHERE claim_no = ?", no))
                .isZero();

        // 「破损」（卖家责任、发货后）退款 → 索赔草稿 + 待提交索赔工单
        String damaged = "AS-S6D-" + tag;
        tx.executeWithoutResult(t -> publisher.publishEvent(refunded(damaged, orderNo, itemId, "DAMAGED_IN_SHIPPING")));
        await().atMost(Duration.ofSeconds(20))
                .ignoreException(org.springframework.dao.EmptyResultDataAccessException.class)
                .untilAsserted(() -> {
                    Map<String, Object> claim = jdbc.sql(
                                    "SELECT c.status, c.type, c.reason_code, c.supplier_id, p.po_no FROM supply_claim c"
                                            + " JOIN supply_purchase_order p ON p.id = c.po_id WHERE c.claim_no = ?")
                            .param(damaged)
                            .query()
                            .singleRow();
                    assertThat(claim.get("status")).isEqualTo("DRAFT");
                    assertThat(claim.get("type")).isEqualTo("REFUND");
                    assertThat(claim.get("reason_code")).isEqualTo("DAMAGED_IN_SHIPPING");
                    assertThat(((Number) claim.get("supplier_id")).longValue()).isEqualTo(supplierId);
                    assertThat(claim.get("po_no")).isEqualTo(poNo);
                });
        assertThat(count(
                        "SELECT COUNT(*) FROM supply_exception WHERE type = 'CLAIM_PENDING' AND ref_id = ? AND status = 'OPEN'",
                        damaged))
                .isEqualTo(1);
        // 重放同一售后单号不重复建
        tx.executeWithoutResult(t -> publisher.publishEvent(refunded(damaged, orderNo, itemId, "DAMAGED_IN_SHIPPING")));
        Thread.sleep(500);
        assertThat(count("SELECT COUNT(*) FROM supply_claim WHERE claim_no = ?", damaged))
                .isEqualTo(1);
    }

    // ---------------------------------------------------------------- 6. 缺货触发延迟通知

    @Test
    @Order(6)
    void outOfStockTriggersDelayNotice() throws Exception {
        String orderNo = placeAndPay(offerOos);
        String deliveryNo = (String) delivery(orderNo).get("delivery_no");
        expireCooling(orderNo);
        handoffs.runDue();
        assertThat(delivery(orderNo).get("supplier_po_no")).isNotNull();
        await().atMost(Duration.ofSeconds(30))
                .pollInterval(Duration.ofMillis(300))
                .until(() -> {
                    submitter.runDue();
                    return recorded.of(PurchaseOrderFailed.class).stream()
                            .anyMatch(e -> e.deliveryNo().equals(deliveryNo));
                });
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
            Map<String, Object> d = delivery(orderNo);
            assertThat(d.get("registered_new_ship_by")).as("登记新预计发货日").isNotNull();
            assertThat(d.get("supplier_issue")).isEqualTo("OUT_OF_STOCK");
        });
        LocalDate registered = jdbc.sql("SELECT registered_new_ship_by FROM delivery_order WHERE delivery_no = ?")
                .param(deliveryNo)
                .query(LocalDate.class)
                .single();

        // 推进到通知提前量内（当前期限 1 小时后）→ 超期扫描发延迟通知
        jdbc.sql("UPDATE delivery_order SET current_ship_by = ? WHERE delivery_no = ?")
                .params(LocalDateTime.now(ZoneOffset.UTC).plusHours(1), deliveryNo)
                .update();
        jobs.shipOverdue();
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
            assertThat(recorded.of(ShipmentDelayed.class))
                    .anySatisfy(e -> assertThat(e.deliveryNo()).isEqualTo(deliveryNo));
            assertThat(recorded.of(DelayNoticeSent.class))
                    .anySatisfy(e -> assertThat(e.deliveryNo()).isEqualTo(deliveryNo));
        });
        assertThat(jdbc.sql("SELECT new_ship_by FROM delivery_delay_notice WHERE delivery_no = ?")
                        .param(deliveryNo)
                        .query(LocalDate.class)
                        .single())
                .isEqualTo(registered);
    }

    // ---------------------------------------------------------------- 7. 发货单待办与签收兜底（S8 platform-spi #397、#398）

    @Test
    @Order(7)
    void failedHandoffCanBeRetriedFromTheIssueList() throws Exception {
        String orderNo = placeAndPay(freshDropshipOffer("RTY"));
        String deliveryNo = (String) delivery(orderNo).get("delivery_no");
        jdbc.sql(
                        "UPDATE delivery_order SET supplier_issue = 'HANDOFF_FAILED', handoff_attempts = 5 WHERE delivery_no = ?")
                .param(deliveryNo)
                .update();
        assertThat(dropshipIssues.list("HANDOFF_FAILED", 500))
                .extracting(DropshipIssueApi.DropshipIssueView::deliveryNo)
                .contains(deliveryNo);
        DropshipIssueApi.DropshipIssueView v = dropshipIssues.retryHandoff(deliveryNo);
        assertThat(v.issue()).isNull();
        assertThat(v.handoffAttempts()).isZero();
        handoffs.runDue();
        assertThat(delivery(orderNo).get("supplier_po_no")).isNotNull();
        // 已交接的不能再重新交接，也没有待办可处理
        assertThatThrownBy(() -> dropshipIssues.retryHandoff(deliveryNo)).isInstanceOf(BizException.class);
        assertThatThrownBy(() -> dropshipIssues.resolve(deliveryNo)).isInstanceOf(BizException.class);
    }

    @Test
    @Order(8)
    void packagePastPromiseIsConfirmedBySupplierOrFlagged() throws Exception {
        String orderNo = placeAndPay(freshDropshipOffer("DLV"));
        String poNo = handOffAndAccept(orderNo);
        String tracking = "9400" + String.format("%018d", System.nanoTime() % 1_000_000_000_000_000_000L);
        shipBySupplier(poNo, tracking, "usps");
        await().atMost(Duration.ofSeconds(30))
                .untilAsserted(() -> assertThat(delivery(orderNo).get("status")).isEqualTo("SHIPPED"));
        String deliveryNo = (String) delivery(orderNo).get("delivery_no");
        LocalDateTime longAgo = LocalDateTime.now(ZoneOffset.UTC).minusDays(20);
        jdbc.sql("UPDATE delivery_order SET promised_delivery_latest = ? WHERE delivery_no = ?")
                .params(longAgo, deliveryNo)
                .update();
        jdbc.sql("UPDATE package SET outbound_at = ? WHERE biz_no = ? AND direction = 'OUTBOUND'")
                .params(longAgo, deliveryNo)
                .update();

        // 供应商没报签收：置待办，运营核实后标记已处理
        dropshipIssues.checkDeliveries(500);
        assertThat(delivery(orderNo).get("supplier_issue")).isEqualTo("DELIVERY_UNCONFIRMED");
        assertThat(dropshipIssues.resolve(deliveryNo).issue()).isNull();

        // 供应商报告过签收（采购单已签收）：按报告推进签收
        jdbc.sql("UPDATE supply_purchase_order SET status = 'DELIVERED' WHERE po_no = ?")
                .param(poNo)
                .update();
        assertThat(dropshipIssues.checkDeliveries(500)).isPositive();
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(delivery(orderNo).get("status")).isEqualTo("DELIVERED"));
        assertThat(delivery(orderNo).get("supplier_issue")).isNull();
    }

    // ---------------------------------------------------------------- 9. 直发成本入账（S7）

    @Test
    @Order(9)
    void dropshipCostIsStagedThenPostedAndTheLedgerBalances() throws Exception {
        assertThat(flags.isOn("settlement.dropship-cost")).isFalse(); // 迁移缺省关闭

        // 开关关闭：发货后只有暂存行，没有直发成本凭证
        String offer = freshDropshipOffer("CST");
        String orderA = placeAndPay(offer);
        String poA = handOffAndAccept(orderA);
        shipBySupplier(poA, "9400" + String.format("%018d", System.nanoTime() % 1_000_000_000_000_000_000L), "usps");
        String deliveryA = (String) delivery(orderA).get("delivery_no");
        String packageA = await().atMost(Duration.ofSeconds(30))
                .until(
                        () -> jdbc.sql("SELECT package_no FROM ledger_dropship_package WHERE delivery_no = ?")
                                .param(deliveryA)
                                .query(String.class)
                                .optional()
                                .orElse(null),
                        n -> n != null);
        await().atMost(Duration.ofSeconds(30))
                .until(() -> count("SELECT COUNT(*) FROM ledger_supplier_cost WHERE po_no = ?", poA) == 1);
        BigDecimal actualA = jdbc.sql("SELECT actual_total FROM supply_purchase_order WHERE po_no = ?")
                .param(poA)
                .query(BigDecimal.class)
                .single();
        assertThat(column("SELECT payment_mode FROM ledger_supplier_cost WHERE po_no = ?", poA))
                .isEqualTo("PREPAID_WALLET");
        Thread.sleep(500);
        assertThat(count(
                        "SELECT COUNT(*) FROM ledger_journal WHERE source_event_id = ?",
                        "settlement:dropship-cogs:" + packageA))
                .isZero();
        assertThat(count("SELECT COUNT(*) FROM ledger_posting WHERE account_code = 'DROPSHIP_COGS'"))
                .isZero();
        assertThatThrownBy(() -> settlementOps.postPendingDropshipCosts(null))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).errorCode().code())
                .isEqualTo("SETTLE_DROPSHIP_COST_DISABLED");

        // 打开开关并补记：凭证金额等于采购单实付，借 DROPSHIP_COGS 贷 SUPPLIER_PREPAID（预充值供应商）；再补一次不重复
        setFlag("settlement.dropship-cost", true);
        var backfill = settlementOps.postPendingDropshipCosts(null);
        assertThat(backfill.journals()).isPositive();
        assertThat(cogsPosting(packageA, "DROPSHIP_COGS", "D")).isEqualByComparingTo(actualA);
        assertThat(cogsPosting(packageA, "SUPPLIER_PREPAID", "C")).isEqualByComparingTo(actualA);
        assertThat(column(
                        "SELECT biz_code FROM ledger_journal WHERE source_event_id = ?",
                        "settlement:dropship-cogs:" + packageA))
                .isEqualTo(DROPSHIP);
        assertThat(settlementOps.postPendingDropshipCosts(null).journals()).isZero();
        assertThat(count(
                        "SELECT COUNT(*) FROM ledger_journal WHERE source_event_id = ?",
                        "settlement:dropship-cogs:" + packageA))
                .isEqualTo(1);

        // 开关打开后再走一笔：发货即出凭证
        String orderB = placeAndPay(offer);
        String poB = handOffAndAccept(orderB);
        shipBySupplier(poB, "9400" + String.format("%018d", System.nanoTime() % 1_000_000_000_000_000_000L), "usps");
        String deliveryB = (String) delivery(orderB).get("delivery_no");
        BigDecimal actualB = jdbc.sql("SELECT actual_total FROM supply_purchase_order WHERE po_no = ?")
                .param(poB)
                .query(BigDecimal.class)
                .single();
        String packageB = await().atMost(Duration.ofSeconds(30))
                .until(
                        () -> jdbc.sql("SELECT package_no FROM ledger_dropship_package WHERE delivery_no = ?"
                                        + " AND posted_journal_no IS NOT NULL")
                                .param(deliveryB)
                                .query(String.class)
                                .optional()
                                .orElse(null),
                        n -> n != null);
        assertThat(cogsPosting(packageB, "DROPSHIP_COGS", "D")).isEqualByComparingTo(actualB);
        // 直发包裹不走自营 COGS（没有 SELF_COGS / INVENTORY_ASSET 分录）
        assertThat(cogsPosting(packageB, "SELF_COGS", "D")).isEqualByComparingTo(BigDecimal.ZERO);

        // 索赔退回余额（S9 发布；这里直接发事件）：借 SUPPLIER_PREPAID 贷 DROPSHIP_COGS；重放不重复
        String claimNo = "CL-S7-" + tag;
        SupplierClaimSettled settled = new SupplierClaimSettled(
                DomainEvent.newEventId(),
                claimNo,
                Instant.now(),
                claimNo,
                poB,
                orderB,
                "AS-" + claimNo,
                supplierId,
                Money.usd("12.30"),
                SupplierClaimSettled.REFUND_TO_BALANCE,
                DROPSHIP);
        tx.executeWithoutResult(t -> publisher.publishEvent(settled));
        await().atMost(Duration.ofSeconds(20))
                .until(() -> count(
                                "SELECT COUNT(*) FROM ledger_journal WHERE biz_type = 'SUPPLIER_CLAIM' AND biz_no = ?",
                                claimNo)
                        == 1);
        assertThat(jdbc.sql("SELECT p.amount FROM ledger_posting p JOIN ledger_journal j ON j.journal_no = p.journal_no"
                                + " WHERE j.biz_no = ? AND p.account_code = 'DROPSHIP_COGS' AND p.direction = 'C'")
                        .param(claimNo)
                        .query(BigDecimal.class)
                        .single())
                .isEqualByComparingTo("12.30");
        tx.executeWithoutResult(t -> publisher.publishEvent(new SupplierClaimSettled(
                DomainEvent.newEventId(),
                claimNo,
                Instant.now(),
                claimNo,
                poB,
                orderB,
                "AS-" + claimNo,
                supplierId,
                Money.usd("12.30"),
                SupplierClaimSettled.REFUND_TO_BALANCE,
                DROPSHIP)));
        Thread.sleep(800);
        assertThat(count(
                        "SELECT COUNT(*) FROM ledger_journal WHERE biz_type = 'SUPPLIER_CLAIM' AND biz_no = ?",
                        claimNo))
                .isEqualTo(1);

        // 试算平衡：当日汇总不抛 SETTLE_LEDGER_UNBALANCED，科目余额报表 balanced
        LocalDate today = LocalDate.now(java.time.ZoneId.of("America/Los_Angeles"));
        assertThat(ledgerQuery.dailySummary(today)).isNotEmpty();
        assertThat(financeReports.ledgerBalances(today.minusDays(1), today).balanced())
                .isTrue();
        setFlag("settlement.dropship-cost", false);
    }

    // ---------------------------------------------------------------- 10. 线下索赔（S9）

    @Test
    @Order(10)
    void offlineClaimIsRecordedAndBookedAsReceivable() {
        setFlag("supply.claims", true);
        setFlag("settlement.dropship-cost", true);
        String claimNo = "AS-S6D-" + tag; // Order 5 的「破损」退款建的草稿（内存供应商，没有索赔端口）
        SupplyClaimApi.ClaimView draft = claimApi.get(claimNo);
        assertThat(draft.status()).isEqualTo("DRAFT");
        assertThat(draft.supportsClaims()).isFalse();
        assertThat(draft.deadlineAt()).isNotNull();
        assertThatThrownBy(() -> claimApi.submit(
                        claimNo,
                        new SupplyClaimApi.ClaimSubmitCommand(
                                "REFUND", Money.usd("5.00"), null, "damaged", List.of(), 1L)))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).errorCode())
                .isEqualTo(SupplyError.SUP_CLAIM_UNSUPPORTED);
        SupplyClaimApi.ClaimView done = claimApi.recordOffline(
                claimNo, new SupplyClaimApi.OfflineResultCommand(true, Money.usd("5.00"), "supplier credit note", 1L));
        assertThat(done.status()).isEqualTo("APPROVED");
        assertThat(done.settlementType()).isEqualTo(SupplierClaimSettled.RECEIVABLE);
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
            assertThat(recorded.of(SupplierClaimSettled.class))
                    .filteredOn(e -> e.claimNo().equals(claimNo))
                    .singleElement()
                    .satisfies(e -> assertThat(e.settledAmount()).isEqualTo(Money.usd("5.00")));
            assertThat(jdbc.sql(
                                    "SELECT p.amount FROM ledger_posting p JOIN ledger_journal j ON j.journal_no = p.journal_no"
                                            + " WHERE j.biz_type = 'SUPPLIER_CLAIM' AND j.biz_no = ? AND p.account_code = 'SUPPLIER_CLAIM_RECEIVABLE'"
                                            + " AND p.direction = 'D'")
                            .param(claimNo)
                            .query(BigDecimal.class)
                            .single())
                    .isEqualByComparingTo("5.00");
        });
        assertThat(count(
                        "SELECT COUNT(*) FROM supply_exception WHERE type = 'CLAIM_PENDING' AND ref_id = ? AND status = 'OPEN'",
                        claimNo))
                .isZero();
        setFlag("settlement.dropship-cost", false);
        setFlag("supply.claims", false);
    }

    // ---------------------------------------------------------------- 11. 直发包裹退回发件人（S11）

    /** 货退回供应商，平台仓不会扫到：轨迹报退回发件人即自动登记并退款，不回补任何库存，生成向供应商的索赔草稿。 */
    @Test
    @Order(11)
    void returnedToSupplierRefundsWithoutRestockAndDraftsAClaim() throws Exception {
        String offer = freshDropshipOffer("RTS");
        String orderNo = placeAndPay(offer);
        String poNo = handOffAndAccept(orderNo);
        String tracking = "9400" + String.format("%018d", System.nanoTime() % 1_000_000_000_000_000_000L);
        shipBySupplier(poNo, tracking, "usps");
        await().atMost(Duration.ofSeconds(30))
                .untilAsserted(() -> assertThat(delivery(orderNo).get("status")).isEqualTo("SHIPPED"));
        BigDecimal supplierAvailable = stock(offer, supplierWh, "available");
        BigDecimal platformAvailable = stock(offer, defaultWh, "available");

        advance(tracking, "in_transit");
        advance(tracking, "return_to_sender&status_detail=refused");

        String aftersaleNo = await().atMost(Duration.ofSeconds(30))
                .until(
                        () -> jdbc.sql("SELECT aftersale_no FROM aftersale_order WHERE order_no = ?"
                                        + " AND system_trigger = 'RETURN_TO_SENDER'")
                                .param(orderNo)
                                .query(String.class)
                                .optional()
                                .orElse(null),
                        n -> n != null);
        await().atMost(Duration.ofSeconds(30))
                .untilAsserted(() -> assertThat(
                                column("SELECT status FROM aftersale_order WHERE aftersale_no = ?", aftersaleNo))
                        .isEqualTo("REFUNDED"));
        // 待办「退回发件人」不再计入（已登记）
        assertThat(column("SELECT risk_flag FROM package WHERE tracking_no = ?", tracking))
                .isEqualTo("RTS_RECEIVED");
        // 货在供应商处：虚拟仓与平台仓都不回补
        assertThat(count("SELECT COUNT(*) FROM stock_log WHERE biz_no = ?", aftersaleNo))
                .isZero();
        assertThat(stock(offer, supplierWh, "available")).isEqualByComparingTo(supplierAvailable);
        assertThat(stock(offer, defaultWh, "available")).isEqualByComparingTo(platformAvailable);
        // 索赔草稿对准原采购单，并开待提交工单（退回原因的责任方是买家，也要向供应商追偿）
        await().atMost(Duration.ofSeconds(20))
                .ignoreException(org.springframework.dao.EmptyResultDataAccessException.class)
                .untilAsserted(() -> {
                    Map<String, Object> claim = jdbc.sql(
                                    "SELECT c.status, c.type, c.reason_code, p.po_no FROM supply_claim c"
                                            + " JOIN supply_purchase_order p ON p.id = c.po_id WHERE c.claim_no = ?")
                            .param(aftersaleNo)
                            .query()
                            .singleRow();
                    assertThat(claim.get("status")).isEqualTo("DRAFT");
                    assertThat(claim.get("type")).isEqualTo("REFUND");
                    assertThat(claim.get("reason_code")).isEqualTo("RETURN_TO_SENDER");
                    assertThat(claim.get("po_no")).isEqualTo(poNo);
                });
        assertThat(count(
                        "SELECT COUNT(*) FROM supply_exception WHERE type = 'CLAIM_PENDING' AND ref_id = ? AND status = 'OPEN'",
                        aftersaleNo))
                .isEqualTo(1);

        // 退款后交易解除「退回发件人」的自动完成暂停
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(
                        () -> assertThat(count("SELECT COUNT(*) FROM auto_complete_hold WHERE order_no = ?", orderNo))
                                .isZero());

        // 之后的轨迹不重复登记
        advance(tracking, "return_to_sender&status_detail=refused");
        Thread.sleep(800);
        assertThat(count("SELECT COUNT(*) FROM aftersale_order WHERE order_no = ?", orderNo))
                .isEqualTo(1);
        assertThat(recorded.of(com.yuanyuan.events.fulfillment.ReturnToSenderReceived.class))
                .filteredOn(e -> e.orderNo().equals(orderNo))
                .hasSize(1);
    }

    // ---------------------------------------------------------------- 12. 直发退货成本冲回（S11）

    /** 可售退货进平台仓：按采购货款单价（不含发给买家的运费）计价，借 INVENTORY_ASSET、贷 DROPSHIP_COGS，不记盘盈、不冲 SELF_COGS。 */
    @Test
    @Order(12)
    void resellableDropshipReturnReversesDropshipCogsAtGoodsCost() throws Exception {
        setFlag("settlement.dropship-cost", true);
        String offer = freshDropshipOffer("RVS", "129.00");
        String orderNo = placeAndPay(offer);
        String poNo = handOffAndAccept(orderNo);
        String tracking = "9400" + String.format("%018d", System.nanoTime() % 1_000_000_000_000_000_000L);
        shipBySupplier(poNo, tracking, "usps");
        String deliveryNo = (String) delivery(orderNo).get("delivery_no");
        await().atMost(Duration.ofSeconds(30))
                .until(() -> count(
                                "SELECT COUNT(*) FROM ledger_dropship_package WHERE delivery_no = ? AND posted_journal_no IS NOT NULL",
                                deliveryNo)
                        == 1);
        advance(tracking, "in_transit");
        advance(tracking, "delivered");
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(delivery(orderNo).get("status")).isEqualTo("DELIVERED"));
        assertThat(count("SELECT COUNT(*) FROM offer_cost WHERE offer_id = ?", Long.parseLong(offer)))
                .isZero();

        long itemId = longColumn("SELECT item_id FROM order_item WHERE order_no = ?", orderNo);
        HttpResponse<String> applied = buyer.post(
                "/api/buyer/v1/aftersales",
                "{\"orderNo\":\"" + orderNo + "\",\"type\":\"RETURN_REFUND\",\"items\":[{\"itemId\":\"" + itemId
                        + "\",\"quantity\":\"1\"}],\"reasonCode\":\"NO_LONGER_NEEDED\",\"returnMethod\":\"PREPAID_LABEL\"}");
        assertThat(applied.statusCode()).as(applied.body()).isEqualTo(200);
        String no = body(applied).get("aftersaleNo").asString();
        String returnTracking = await().atMost(Duration.ofSeconds(20))
                .until(
                        () -> body(buyer.get("/api/buyer/v1/aftersales/" + no + "/return-label")),
                        l -> l.hasNonNull("trackingNo"))
                .get("trackingNo")
                .asString();
        advance(returnTracking, "in_transit");
        advance(returnTracking, "delivered");
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(
                        () -> assertThat(column("SELECT sub_node FROM aftersale_order WHERE aftersale_no = ?", no))
                                .isEqualTo("RECEIVED"));
        adminOk(
                "POST",
                "/api/admin/v1/aftersales/" + no + "/inspect",
                Map.of("result", "RESELLABLE", "remark", "ok", "restockItemIds", List.of(String.valueOf(itemId))));
        await().atMost(Duration.ofSeconds(30))
                .untilAsserted(() -> assertThat(column("SELECT status FROM aftersale_order WHERE aftersale_no = ?", no))
                        .isEqualTo("REFUNDED"));

        // 库存按货款单价 $9.00 计价（bind 的货源单价），采购实付含运费、高于货款
        BigDecimal actual = jdbc.sql("SELECT actual_total FROM supply_purchase_order WHERE po_no = ?")
                .param(poNo)
                .query(BigDecimal.class)
                .single();
        assertThat(actual).isGreaterThanOrEqualTo(new BigDecimal("9.00"));
        assertThat(jdbc.sql("SELECT avg_unit_cost FROM offer_cost WHERE offer_id = ?")
                        .param(Long.parseLong(offer))
                        .query(BigDecimal.class)
                        .single())
                .isEqualByComparingTo("9.00");
        assertThat(jdbc.sql("SELECT unit_cost FROM stock_log WHERE biz_type = 'RESTORE' AND biz_no = ?")
                        .param(no)
                        .query(BigDecimal.class)
                        .single())
                .isEqualByComparingTo("9.00");
        // 账本：冲回 DROPSHIP_COGS，不动 SELF_COGS，也不记盘盈
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() ->
                        assertThat(cogsPosting(no, "INVENTORY_ASSET", "D")).isEqualByComparingTo("9.00"));
        assertThat(cogsPosting(no, "DROPSHIP_COGS", "C")).isEqualByComparingTo("9.00");
        assertThat(cogsPosting(no, "SELF_COGS", "C")).isEqualByComparingTo(BigDecimal.ZERO);
        assertThat(count("SELECT COUNT(*) FROM ledger_journal WHERE biz_type = 'INVENTORY' AND biz_no = ?", no))
                .isZero();
        LocalDate today = LocalDate.now(java.time.ZoneId.of("America/Los_Angeles"));
        assertThat(financeReports.ledgerBalances(today.minusDays(1), today).balanced())
                .isTrue();
        setFlag("settlement.dropship-cost", false);
    }

    // ---------------------------------------------------------------- 13. 直发退回发件人转重发（S11）

    /** 地址原因：买家改址重发由供应商另发一单（另建采购单），不回补库存；索赔要的是退回那件的货款，对准原采购单而不是补发那张。 */
    @Test
    @Order(13)
    void addressReturnRedeliversThroughTheSupplierAndClaimsTheOriginalPurchaseOrder() throws Exception {
        String offer = freshDropshipOffer("RTA");
        String orderNo = placeAndPay(offer);
        String poNo = handOffAndAccept(orderNo);
        String tracking = "9400" + String.format("%018d", System.nanoTime() % 1_000_000_000_000_000_000L);
        shipBySupplier(poNo, tracking, "usps");
        await().atMost(Duration.ofSeconds(30))
                .untilAsserted(() -> assertThat(delivery(orderNo).get("status")).isEqualTo("SHIPPED"));
        advance(tracking, "in_transit");
        advance(
                tracking,
                "return_to_sender&status_detail=return&message="
                        + java.net.URLEncoder.encode(
                                "Return to Sender - Insufficient Address", StandardCharsets.UTF_8));
        String aftersaleNo = await().atMost(Duration.ofSeconds(30))
                .until(
                        () -> jdbc.sql("SELECT aftersale_no FROM aftersale_order WHERE order_no = ?"
                                        + " AND system_trigger = 'RETURN_TO_SENDER' AND sub_node = 'RTS_CHOICE'")
                                .param(orderNo)
                                .query(String.class)
                                .optional()
                                .orElse(null),
                        n -> n != null);

        HttpResponse<String> chosen = buyer.post(
                "/api/buyer/v1/aftersales/" + aftersaleNo + "/redelivery",
                "{\"requestId\":\"" + UUID.randomUUID() + "\",\"reship\":true,\"addressId\":\"" + addressId + "\"}");
        assertThat(chosen.statusCode()).as(chosen.body()).isEqualTo(200);
        Map<String, Object> reship = await().atMost(Duration.ofSeconds(30))
                .until(
                        () -> jdbc.sql("SELECT * FROM delivery_order WHERE order_no = ? AND delivery_type = 'RESHIP'")
                                .param(orderNo)
                                .query()
                                .listOfRows(),
                        l -> l.size() == 1)
                .getFirst();
        assertThat(reship.get("ship_mode")).isEqualTo("SUPPLIER");
        assertThat(count("SELECT COUNT(*) FROM stock_log WHERE biz_no = ? AND biz_type LIKE 'RESTORE%'", aftersaleNo))
                .isZero();

        // 补发发货单另建采购单、供应商发出
        expireCooling(orderNo);
        assertThat(handoffs.runDue()).isPositive();
        String reshipPo = column(
                "SELECT supplier_po_no FROM delivery_order WHERE delivery_no = ?", (String) reship.get("delivery_no"));
        assertThat(reshipPo).isNotNull().isNotEqualTo(poNo);
        await().atMost(Duration.ofSeconds(30))
                .pollInterval(Duration.ofMillis(300))
                .until(() -> {
                    submitter.runDue();
                    return "ACCEPTED"
                            .equals(column("SELECT status FROM supply_purchase_order WHERE po_no = ?", reshipPo));
                });
        shipBySupplier(
                reshipPo, "9400" + String.format("%018d", System.nanoTime() % 1_000_000_000_000_000_000L), "usps");
        // 索赔草稿由事件异步生成：行还没写入时 singleRow 抛 EmptyResultDataAccessException（不是 AssertionError），
        // Awaitility 默认不重试它，负载高时会直接失败
        await().atMost(Duration.ofSeconds(30))
                .ignoreException(org.springframework.dao.EmptyResultDataAccessException.class)
                .untilAsserted(() -> {
                    assertThat(column("SELECT status FROM aftersale_order WHERE aftersale_no = ?", aftersaleNo))
                            .isEqualTo("RESHIPPED");
                    Map<String, Object> claim = jdbc.sql(
                                    "SELECT c.status, c.type, c.reason_code, p.po_no FROM supply_claim c"
                                            + " JOIN supply_purchase_order p ON p.id = c.po_id WHERE c.claim_no = ?")
                            .param(aftersaleNo)
                            .query()
                            .singleRow();
                    assertThat(claim.get("status")).isEqualTo("DRAFT");
                    assertThat(claim.get("type")).isEqualTo("REFUND");
                    assertThat(claim.get("reason_code")).isEqualTo("RETURN_TO_SENDER");
                    assertThat(claim.get("po_no")).isEqualTo(poNo);
                    // 暂停由 AftersaleReshipped 的异步监听解除，与重发状态不在同一事务，一并等待
                    assertThat(count("SELECT COUNT(*) FROM auto_complete_hold WHERE order_no = ?", orderNo))
                            .isZero();
                });
    }

    /** 包裹 COGS 凭证上某科目某方向的金额合计。 */
    BigDecimal cogsPosting(String packageNo, String account, String direction) {
        return jdbc.sql("SELECT COALESCE(SUM(p.amount), 0) FROM ledger_posting p JOIN ledger_journal j"
                        + " ON j.journal_no = p.journal_no WHERE j.biz_type = 'COGS' AND j.biz_no = ?"
                        + " AND p.account_code = ? AND p.direction = ?")
                .params(packageNo, account, direction)
                .query(BigDecimal.class)
                .single();
    }

    /**
     * 只有虚拟仓有货的新直发商品（Order 5 的退货把 offerD 回补到了平台仓，之后再下 offerD 会改从平台仓发货）。
     */
    String freshDropshipOffer(String sku) throws Exception {
        return freshDropshipOffer(sku, "39.00");
    }

    String freshDropshipOffer(String sku, String price) throws Exception {
        String root = adminOk("POST", "/api/admin/v1/catalog/categories", Map.of("name", "S8 " + sku + " " + tag))
                .get("id")
                .asString();
        String leaf = adminOk(
                        "POST",
                        "/api/admin/v1/catalog/categories",
                        Map.of("parentId", root, "name", "S8 leaf " + sku + " " + tag, "taxCode", "txcd_99999999"))
                .get("id")
                .asString();
        String brand = adminOk("POST", "/api/admin/v1/catalog/brands", Map.of("name", "S8" + sku + tag))
                .get("id")
                .asString();
        String[] o = offer(family(leaf, brand, "S8 " + sku), sku, "S8 " + sku + " " + tag);
        adminOk("POST", "/api/admin/v1/prices/changes", priceChange(o[0], price));
        bind(o[0], o[1], sku + "-" + tag);
        syncStock(o[0], o[1], "50");
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(adminOk("GET", "/api/admin/v1/offers/" + o[0], null)
                                .get("status")
                                .asString())
                        .isEqualTo("ON_SHELF"));
        return o[0];
    }

    // ---------------------------------------------------------------- 工具：直发流程

    /** 冷静期结束 → 交接（采购单待提交）→ 提交循环（内存供应商建单即受理）。返回采购单号。 */
    String handOffAndAccept(String orderNo) {
        expireCooling(orderNo);
        assertThat(handoffs.runDue()).isPositive();
        Map<String, Object> d = delivery(orderNo);
        String poNo = (String) d.get("supplier_po_no");
        assertThat(poNo).isNotNull();
        assertThat(d.get("handoff_at")).isNotNull();
        assertThat(column("SELECT biz_code FROM supply_purchase_order WHERE po_no = ?", poNo))
                .isEqualTo(DROPSHIP);
        await().atMost(Duration.ofSeconds(30))
                .pollInterval(Duration.ofMillis(300))
                .until(() -> {
                    submitter.runDue();
                    return "ACCEPTED".equals(column("SELECT status FROM supply_purchase_order WHERE po_no = ?", poNo));
                });
        return poNo;
    }

    /** 冷静期后买家申请取消：售后建系统单并拦截；已提交的直发单拦截待定，供应链登记取消请求。返回售后单号。 */
    String cancelAfterCooling(String orderNo) throws Exception {
        jdbc.sql("UPDATE trade_order SET paid_at = ? WHERE order_no = ?")
                .params(LocalDateTime.now(ZoneOffset.UTC).minusHours(2), orderNo)
                .update();
        HttpResponse<String> r = buyer.post("/api/buyer/v1/orders/" + orderNo + "/cancel", "{\"reason\":\"late\"}");
        assertThat(r.statusCode()).as(r.body()).isEqualTo(204);
        String aftersaleNo = await().atMost(Duration.ofSeconds(30))
                .until(
                        () -> jdbc.sql("SELECT aftersale_no FROM delivery_intercept WHERE order_no = ?")
                                .param(orderNo)
                                .query(String.class)
                                .optional()
                                .orElse(null),
                        n -> n != null);
        assertThat(column("SELECT system_trigger FROM aftersale_order WHERE aftersale_no = ?", aftersaleNo))
                .isEqualTo("BUYER_CANCEL_REQUEST");
        // interceptDelivery 待定：不立即发 InterceptResult，售后停在拦截中
        assertThat(column(
                        "SELECT JSON_EXTRACT(result, '$.pending') FROM delivery_intercept WHERE aftersale_no = ?",
                        aftersaleNo))
                .isEqualTo("true");
        assertThat(recorded.of(InterceptResult.class))
                .noneMatch(e -> e.aftersaleNo().equals(aftersaleNo));
        assertThat(column("SELECT status FROM aftersale_order WHERE aftersale_no = ?", aftersaleNo))
                .isEqualTo("INTERCEPTING");
        assertThat(column("SELECT status FROM supply_cancel_request WHERE request_no = ?", aftersaleNo))
                .isEqualTo("PENDING");
        return aftersaleNo;
    }

    ExceptionView interceptTicket(String aftersaleNo) {
        return await().atMost(Duration.ofSeconds(30))
                .pollInterval(Duration.ofMillis(300))
                .until(
                        () -> {
                            cancels.runDue();
                            return supplyExceptions.list("OPEN", "CANCEL_INTERCEPT", 500).stream()
                                    .filter(t -> t.refId().equals(aftersaleNo))
                                    .findFirst()
                                    .orElse(null);
                        },
                        t -> t != null);
    }

    void expireCooling(String orderNo) {
        jdbc.sql("UPDATE delivery_order SET auto_label_at = ? WHERE order_no = ?")
                .params(LocalDateTime.now(ZoneOffset.UTC).minusMinutes(1), orderNo)
                .update();
    }

    void shipBySupplier(String poNo, String tracking, String carrier) throws Exception {
        String extOrder = column("SELECT ext_order_id FROM supply_purchase_order WHERE po_no = ?", poNo);
        String b = "messageId=m-" + tag + "-" + seq.incrementAndGet() + "\ntype=SHIPMENT\nat=" + Instant.now()
                + "\norderId=" + extOrder + "\npoNo=" + poNo + "\ntrackingNo=" + tracking + "\ncarrier=" + carrier;
        HttpResponse<String> r = raw.send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/webhooks/supply/memory/s6-hook"))
                        .header("Content-Type", "text/plain")
                        .header("X-Memory-Signature", hmac(SUPPLY_SECRET, b))
                        .POST(HttpRequest.BodyPublishers.ofString(b, StandardCharsets.UTF_8))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
        await().atMost(Duration.ofSeconds(10)).until(() -> {
            inbox.runDue();
            return count("SELECT COUNT(*) FROM supply_inbox WHERE status = 'RECEIVED'") == 0;
        });
    }

    AftersaleRefunded refunded(String aftersaleNo, String orderNo, long itemId, String reason) {
        return new AftersaleRefunded(
                DomainEvent.newEventId(),
                aftersaleNo,
                Instant.now(),
                aftersaleNo,
                orderNo,
                orderNo,
                1L,
                SELLER,
                "RF" + aftersaleNo,
                Money.usd("29.00"),
                Money.zero(),
                Money.zero(),
                List.of(),
                Money.zero(),
                Money.zero(),
                Money.zero(),
                "SELLER",
                true,
                List.of(new RefundedItem(
                        itemId,
                        Long.parseLong(offerD),
                        Long.parseLong(productD),
                        "GOODS",
                        Quantity.of(1),
                        Money.usd("29.00"),
                        false,
                        List.of())),
                List.of(),
                "REFUND_ONLY_SHIPPED",
                null,
                false,
                reason,
                DROPSHIP);
    }

    void bind(String offerId, String productId, String extVariant) {
        long variant = catalog.importProduct(new SourceCatalogApi.ImportSourceProductCommand(
                        supplierId,
                        "P-" + extVariant,
                        "Product " + extVariant,
                        null,
                        Map.of(),
                        List.of(new SourceCatalogApi.VariantInput(
                                extVariant, null, Map.of(), 500, null, null, Money.usd("9.00"))),
                        1L))
                .variants()
                .getFirst()
                .sourceVariantId();
        bindings.bind(new BindingApi.BindCommand(
                Long.parseLong(offerId), Long.parseLong(productId), supplierId, variant, 1, 1, supplierWh, null, 1L));
    }

    void syncStock(String offerId, String productId, String reported) {
        stockManage.syncSupplierAvailable(new SyncSupplierStockCommand(
                SELLER,
                supplierWh,
                Long.parseLong(offerId),
                Long.parseLong(productId),
                new BigDecimal(reported),
                null,
                Instant.now(),
                "s6-" + tag + "-" + offerId));
    }

    Map<String, Object> delivery(String orderNo) {
        return jdbc.sql("SELECT * FROM delivery_order WHERE order_no = ? AND delivery_type = 'NORMAL'")
                .param(orderNo)
                .query()
                .singleRow();
    }

    BigDecimal stock(String offerId, long warehouseId, String col) {
        return jdbc.sql("SELECT " + col + " FROM stock WHERE offer_id = ? AND warehouse_id = ?")
                .params(Long.parseLong(offerId), warehouseId)
                .query(BigDecimal.class)
                .optional()
                .orElse(BigDecimal.ZERO);
    }

    // ---------------------------------------------------------------- 工具：下单与支付

    String placeAndPay(String offerId) throws Exception {
        JsonNode page = body(buyer.post(
                "/api/buyer/v1/checkout/sessions",
                "{\"source\":\"BUY_NOW\",\"buyNowLines\":[{\"offerId\":\"" + offerId
                        + "\",\"quantity\":\"1\"}],\"addressId\":\"" + addressId + "\"}"));
        JsonNode comps = page.get("components");
        String pay =
                comps.get("summary").get("data").get("payAmount").get("amount").asString();
        String token = "ctoken_s6_" + tag + "_" + seq.incrementAndGet();
        HttpResponse<String> r = buyer.post(
                "/api/buyer/v1/checkout/sessions/" + page.get("sid").asString() + "/submit",
                "{\"expectVersion\":" + page.get("version").asLong() + ",\"submitToken\":\""
                        + comps.get("submitBar").get("data").get("submitToken").asString()
                        + "\",\"expectedPayAmount\":{\"amount\":\"" + pay + "\",\"currency\":\"USD\"},"
                        + "\"paymentMethod\":{\"methodType\":\"CARD\",\"confirmationRef\":\"" + token + "\"}}");
        assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
        String parent = body(r).get("parentOrderNo").asString();
        List<String> orderNos = new ArrayList<>();
        body(r).get("orderNos").forEach(n -> orderNos.add(n.asString()));
        assertThat(orderNos).hasSize(1);
        long cents = new BigDecimal(pay).movePointRight(2).longValueExact();
        String pi = jdbc.sql(
                        "SELECT t.channel_payment_id FROM pay_transaction t JOIN pay_order o ON o.pay_no = t.pay_no"
                                + " WHERE o.parent_order_no = ? ORDER BY t.attempt_no DESC LIMIT 1")
                .param(parent)
                .query(String.class)
                .single();
        String event = "{\"id\":\"evt_" + UUID.randomUUID()
                + "\",\"object\":\"event\",\"api_version\":\"2026-09-30.preview\",\"type\":\"payment_intent.succeeded\","
                + "\"created\":" + Instant.now().getEpochSecond() + ",\"data\":{\"object\":{\"id\":\"" + pi
                + "\",\"object\":\"payment_intent\",\"amount\":" + cents + ",\"amount_received\":" + cents
                + ",\"currency\":\"usd\",\"status\":\"succeeded\",\"latest_charge\":\"ch_" + token
                + "\",\"metadata\":{}}}}";
        long ts = Instant.now().getEpochSecond();
        HttpResponse<String> hook = raw.send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/webhooks/stripe"))
                        .header("Content-Type", "application/json")
                        .header("Stripe-Signature", "t=" + ts + ",v1=" + hmac(STRIPE_WEBHOOK_SECRET, ts + "." + event))
                        .POST(HttpRequest.BodyPublishers.ofString(event))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(hook.statusCode()).as(hook.body()).isEqualTo(200);
        String orderNo = orderNos.getFirst();
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            assertThat(column("SELECT status FROM trade_order WHERE order_no = ?", orderNo))
                    .isEqualTo("WAIT_SHIP");
            assertThat(count("SELECT COUNT(*) FROM delivery_order WHERE order_no = ?", orderNo))
                    .isEqualTo(1);
        });
        return orderNo;
    }

    /** 推进 easypost-mock 的轨迹并把 tracker 包成 EasyPost Event 自签投递（模拟服务回调不到测试进程的随机端口）。 */
    void advance(String tracking, String status) throws Exception {
        HttpResponse<String> adv = raw.send(
                HttpRequest.newBuilder(URI.create(
                                easypostBase() + "/_mock/trackers/" + tracking + "/advance?status=" + status))
                        .POST(HttpRequest.BodyPublishers.noBody())
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(adv.statusCode()).as(adv.body()).isEqualTo(200);
        String event = "{\"id\":\"evt_" + UUID.randomUUID()
                + "\",\"object\":\"Event\",\"mode\":\"test\",\"description\":\"tracker.updated\",\"result\":"
                + json.writeValueAsString(json.readTree(adv.body()).get("tracker")) + "}";
        String sig =
                "hmac-sha256-hex=" + hmac(Normalizer.normalize(EASYPOST_WEBHOOK_SECRET, Normalizer.Form.NFKD), event);
        HttpResponse<String> r = raw.send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/webhooks/logistics/easypost"))
                        .header("Content-Type", "application/json")
                        .header("X-Hmac-Signature", sig)
                        .POST(HttpRequest.BodyPublishers.ofString(event))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
    }

    static String hmac(String secret, String payload) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return HexFormat.of().formatHex(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));
    }

    // ---------------------------------------------------------------- 工具：后台

    String family(String leaf, String brand, String name) throws Exception {
        return adminOk(
                        "POST",
                        "/api/admin/v1/product-library/families",
                        Map.of(
                                "categoryId",
                                leaf,
                                "brandId",
                                brand,
                                "name",
                                name + " " + tag,
                                "variantAttrIds",
                                List.of()))
                .get("id")
                .asString();
    }

    /** @return [offerId, productId] */
    String[] offer(String family, String sku, String title) throws Exception {
        Map<String, Object> product = new HashMap<>();
        product.put("requestId", "s6-" + tag + "-" + sku);
        product.put("familyId", family);
        product.put("type", "GOODS");
        product.put("modelNumber", "S6-" + tag + "-" + sku);
        product.put("title", title);
        product.put("variantAttrs", List.of());
        product.put("attrs", List.of());
        product.put("weightLb", 2);
        product.put("mainImage", "http://localhost:9100/shop-media/product/" + sku + ".jpg");
        String productId = adminOk("POST", "/api/admin/v1/product-library/products", product)
                .get("productId")
                .asString();
        Map<String, Object> offer = new HashMap<>();
        offer.put("sellerSku", "S6-" + tag + "-" + sku);
        offer.put("productId", productId);
        offer.put("fulfillmentType", "PHYSICAL");
        offer.put(
                "returnPolicy",
                Map.of("returnable", true, "returnDays", 30, "buyerPaysReturnShipping", false, "policyVersion", "v1"));
        offer.put("publishIntent", true);
        String offerId =
                adminOk("POST", "/api/admin/v1/offers", offer).get("offerId").asString();
        await().atMost(Duration.ofSeconds(20))
                .until(() -> count("SELECT COUNT(*) FROM stock WHERE offer_id = ?", Long.parseLong(offerId)) > 0);
        adminOk("POST", "/api/admin/v1/product-reviews/offers/" + offerId + "/content-review", Map.of("approve", true));
        return new String[] {offerId, productId};
    }

    static Map<String, Object> priceChange(String offerId, String amount) {
        return Map.of(
                "requestId",
                UUID.randomUUID().toString(),
                "reason",
                "s6",
                "items",
                List.of(Map.of(
                        "offerId", offerId, "type", "REGULAR", "amount", Map.of("amount", amount, "currency", "USD"))));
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

    // ---------------------------------------------------------------- 工具：买家

    void login(Browser b, String email) throws Exception {
        HttpResponse<String> sent = b.post("/api/buyer/v1/auth/otp/send", "{\"email\":\"" + email + "\"}");
        assertThat(sent.statusCode()).as(sent.body()).isEqualTo(200);
        String challengeId = body(sent).get("challengeId").asString();
        String code = await().atMost(Duration.ofSeconds(20))
                .until(
                        () -> mails(email).stream()
                                .map(m -> {
                                    Matcher mm = Pattern.compile("(\\d{6})").matcher(m);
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
    }

    String createAddress(String state, String zip, String city, String line1) throws Exception {
        HttpResponse<String> r = buyer.post(
                "/api/buyer/v1/addresses",
                "{\"address\":{\"receiverName\":\"Dropship Buyer\",\"phone\":\"+13035550100\",\"country\":\"US\","
                        + "\"region\":\"" + state + "\",\"city\":\"" + city + "\",\"line1\":\"" + line1
                        + "\",\"postalCode\":\"" + zip + "\"},\"verified\":false}");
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

    // ---------------------------------------------------------------- 工具：通用

    void setFlag(String key, boolean on) {
        jdbc.sql("UPDATE feature_flag SET enabled = ? WHERE flag_key = ?")
                .params(on ? 1 : 0, key)
                .update();
        flags.invalidate();
    }

    String column(String sql, Object... params) {
        return jdbc.sql(sql).params(params).query(String.class).single();
    }

    int intColumn(String sql, Object... params) {
        return jdbc.sql(sql).params(params).query(Integer.class).single();
    }

    long longColumn(String sql, Object... params) {
        return jdbc.sql(sql).params(params).query(Long.class).single();
    }

    long count(String sql, Object... params) {
        return jdbc.sql(sql).params(params).query(Long.class).single();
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
