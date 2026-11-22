package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.agent.api.ActionGatewayApi;
import com.yuanyuan.agent.api.ActionLevel;
import com.yuanyuan.agent.api.ActionRequest;
import com.yuanyuan.agent.api.ActionSubmitResult;
import com.yuanyuan.agent.api.AgentError;
import com.yuanyuan.agent.api.InboxApi;
import com.yuanyuan.agent.api.InboxApi.InboxItemView;
import com.yuanyuan.agent.application.triggers.SupplyClaimTriggers;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.todo.TodoCountApi;
import com.yuanyuan.common.todo.TodoScope;
import com.yuanyuan.config.application.DbFeatureFlags;
import com.yuanyuan.config.application.DbSysConfig;
import com.yuanyuan.events.supply.PurchaseOrderAccepted;
import com.yuanyuan.events.supply.PurchaseOrderFailed;
import com.yuanyuan.events.supply.SupplierClaimSettled;
import com.yuanyuan.events.supply.SupplierCostIncurred;
import com.yuanyuan.events.supply.SupplierShipmentCreated;
import com.yuanyuan.events.supply.SupplierWalletToppedUp;
import com.yuanyuan.inventory.api.WarehouseAdminApi;
import com.yuanyuan.spi.BizContext;
import com.yuanyuan.spi.runtime.SpiInvoker;
import com.yuanyuan.spi.runtime.plugin.PackageStatus;
import com.yuanyuan.supply.api.BindingApi;
import com.yuanyuan.supply.api.PurchaseOrderApi;
import com.yuanyuan.supply.api.PurchaseOrderApi.PurchaseOrderView;
import com.yuanyuan.supply.api.ShipToDto;
import com.yuanyuan.supply.api.SourceCatalogApi;
import com.yuanyuan.supply.api.SupplierAdminApi;
import com.yuanyuan.supply.api.SupplyClaimApi;
import com.yuanyuan.supply.api.SupplyError;
import com.yuanyuan.supply.api.SupplyFinanceApi;
import com.yuanyuan.supply.api.SupplyInboxApi;
import com.yuanyuan.supply.application.ClaimTracker;
import com.yuanyuan.supply.application.PoReconciler;
import com.yuanyuan.supply.application.PurchaseOrderSubmitter;
import com.yuanyuan.supply.application.SupplyInboxService;
import com.yuanyuan.supply.application.WalletService;
import com.yuanyuan.supply.infrastructure.ClaimRepository;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.redis.autoconfigure.DataRedisConnectionDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * CJ 接入包（平台 SPI 计划 S5，设计变更 platform-spi #362–#369）：包的正式产物 zip（解压到 target/payment-plugins，经运行时 SpiInvoker 调用）对
 * cj-mock 容器（{@link SharedContainers#cjMock()}）跑通目录入库、下单四步与付款、发货、拆单、运单号替换、缺货换源、订单 id 变化、验签与去重、
 * 结果未知先反查。连接是部署配置里的 {@code cj-main}（参数在这里覆盖到容器）。cj-mock 没有回调地址：webhook 只记录，测试从 {@code /_mock/webhooks}
 * 取报文与签名原样交给收件箱（{@link SupplyInboxApi#receive}，与 web-hook 入口同一路径）再消费。worker 任务在 web 角色不存在，直接调用服务。
 *
 * <p>价格上限用缺省配置（{@code supply.po.max-overrun} 0.05，运费容差 10% / 下限 $1.00）：核心下单前向 CJ 预询运费，预期总额 = 货款 + 运费，
 * 付款前货款与运费分开判定（平台 SPI 计划 S3c，platform-spi #348，解决 #368）。
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = {
            "spring.flyway.enabled=true",
            "CJ_IT_API_KEY=mock_cj_api_key",
            "CJ_IT_OPEN_ID=mock_cj_open_id",
            "shop.biz.connections.cj-main.credentials[apiKey]=env:CJ_IT_API_KEY",
            "shop.biz.connections.cj-main.credentials[openId]=env:CJ_IT_OPEN_ID",
            "shop.biz.connections.cj-main.settings[qps]=1000",
            "shop.biz.connections.cj-main.settings[sandbox]=true",
            "shop.biz.connections.cj-main.settings[logistic-name]=",
            "shop.biz.connections.cj-main.settings[read-timeout-ms]=3000"
        })
@ActiveProfiles({"web", "test"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class CjSupplierFlowIntegrationTest {

    static final String DROPSHIP = "dropship.self.vsmall.2c";
    static final ShipToDto SHIP_TO =
            new ShipToDto("Jane Roe", "555-0100", "jane@example.test", "1 Main St", "", "Ontario", "CA", "91761", "US");
    static final GenericContainer<?> CJ = SharedContainers.cjMock();
    static final JsonMapper JSON = JsonMapper.builder().build();

    /** AI1 动作 21 的索赔起草用进程内 Claude 桩。 */
    static final ClaudeApiStub CLAUDE = new ClaudeApiStub();

    @DynamicPropertySource
    static void claude(DynamicPropertyRegistry r) {
        r.add("ANTHROPIC_BASE_URL", CLAUDE::baseUrl);
        r.add("ANTHROPIC_API_KEY_REF", () -> "env:CJ_IT_ANTHROPIC_KEY");
        r.add("CJ_IT_ANTHROPIC_KEY", () -> "sk-ant-cj-test-not-a-real-key");
        r.add("ANTHROPIC_TIMEOUT_MS", () -> "5000");
    }

    @DynamicPropertySource
    static void cj(DynamicPropertyRegistry r) {
        CJ.start();
        r.add(
                "shop.biz.connections.cj-main.settings[base-url]",
                () -> "http://" + CJ.getHost() + ":" + CJ.getMappedPort(12116) + "/api2.0/v1");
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
        Recorded cjRecorded() {
            return new Recorded();
        }
    }

    /** 只记录供应链事件（事务结束后）。 */
    static class Recorded {
        final List<DomainEvent> events = new CopyOnWriteArrayList<>();

        @RecordedAfterCommit
        public void on(DomainEvent e) {
            if (e.getClass().getPackageName().equals("com.yuanyuan.events.supply")) {
                events.add(e);
            }
        }

        <T> List<T> of(Class<T> type) {
            return events.stream().filter(type::isInstance).map(type::cast).toList();
        }
    }

    @Autowired
    JdbcClient jdbc;

    @Autowired
    DbFeatureFlags flags;

    @Autowired
    DbSysConfig sysConfig;

    @Autowired
    Recorded recorded;

    @Autowired
    WarehouseAdminApi warehouses;

    @Autowired
    SupplierAdminApi admin;

    @Autowired
    SourceCatalogApi catalog;

    @Autowired
    BindingApi bindings;

    @Autowired
    PurchaseOrderApi purchaseOrders;

    @Autowired
    PurchaseOrderSubmitter submitter;

    @Autowired
    PoReconciler reconciler;

    @Autowired
    SupplyInboxApi inbox;

    @Autowired
    SupplyInboxService inboxConsumer;

    @Autowired
    SpiInvoker spi;

    @Autowired
    SupplyClaimApi claimApi;

    @Autowired
    ClaimTracker claimTracker;

    @Autowired
    ClaimRepository claimRepo;

    @Autowired
    SupplyClaimTriggers claimTriggers;

    @Autowired
    InboxApi agentInbox;

    @Autowired
    ActionGatewayApi gateway;

    @Autowired
    WalletService walletService;

    @Autowired
    SupplyFinanceApi finance;

    @Autowired
    List<TodoCountApi> todoCounts;

    final String tag = UUID.randomUUID().toString().substring(0, 6);
    final AtomicLong seq = new AtomicLong(System.nanoTime() % 1_000_000L * 1000);
    final Set<String> replayed = new HashSet<>();
    final HttpClient http = HttpClient.newHttpClient();
    long warehouse;
    long cjSupplier;
    long manualSupplier;

    @BeforeAll
    void setUp() throws Exception {
        for (String f : List.of(
                "supply.enabled", "supply.po.submit", "supply.sync", "supply.manual", "inventory.supplier-warehouse")) {
            setFlag(f, true);
        }
        sysConfig.invalidate();
        warehouse = warehouses.createWarehouse(new WarehouseAdminApi.SaveWarehouseCommand(
                1L,
                "CJIT" + tag,
                "CJ IT " + tag,
                "SUPPLIER",
                "PLATFORM",
                new WarehouseAdminApi.AddressDto("1 Supplier Way", "", "Ontario", "CA", "91761", "US"),
                "America/Los_Angeles",
                LocalTime.NOON,
                2,
                Set.of(),
                500,
                false,
                1L));
        cjSupplier = admin.createSupplier(new SupplierAdminApi.SaveSupplierCommand(
                "CJ" + tag,
                "CJdropshipping " + tag,
                "cj",
                Set.of("DROPSHIP_TO_CONSUMER"),
                "PREPAID_WALLET",
                "US",
                warehouse,
                3,
                null,
                1L));
        // 连接 id 是部署配置 shop.biz.connections 里登记的 cj-main（application.yml；参数在本类属性里指向 cj-mock）
        admin.createConnection(new SupplierAdminApi.SaveConnectionCommand(
                cjSupplier, "cj-main", null, null, Map.of(), null, null, 1L));
        admin.saveCarrierMapping(new SupplierAdminApi.SaveCarrierMappingCommand(cjSupplier, "USPS", "USPS", true, 1L));
        manualSupplier = admin.createSupplier(new SupplierAdminApi.SaveSupplierCommand(
                "CJM" + tag,
                "Manual backup " + tag,
                "manual",
                Set.of("DROPSHIP_TO_CONSUMER"),
                "OFFLINE",
                "US",
                warehouse,
                3,
                null,
                1L));
        admin.createConnection(new SupplierAdminApi.SaveConnectionCommand(
                manualSupplier, "manual-main", null, null, Map.of(), null, null, 1L));
        replayed.addAll(webhookIds());
    }

    @AfterAll
    void restoreStock() throws Exception {
        CLAUDE.close();
        control("POST", "/_mock/stock/CJV-SOCK-M", "{\"quantity\":100}");
        control("DELETE", "/_mock/faults", null);
    }

    @Test
    void packageIsLoadedFromItsZip() {
        assertThat(spi.packages())
                .filteredOn(p -> p.code().equals("supply-cj"))
                .singleElement()
                .satisfies(p -> {
                    assertThat(p.state()).isEqualTo(PackageStatus.State.ACTIVE);
                    assertThat(p.critical()).isFalse();
                    assertThat(p.providers()).anySatisfy(x -> assertThat(x).endsWith("cj"));
                });
    }

    @Test
    void catalogSearchAndImport() {
        var found = catalog.search(new SourceCatalogApi.SearchCommand(cjSupplier, "desk lamp", null, 1, 20));
        assertThat(found.items())
                .filteredOn(i -> i.extProductId().equals("CJP-LAMP-001"))
                .singleElement()
                .satisfies(i -> assertThat(i.title()).isEqualTo("LED Desk Lamp"));
        var imported = catalog.importFromCatalog(cjSupplier, "CJP-LAMP-001", 1L);
        assertThat(imported.title()).isEqualTo("LED Desk Lamp");
        assertThat(imported.variants())
                .extracting(SourceCatalogApi.SourceVariantView::extVariantId)
                .containsExactlyInAnyOrder("CJV-LAMP-W", "CJV-LAMP-B");
        assertThat(imported.variants())
                .filteredOn(v -> v.extVariantId().equals("CJV-LAMP-W"))
                .singleElement()
                .satisfies(v -> {
                    assertThat(v.weightG()).isEqualTo(480);
                    assertThat(v.dimsMm()).isEqualTo("220x140x90");
                    assertThat(v.hsCode()).isEqualTo("9405400000");
                    assertThat(v.cost()).isEqualTo(Money.usd("6.40"));
                });
        var again = catalog.search(new SourceCatalogApi.SearchCommand(cjSupplier, "desk lamp", null, 1, 20));
        assertThat(again.cached()).isTrue();
        assertThat(again.items())
                .filteredOn(i -> i.extProductId().equals("CJP-LAMP-001"))
                .singleElement()
                .satisfies(i -> assertThat(i.imported()).isTrue());
    }

    @Test
    void submitPayAcceptShip() throws Exception {
        long offer = bindCj("CJP-MUG-002", "CJV-MUG-BLUE", 1);
        PurchaseOrderView po = create(offer, 2);
        assertThat(po.providerCode()).isEqualTo("cj");
        drive(po.poNo(), "ACCEPTED");
        JsonNode order = mockOrder(po.poNo());
        Money payable = Money.usd(order.get("orderAmount").asString());
        assertThat(recorded.of(SupplierCostIncurred.class))
                .filteredOn(e -> e.poNo().equals(po.poNo()))
                .singleElement()
                .satisfies(e -> assertThat(e.actualTotal()).isEqualTo(payable));
        assertThat(recorded.of(PurchaseOrderAccepted.class))
                .anyMatch(e -> e.poNo().equals(po.poNo()));
        assertThat(createCalls(po.poNo())).isEqualTo(1);
        assertThat(order.get("orderStatus").asString()).isEqualTo("UNSHIPPED");
        assertThat(order.get("logisticName").asString()).isEqualTo("CJPacket US");

        control("POST", "/_mock/orders/" + po.poNo() + "/advance", null); // PROCESSING
        control("POST", "/_mock/orders/" + po.poNo() + "/advance", null); // SHIPPED
        replay();
        assertThat(status(po.poNo())).isEqualTo("SHIPPED");
        String track = mockOrder(po.poNo()).get("trackNumber").asString();
        assertThat(recorded.of(SupplierShipmentCreated.class))
                .filteredOn(e -> e.poNo().equals(po.poNo()))
                .singleElement()
                .satisfies(e -> {
                    assertThat(e.trackingNo()).isEqualTo(track);
                    assertThat(e.carrierCode()).isEqualTo("USPS");
                });
        assertThat(createCalls(po.poNo())).isEqualTo(1);
    }

    /** S3c：预询运费计入预期总额与上限，缺省 5% 上限下 CJ 采购单直接付款受理，不开 PRICE_ABOVE_MAX。 */
    @Test
    void preQuotedFreightIsInTheExpectedTotal() throws Exception {
        long offer = bindCj("CJP-MUG-002", "CJV-MUG-BLUE", 1);
        PurchaseOrderView po = create(offer, 2);
        drive(po.poNo(), "ACCEPTED");
        JsonNode order = mockOrder(po.poNo());
        Money goods = Money.usd("6.20"); // 3.10 × 2
        Money freight = Money.usd(order.get("postageAmount").asString());
        Map<String, Object> row = jdbc.sql(
                        "SELECT shipping_option, quoted_freight, max_acceptable_freight, expected_total,"
                                + " max_acceptable_total FROM supply_purchase_order WHERE po_no = ?")
                .param(po.poNo())
                .query()
                .singleRow();
        assertThat(row.get("shipping_option")).isEqualTo("CJPacket US");
        assertThat(Money.usd(row.get("quoted_freight").toString())).isEqualTo(freight);
        Money freightMax = freight.plus(Money.usd("1.00")); // 10% 小于下限 $1.00
        assertThat(Money.usd(row.get("max_acceptable_freight").toString())).isEqualTo(freightMax);
        assertThat(Money.usd(row.get("expected_total").toString())).isEqualTo(goods.plus(freight));
        assertThat(Money.usd(row.get("max_acceptable_total").toString()))
                .isEqualTo(Money.usd("6.51").plus(freightMax));
        assertThat(trail(po.poNo())).contains("QUOTE:OK", "PAY:PAID");
        assertThat(count(
                        "SELECT COUNT(*) FROM supply_exception WHERE ref_id = ? AND type = 'PRICE_ABOVE_MAX'",
                        po.poNo()))
                .isZero();
    }

    /**
     * S3c：下单时运费比预询多出超过容差即拦截（不付款、开 PRICE_ABOVE_MAX / FREIGHT_ABOVE_MAX）。加价取在「运费容差」与「运费容差 + 货款 5%
     * 余量」之间：只比总额会放过，分开判定才拦得住。4 个杯子：货款 12.40（上限 13.02），CJPacket US 运费 3.20 + 1.5 × 1.44 = 5.36（上限
     * 6.36），加价 1.30 → 运费 6.66 超上限，总额 19.06 仍低于 13.02 + 6.36。
     */
    @Test
    void freightAboveToleranceBlocksPayment() throws Exception {
        long offer = bindCj("CJP-MUG-002", "CJV-MUG-BLUE", 1);
        PurchaseOrderView po = create(offer, 4);
        control("POST", "/_mock/freight", "{\"surcharge\":1.30}");
        try {
            drive(po.poNo(), "AWAITING_PAYMENT");
            for (int i = 0;
                    i < 5
                            && "AWAITING_PAYMENT".equals(status(po.poNo()))
                            && !"PAY_BLOCKED".equals(lastAction(po.poNo()));
                    i++) {
                makeDue(po.poNo());
                submitter.process(poId(po.poNo()));
            }
        } finally {
            control("DELETE", "/_mock/freight", null);
        }
        assertThat(status(po.poNo())).isEqualTo("AWAITING_PAYMENT");
        assertThat(lastAction(po.poNo())).as("trail %s", trail(po.poNo())).isEqualTo("PAY_BLOCKED");
        assertThat(jdbc.sql("SELECT reason_code FROM supply_exception WHERE ref_id = ? AND type = 'PRICE_ABOVE_MAX'")
                        .param(po.poNo())
                        .query(String.class)
                        .single())
                .isEqualTo("FREIGHT_ABOVE_MAX");
        assertThat(mockOrder(po.poNo()).get("orderStatus").asString()).isEqualTo("UNPAID");
        assertThat(trail(po.poNo())).doesNotContain("PAY:PAID");
    }

    /** S3c：运费上涨在容差内照常付款。 */
    @Test
    void freightWithinTolerancePays() throws Exception {
        long offer = bindCj("CJP-MUG-002", "CJV-MUG-BLUE", 1);
        PurchaseOrderView po = create(offer, 1);
        control("POST", "/_mock/freight", "{\"surcharge\":0.80}");
        try {
            drive(po.poNo(), "ACCEPTED");
        } finally {
            control("DELETE", "/_mock/freight", null);
        }
        assertThat(count(
                        "SELECT COUNT(*) FROM supply_exception WHERE ref_id = ? AND type = 'PRICE_ABOVE_MAX'",
                        po.poNo()))
                .isZero();
    }

    @Test
    void splitOrderCreatesTwoSupplierOrders() throws Exception {
        long offer = bindCj("CJP-MUG-002", "CJV-MUG-BLUE", 1);
        PurchaseOrderView po = create(offer, 4);
        drive(po.poNo(), "ACCEPTED");
        String original = extOrderId(po.poNo());
        JsonNode split = control("POST", "/_mock/orders/" + po.poNo() + "/split", null);
        String a = split.get("parts").get(0).get("orderId").asString();
        String b = split.get("parts").get(1).get("orderId").asString();
        replay();
        assertThat(supplierOrders(po.poNo()))
                .containsEntry(original, "REPLACED")
                .containsEntry(a, "ACCEPTED")
                .containsEntry(b, "ACCEPTED")
                .hasSize(3);
        assertThat(extOrderId(po.poNo())).isEqualTo(a);

        control("POST", "/_mock/orders/" + po.poNo() + "/advance?orderId=" + b, "{\"to\":\"SHIPPED\"}");
        control("POST", "/_mock/orders/" + po.poNo() + "/advance?orderId=" + a, "{\"to\":\"SHIPPED\"}");
        replay();
        assertThat(count("SELECT COUNT(*) FROM supply_shipment WHERE po_id = ?", poId(po.poNo())))
                .isEqualTo(2);
        assertThat(recorded.of(SupplierShipmentCreated.class))
                .filteredOn(e -> e.poNo().equals(po.poNo()))
                .hasSize(2);
        assertThat(status(po.poNo())).isEqualTo("SHIPPED");
    }

    @Test
    void trackingNumberReplaced() throws Exception {
        long offer = bindCj("CJP-LAMP-001", "CJV-LAMP-B", 1);
        PurchaseOrderView po = create(offer, 1);
        drive(po.poNo(), "ACCEPTED");
        control("POST", "/_mock/orders/" + po.poNo() + "/advance", "{\"to\":\"SHIPPED\"}");
        replay();
        String old = mockOrder(po.poNo()).get("trackNumber").asString();
        JsonNode replaced = control("POST", "/_mock/orders/" + po.poNo() + "/tracking", null);
        String neu = replaced.get("order").get("trackNumber").asString();
        replay();
        assertThat(jdbc.sql("SELECT status FROM supply_shipment WHERE po_id = ? AND tracking_no = ?")
                        .params(poId(po.poNo()), old)
                        .query(String.class)
                        .single())
                .isEqualTo("REPLACED");
        assertThat(recorded.of(SupplierShipmentCreated.class))
                .filteredOn(e -> e.poNo().equals(po.poNo()) && neu.equals(e.trackingNo()))
                .singleElement()
                .satisfies(e -> assertThat(e.previousTrackingNo()).isEqualTo(old));
    }

    @Test
    void outOfStockRejectSwitchesSource() throws Exception {
        control("POST", "/_mock/stock/CJV-SOCK-M", "{\"quantity\":0}");
        // 有第二优先级的人工货源：CJ 拦截缺货 → 拒单 → 换到人工货源（等运营接单）
        long offer = bindCj("CJP-SOCK-003", "CJV-SOCK-M", 1);
        long manualVariant = manualVariant("MAN-SOCK-" + tag, "2.40");
        bindings.bind(
                new BindingApi.BindCommand(offer, offer + 7, manualSupplier, manualVariant, 1, 2, warehouse, null, 1L));
        PurchaseOrderView po = create(offer, 1);
        drive(po.poNo(), "REJECTED");
        List<PurchaseOrderView> both = purchaseOrders.listByOrder(po.orderNo());
        assertThat(both).extracting(PurchaseOrderView::providerCode).containsExactly("cj", "manual");
        assertThat(both.get(0).rejectCode()).isEqualTo("OUT_OF_STOCK");
        assertThat(both.get(1).poNo()).isEqualTo(po.poNo() + "-2");
        submitter.process(poId(both.get(1).poNo()));
        assertThat(status(both.get(1).poNo())).isEqualTo("SUBMITTING");
        // CJ 侧被拦截的订单已删除
        assertThat(mockOrder(po.poNo()).get("orderStatus").asString()).isEqualTo("CANCELLED");

        // 没有第二货源：PurchaseOrderFailed(OUT_OF_STOCK)
        long lonely = bindCj("CJP-SOCK-003", "CJV-SOCK-M", 1);
        PurchaseOrderView failed = create(lonely, 1);
        drive(failed.poNo(), "REJECTED");
        assertThat(recorded.of(PurchaseOrderFailed.class))
                .filteredOn(e -> e.deliveryNo().equals(failed.deliveryNo()))
                .singleElement()
                .satisfies(e -> assertThat(e.reasonCode()).isEqualTo("OUT_OF_STOCK"));
        control("POST", "/_mock/stock/CJV-SOCK-M", "{\"quantity\":100}");
    }

    @Test
    void orderIdChangeKeepsOneLiveSupplierOrder() throws Exception {
        long offer = bindCj("CJP-LAMP-001", "CJV-LAMP-W", 1);
        PurchaseOrderView po = create(offer, 1);
        drive(po.poNo(), "ACCEPTED");
        String old = extOrderId(po.poNo());
        JsonNode changed = control("POST", "/_mock/orders/" + po.poNo() + "/change-id", null);
        String neu = changed.get("order").get("orderId").asString();
        replay();
        assertThat(supplierOrders(po.poNo()))
                .containsEntry(old, "REPLACED")
                .containsEntry(neu, "ACCEPTED")
                .hasSize(2);
        assertThat(extOrderId(po.poNo())).isEqualTo(neu);
        assertThat(jdbc.sql(
                                "SELECT paid_at IS NOT NULL FROM supply_supplier_order WHERE po_id = ? AND ext_order_id = ?")
                        .params(poId(po.poNo()), neu)
                        .query(Boolean.class)
                        .single())
                .isTrue();
        reconciler.runDue();
        assertThat(trail(po.poNo())).last().isEqualTo("RECONCILE:ACCEPTED");
    }

    @Test
    void badSignatureRejected() throws Exception {
        long offer = bindCj("CJP-MUG-002", "CJV-MUG-BLUE", 1);
        PurchaseOrderView po = create(offer, 1);
        drive(po.poNo(), "ACCEPTED");
        control("POST", "/_mock/orders/" + po.poNo() + "/advance", null);
        JsonNode msg = newWebhooks().getLast();
        byte[] body = msg.get("body").asString().getBytes(StandardCharsets.UTF_8);
        String messageId = msg.get("messageId").asString();

        assertThatThrownBy(() -> inbox.receive(
                        "cj", "cj-main", Map.of("sign", "AAAA" + msg.get("sign").asString()), body))
                .isInstanceOf(BizException.class)
                .satisfies(e -> assertThat(((BizException) e).code()).isEqualTo("SUP_WEBHOOK_SIGNATURE_INVALID"));
        assertThat(count("SELECT COUNT(*) FROM supply_inbox WHERE dedup_key = ?", messageId))
                .isZero();

        Map<String, String> headers = Map.of("sign", msg.get("sign").asString());
        assertThat(inbox.receive("cj", "cj-main", headers, body).duplicate()).isFalse();
        assertThat(inbox.receive("cj", "cj-main", headers, body).duplicate()).isTrue();
        assertThat(count("SELECT COUNT(*) FROM supply_inbox WHERE dedup_key = ?", messageId))
                .isEqualTo(1);
        replayed.add(messageId);
        inboxConsumer.runDue();
        assertThat(status(po.poNo())).isEqualTo("IN_FULFILLMENT");
    }

    @Test
    void unknownOutcomeLooksUpBeforeRetry() throws Exception {
        long offer = bindCj("CJP-LAMP-001", "CJV-LAMP-W", 1);
        PurchaseOrderView po = create(offer, 1);
        control(
                "POST",
                "/_mock/faults",
                "{\"kind\":\"timeout\",\"path\":\"createOrderV3\",\"count\":1,\"delayMs\":6000}");
        drive(po.poNo(), "ACCEPTED");
        List<String> trail = trail(po.poNo());
        int unknown = trail.indexOf("SUBMIT:UNKNOWN_OUTCOME");
        assertThat(unknown).isNotNegative();
        assertThat(trail.get(unknown + 1)).isEqualTo("LOOKUP:FOUND");
        assertThat(trail.subList(0, unknown)).doesNotContain("LOOKUP:FOUND", "LOOKUP:NOT_FOUND");
        JsonNode list = cjApi("shopping/order/list?orderNumber=" + po.poNo());
        assertThat(list.get("data").get("list")).hasSize(1);
    }

    // ---------------------------------------------------------------- 工具

    long bindCj(String extProductId, String extVariantId, int packQty) {
        var p = catalog.importFromCatalog(cjSupplier, extProductId, 1L);
        long variant = p.variants().stream()
                .filter(v -> v.extVariantId().equals(extVariantId))
                .findFirst()
                .orElseThrow()
                .sourceVariantId();
        long offer = seq.incrementAndGet();
        bindings.bind(
                new BindingApi.BindCommand(offer, offer + 7, cjSupplier, variant, packQty, 1, warehouse, null, 1L));
        return offer;
    }

    long manualVariant(String extVariant, String cost) {
        var p = catalog.importProduct(new SourceCatalogApi.ImportSourceProductCommand(
                manualSupplier,
                "P-" + extVariant,
                "Product " + extVariant,
                null,
                Map.of(),
                List.of(new SourceCatalogApi.VariantInput(
                        extVariant, null, Map.of(), 100, null, null, Money.usd(cost))),
                1L));
        return p.variants().getFirst().sourceVariantId();
    }

    PurchaseOrderView create(long offer, int qty) {
        return purchaseOrders.createForDelivery(new PurchaseOrderApi.CreatePurchaseOrderCommand(
                "DL" + seq.incrementAndGet(),
                "FO" + seq.incrementAndGet(),
                "SO" + seq.incrementAndGet(),
                1L,
                warehouse,
                List.of(new PurchaseOrderApi.Line(1, offer, qty)),
                SHIP_TO,
                1,
                Instant.now().plus(Duration.ofDays(3)),
                DROPSHIP));
    }

    // ---------------------------------------------------------------- S9 索赔与资金对账

    /** S6 写的索赔草稿（claim_no = 售后单号，行 = 订单行 itemId 与平台件数）。 */
    String draftClaim(String poNo, int qty) {
        String claimNo = "AS-S9-" + seq.incrementAndGet();
        claimRepo.insertDraft(
                new ClaimRepository.ClaimDraft(
                        seq.incrementAndGet(),
                        claimNo,
                        cjSupplier,
                        poId(poNo),
                        claimNo,
                        "REFUND",
                        "DAMAGED_IN_SHIPPING",
                        "[{\"lineNo\":\"1\",\"quantity\":" + qty + "}]",
                        null,
                        "USD"),
                Instant.now());
        return claimNo;
    }

    long disputeCreates(String claimNo) throws Exception {
        long n = 0;
        for (JsonNode r : control("GET", "/_mock/requests", null).get("requests")) {
            if ("disputes/create".equals(r.path("op").asString())) {
                n++;
            }
        }
        return n;
    }

    /** S9 验收 draftSubmittedAndSettled、amountCappedByPurchaseCost：超出可赔上限不调包；提交一次、重复提交同一视图；同意退款后只发一次结算事件。 */
    @Test
    void claimDraftSubmittedTrackedAndSettledOnce() throws Exception {
        setFlag("supply.claims", true);
        long offer = bindCj("CJP-MUG-002", "CJV-MUG-BLUE", 1);
        PurchaseOrderView po = create(offer, 2);
        drive(po.poNo(), "ACCEPTED");
        String claimNo = draftClaim(po.poNo(), 2);
        SupplyClaimApi.ClaimView draft = claimApi.get(claimNo);
        assertThat(draft.status()).isEqualTo("DRAFT");
        assertThat(draft.supportsClaims()).isTrue();
        assertThat(draft.deadlineAt()).isNull(); // 草稿直接写库，截止由任务补齐
        long before = disputeCreates(claimNo);

        assertThatThrownBy(() -> claimApi.submit(
                        claimNo,
                        new SupplyClaimApi.ClaimSubmitCommand(
                                "REFUND", Money.usd("1000.00"), null, "broken", List.of(), 1L)))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).errorCode())
                .isEqualTo(SupplyError.SUP_CLAIM_AMOUNT_EXCEEDS);
        assertThat(disputeCreates(claimNo)).isEqualTo(before);

        SupplyClaimApi.ClaimSubmitCommand ok = new SupplyClaimApi.ClaimSubmitCommand(
                "REFUND", Money.usd("5.00"), null, "broken", List.of("https://img.example/a.jpg"), 1L);
        SupplyClaimApi.ClaimView submitted = claimApi.submit(claimNo, ok);
        assertThat(submitted.status()).isEqualTo("SUBMITTED");
        assertThat(submitted.extClaimId()).isNotBlank();
        assertThat(claimApi.submit(claimNo, ok).extClaimId()).isEqualTo(submitted.extClaimId());
        assertThat(disputeCreates(claimNo)).isEqualTo(before + 1);

        control("POST", "/_mock/disputes/" + claimNo + "/resolve", "{\"status\":\"APPROVED\",\"refundAmount\":5.00}");
        assertThat(claimTracker.sync(claimRepo.find(claimNo).orElseThrow())).isTrue();
        assertThat(claimTracker.sync(claimRepo.find(claimNo).orElseThrow())).isTrue();
        SupplyClaimApi.ClaimView settled = claimApi.get(claimNo);
        assertThat(settled.status()).isEqualTo("APPROVED");
        assertThat(settled.settledAmount()).isEqualTo(Money.usd("5.00"));
        assertThat(settled.settlementType()).isEqualTo(SupplierClaimSettled.REFUND_TO_BALANCE);
        assertThat(recorded.of(SupplierClaimSettled.class))
                .filteredOn(e -> e.claimNo().equals(claimNo))
                .singleElement()
                .satisfies(e -> {
                    assertThat(e.settledAmount()).isEqualTo(Money.usd("5.00"));
                    assertThat(e.settlementType()).isEqualTo(SupplierClaimSettled.REFUND_TO_BALANCE);
                    assertThat(e.poNo()).isEqualTo(po.poNo());
                });
    }

    /** S9 验收 deadlineTicketOpenedOnce：截止前 4 天跑两次任务只开一张 CLAIM_DEADLINE。 */
    @Test
    void claimDeadlineTicketOpenedOnce() {
        setFlag("supply.claims", true);
        long offer = bindCj("CJP-MUG-002", "CJV-MUG-BLUE", 1);
        PurchaseOrderView po = create(offer, 1);
        drive(po.poNo(), "ACCEPTED");
        String claimNo = draftClaim(po.poNo(), 1);
        jdbc.sql("UPDATE supply_claim SET created_at = ? WHERE claim_no = ?")
                .params(
                        java.time.LocalDateTime.ofInstant(
                                Instant.now().minus(Duration.ofDays(26)), java.time.ZoneOffset.UTC),
                        claimNo)
                .update();
        claimTracker.deadlineCheck(500);
        claimTracker.deadlineCheck(500);
        assertThat(count("SELECT COUNT(*) FROM supply_exception WHERE type = 'CLAIM_DEADLINE' AND ref_id = ?", claimNo))
                .isEqualTo(1);
        assertThat(claimApi.get(claimNo).deadlineAt()).isBefore(Instant.now().plus(Duration.ofDays(5)));
    }

    /**
     * AI1 动作 21 {@code supply.claim.submit}（platform-spi #914 起）：索赔草稿 → AI 起草提交建议（L1，金额 = 可赔上限）进收件箱，批准前不调供应商；
     * 草稿上限高于供应商可赔上限时批准失败、条目留着；修改后批准（改金额、补证据链接）→ 提交一次；供应商受理前一键撤销 → CANCELLED；受理后（PROCESSING）撤销冲突；金额超过采购成本的提交被校验拒绝、不调供应商。
     */
    @Test
    void claimSubmitActionDraftedApprovedAndUndoneOnlyBeforeAcceptance() throws Exception {
        List<String> agentFlags = List.of("agent.ai", "agent.gateway", "agent.triggers", "agent.trigger.supply-claim");
        setFlag("supply.claims", true);
        agentFlags.forEach(f -> setFlag(f, true));
        try {
            long offer = bindCj("CJP-MUG-002", "CJV-MUG-BLUE", 1);
            PurchaseOrderView po = create(offer, 2);
            drive(po.poNo(), "ACCEPTED");
            String claimNo = draftClaim(po.poNo(), 2);
            SupplyClaimApi.ClaimView draft = claimApi.get(claimNo);
            // 草稿事实里没有单号（#916），桩对所有索赔草稿都建议提交；断言只看本测试的索赔
            CLAUDE.responder(body -> body.contains("claim the cost back from the supplier")
                    ? "{\"decision\":\"SUBMIT\",\"type\":\"REFUND\",\"description\":"
                            + "\"2 unit(s) on line 1 arrived damaged in shipping.\"}"
                    : null);
            long before = disputeCreates(claimNo);

            claimTriggers.draftClaimSubmissions();
            claimTriggers.draftClaimSubmissions(); // 幂等：同一索赔不再调 AI、不重复提交

            List<InboxItemView> pending = agentInbox.pending("supply.claim.submit", "supply-claim:" + claimNo);
            assertThat(pending).hasSize(1);
            InboxItemView item = pending.getFirst();
            assertThat(item.level()).isEqualTo(ActionLevel.L1);
            assertThat(item.source()).isEqualTo("ROLE:order-steward");
            assertThat(JSON.readTree(item.inputJson()).get("amount").decimalValue())
                    .isEqualByComparingTo(draft.maxAmount().amount());
            assertThat(claimApi.get(claimNo).status()).isEqualTo("DRAFT");
            assertThat(disputeCreates(claimNo)).isEqualTo(before);

            // 草稿上限（所选行采购实付）可能高于供应商自己的可赔上限（cj-mock 只按货款）：S9 提交时再卡一次，批准失败、条目留在收件箱、不建纠纷
            assertThatThrownBy(() -> agentInbox.approve(item.id(), 1L))
                    .isInstanceOf(BizException.class)
                    .extracting(e -> ((BizException) e).errorCode())
                    .isEqualTo(SupplyError.SUP_CLAIM_AMOUNT_EXCEEDS);
            assertThat(agentInbox.pending("supply.claim.submit", "supply-claim:" + claimNo))
                    .hasSize(1);
            assertThat(disputeCreates(claimNo)).isEqualTo(before);

            // 修改后批准：改金额、补证据链接 → 提交一次
            ObjectNode edited = (ObjectNode) JSON.readTree(item.inputJson());
            edited.put("amount", new BigDecimal("5.00"));
            edited.putArray("evidenceUrls").add("https://img.example/claim-a.jpg");
            InboxItemView done = agentInbox.approveWithEdit(item.id(), JSON.writeValueAsString(edited), 1L);
            SupplyClaimApi.ClaimView submitted = claimApi.get(claimNo);
            assertThat(submitted.status()).isEqualTo("SUBMITTED");
            assertThat(submitted.extClaimId()).isNotBlank();
            assertThat(submitted.requestedAmount()).isEqualTo(Money.usd("5.00"));
            assertThat(disputeCreates(claimNo)).isEqualTo(before + 1);

            agentInbox.rollback(done.runId(), 1L);
            assertThat(claimApi.get(claimNo).status()).isEqualTo("CANCELLED");

            // 供应商已受理（PROCESSING）后不可回滚
            String second = draftClaim(po.poNo(), 1);
            ActionSubmitResult r = submitClaim(second, new BigDecimal("5.00"));
            assertThat(r.errors()).isEmpty();
            InboxItemView done2 = agentInbox.approve(r.inboxItemId(), 1L);
            control("POST", "/_mock/disputes/" + second + "/resolve", "{\"status\":\"IN_REVIEW\"}");
            assertThat(claimTracker.sync(claimRepo.find(second).orElseThrow())).isTrue();
            assertThat(claimApi.get(second).status()).isEqualTo("PROCESSING");
            assertThatThrownBy(() -> agentInbox.rollback(done2.runId(), 1L))
                    .isInstanceOf(BizException.class)
                    .extracting(e -> ((BizException) e).errorCode())
                    .isEqualTo(AgentError.AGT_ROLLBACK_CONFLICT);
            assertThat(claimApi.get(second).status()).isEqualTo("PROCESSING");

            // 金额超过所选行采购实付：校验拒绝，不进收件箱、不调供应商
            String third = draftClaim(po.poNo(), 1);
            long creates = disputeCreates(third);
            ActionSubmitResult over =
                    submitClaim(third, claimApi.get(third).maxAmount().amount().add(BigDecimal.ONE));
            assertThat(over.errors()).contains("amount.exceedsCost");
            assertThat(over.inboxItemId()).isNull();
            assertThat(disputeCreates(third)).isEqualTo(creates);
            assertThat(claimApi.get(third).status()).isEqualTo("DRAFT");
        } finally {
            agentFlags.forEach(f -> setFlag(f, false));
            CLAUDE.responder(body -> null);
        }
    }

    ActionSubmitResult submitClaim(String claimNo, BigDecimal amount) {
        return gateway.submit(new ActionRequest(
                "supply.claim.submit",
                BizContext.of("self.vsmall.2c"),
                "{\"claimNo\":\"" + claimNo + "\",\"type\":\"REFUND\",\"amount\":" + amount.toPlainString()
                        + ",\"description\":\"Units arrived damaged in shipping.\",\"evidenceUrls\":[]}",
                "USER:1",
                null,
                null,
                "cj-claim-" + claimNo,
                false));
    }

    /** S9 验收 diffCreatesTicket、walletOnlyTxnFlagged、statementIdempotent，充值到账发事件并入账。 */
    @Test
    void walletStatementReconcilesAndFlagsDiffs() throws Exception {
        setFlag("supply.wallet-recon", true);
        long offer = bindCj("CJP-MUG-002", "CJV-MUG-BLUE", 1);
        PurchaseOrderView po = create(offer, 1);
        drive(po.poNo(), "ACCEPTED");
        String ext = extOrderId(po.poNo());
        JsonNode pay = null;
        for (JsonNode t : control("GET", "/_mock/wallet", null).get("txns")) {
            if ("PAY".equals(t.path("type").asString())
                    && ext.equals(t.path("orderId").asString())) {
                pay = t;
            }
        }
        assertThat(pay).as("cj-mock PAY txn for %s", ext).isNotNull();
        BigDecimal paid = new BigDecimal(pay.get("amount").asString()).negate();
        // 流水少扣 1 美元（金额不符）、一笔本地没有的扣款、一笔充值
        control(
                "POST",
                "/_mock/wallet/txns",
                "{\"id\":\"" + pay.get("id").asString() + "\",\"type\":\"PAY\",\"amount\":"
                        + paid.subtract(BigDecimal.ONE).negate() + ",\"orderId\":\"" + ext + "\"}");
        String orphan = "TXN-ORPHAN-" + tag;
        control(
                "POST",
                "/_mock/wallet/txns",
                "{\"id\":\"" + orphan + "\",\"type\":\"PAY\",\"amount\":-7.5,\"orderId\":\"CJ-NOWHERE-" + tag + "\"}");
        String topUp = "TXN-TOPUP-" + tag;
        control("POST", "/_mock/wallet/txns", "{\"id\":\"" + topUp + "\",\"type\":\"RECHARGE\",\"amount\":500}");

        Instant now = Instant.now();
        assertThat(walletService.syncStatement("cj-main", now.minus(Duration.ofDays(1)), now.plusSeconds(60)))
                .isPositive();
        long rows = count("SELECT COUNT(*) FROM supply_wallet_txn WHERE connection_id = 'cj-main'");
        assertThat(walletService.syncStatement("cj-main", now.minus(Duration.ofDays(1)), now.plusSeconds(60)))
                .isZero();
        assertThat(count("SELECT COUNT(*) FROM supply_wallet_txn WHERE connection_id = 'cj-main'"))
                .isEqualTo(rows);
        assertThat(recorded.of(SupplierWalletToppedUp.class))
                .filteredOn(e -> e.extTxnId().equals(topUp))
                .singleElement()
                .satisfies(e -> assertThat(e.amount()).isEqualTo(Money.usd("500.00")));
        // 结算：预充值借 SUPPLIER_PREPAID、贷 PLATFORM_BANK（用户 2026-11-21 决定 S9-2）
        org.awaitility.Awaitility.await()
                .atMost(Duration.ofSeconds(20))
                .until(() -> count(
                                "SELECT COUNT(*) FROM ledger_posting p JOIN ledger_journal j ON j.journal_no = p.journal_no"
                                        + " WHERE j.biz_type = 'SUPPLIER_TOPUP' AND j.biz_no = ? AND p.account_code = 'SUPPLIER_PREPAID'"
                                        + " AND p.direction = 'D' AND p.amount = 500.00",
                                "cj-main:" + topUp)
                        == 1);

        LocalDate today = LocalDate.now(ZoneId.of("America/Los_Angeles"));
        walletService.reconcile("cj-main", today, today);
        assertThat(jdbc.sql("SELECT status FROM supply_recon_diff WHERE ref_id = ? AND diff_type = 'AMOUNT_MISMATCH'")
                        .param(po.poNo())
                        .query(String.class)
                        .single())
                .isEqualTo("PENDING_NEXT_DAY");
        assertThat(count("SELECT COUNT(*) FROM supply_exception WHERE type = 'RECON_DIFF'"))
                .isZero();
        walletService.reconcile("cj-main", today, today.plusDays(1));
        Map<String, Object> diff = jdbc.sql("SELECT id, status, expected_amount, actual_amount FROM supply_recon_diff"
                        + " WHERE ref_id = ? AND diff_type = 'AMOUNT_MISMATCH'")
                .param(po.poNo())
                .query()
                .singleRow();
        assertThat(diff.get("status")).isEqualTo("OPEN");
        assertThat((BigDecimal) diff.get("expected_amount")).isEqualByComparingTo(paid);
        assertThat((BigDecimal) diff.get("actual_amount")).isEqualByComparingTo(paid.subtract(BigDecimal.ONE));
        assertThat(count(
                        "SELECT COUNT(*) FROM supply_exception WHERE type = 'RECON_DIFF' AND ref_id = ?",
                        String.valueOf(diff.get("id"))))
                .isEqualTo(1);
        assertThat(jdbc.sql("SELECT status FROM supply_recon_diff WHERE ref_id = ? AND diff_type = 'WALLET_ONLY'")
                        .param(orphan)
                        .query(String.class)
                        .single())
                .isEqualTo("OPEN");
        long open = todoCounts.stream()
                .filter(t -> t.types().contains("SUPPLY_RECON_DIFF"))
                .findFirst()
                .orElseThrow()
                .countTodo(TodoScope.OPS, 1L, List.of("SUPPLY_RECON_DIFF"))
                .get("SUPPLY_RECON_DIFF");
        assertThat(open).isGreaterThanOrEqualTo(2);

        // 财务处理：说明必填，处理后差异关闭、工单关闭
        SupplyFinanceApi.ReconDiffView v = finance.reconDiffs(null, "cj-main", 500).stream()
                .filter(d -> d.refId().equals(orphan))
                .findFirst()
                .orElseThrow();
        assertThatThrownBy(() -> finance.resolveDiff(v.id(), v.version(), "RESOLVED", " ", 5L))
                .isInstanceOf(BizException.class);
        assertThat(finance.resolveDiff(v.id(), v.version(), "IGNORED", "manual order in CJ backend", 5L)
                        .status())
                .isEqualTo("IGNORED");
        assertThat(count(
                        "SELECT COUNT(*) FROM supply_exception WHERE type = 'RECON_DIFF' AND ref_id = ? AND status = 'OPEN'",
                        String.valueOf(v.id())))
                .isZero();
    }

    /** S9 验收 lowBalanceAlerts：近 7 天日均采购扣款 ≥ 100、余额 250 → WALLET_LOW 一张；余额恢复后自动关闭。 */
    @Test
    void lowBalanceOpensAndClosesTheWatermarkTicket() throws Exception {
        setFlag("supply.wallet-recon", true);
        for (int d = 1; d <= 7; d++) {
            control(
                    "POST",
                    "/_mock/wallet/txns",
                    "{\"id\":\"TXN-AVG-" + tag + "-" + d + "\",\"type\":\"PAY\",\"amount\":-100,"
                            + "\"orderId\":\"CJ-AVG-" + tag + "\",\"at\":\""
                            + Instant.now().minus(Duration.ofHours(20L * d)) + "\"}");
        }
        Instant now = Instant.now();
        walletService.syncStatement("cj-main", now.minus(Duration.ofDays(8)), now.plusSeconds(60));
        control("POST", "/_mock/wallet", "{\"balance\":250}");
        walletService.watermark();
        assertThat(
                        count(
                                "SELECT COUNT(*) FROM supply_exception WHERE type = 'WALLET_LOW' AND ref_id = 'cj-main' AND status = 'OPEN'"))
                .isEqualTo(1);
        SupplyFinanceApi.WalletOverview w = finance.walletOverview().stream()
                .filter(x -> x.connectionId().equals("cj-main"))
                .findFirst()
                .orElseThrow();
        assertThat(w.low()).isTrue();
        assertThat(w.daysLeft()).isLessThanOrEqualTo(new BigDecimal("2.50"));
        walletService.watermark();
        assertThat(count("SELECT COUNT(*) FROM supply_exception WHERE type = 'WALLET_LOW' AND ref_id = 'cj-main'"))
                .isEqualTo(1);
        control("POST", "/_mock/wallet", "{\"balance\":100000}");
        walletService.watermark();
        assertThat(
                        count(
                                "SELECT COUNT(*) FROM supply_exception WHERE type = 'WALLET_LOW' AND ref_id = 'cj-main' AND status = 'OPEN'"))
                .isZero();
    }

    /** 反复调提交循环直到采购单到达目标状态（每轮最多 6 步；结果未知等带退避的步骤把到期时间提前）。 */
    void drive(String poNo, String target) {
        for (int i = 0; i < 30 && !target.equals(status(poNo)); i++) {
            makeDue(poNo);
            submitter.process(poId(poNo));
        }
        assertThat(status(poNo))
                .as("purchase order %s, trail %s", poNo, trail(poNo))
                .isEqualTo(target);
    }

    /** 把在提交循环里的采购单设为到期。 */
    void makeDue(String poNo) {
        // 用应用时钟往前拨（不用库里的 UTC_TIMESTAMP：共享 MySQL 与 JVM 的时钟可能有偏差，库的时间偏快时采购单反而成了「未到期」）
        jdbc.sql("UPDATE supply_purchase_order SET next_attempt_at = ? WHERE po_no = ? AND next_attempt_at IS NOT NULL")
                .params(
                        java.sql.Timestamp.valueOf(java.time.LocalDateTime.ofInstant(
                                Instant.now().minusSeconds(60), java.time.ZoneOffset.UTC)),
                        poNo)
                .update();
    }

    /** 把 cj-mock 新推送的 webhook 原样交给收件箱，再消费。 */
    void replay() throws Exception {
        for (JsonNode w : newWebhooks()) {
            byte[] body = w.get("body").asString().getBytes(StandardCharsets.UTF_8);
            inbox.receive("cj", "cj-main", Map.of("sign", w.get("sign").asString()), body);
            replayed.add(w.get("messageId").asString());
        }
        while (inboxConsumer.runDue() > 0) {
            // 消费到没有到期的收件为止
        }
    }

    List<JsonNode> newWebhooks() throws Exception {
        List<JsonNode> out = new ArrayList<>();
        for (JsonNode w : control("GET", "/_mock/webhooks", null).get("webhooks")) {
            if (!replayed.contains(w.get("messageId").asString())) {
                out.add(w);
            }
        }
        return out;
    }

    Set<String> webhookIds() throws Exception {
        Set<String> ids = new HashSet<>();
        control("GET", "/_mock/webhooks", null)
                .get("webhooks")
                .forEach(w -> ids.add(w.get("messageId").asString()));
        return ids;
    }

    String base() {
        return "http://" + CJ.getHost() + ":" + CJ.getMappedPort(12116);
    }

    JsonNode control(String method, String path, String body) throws IOException, InterruptedException {
        HttpRequest.Builder b =
                HttpRequest.newBuilder(URI.create(base() + path)).timeout(Duration.ofSeconds(20));
        if (body != null) {
            b.header("Content-Type", "application/json");
        }
        b.method(
                method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        HttpResponse<String> res = http.send(b.build(), HttpResponse.BodyHandlers.ofString());
        assertThat(res.statusCode()).as("%s %s -> %s", method, path, res.body()).isEqualTo(200);
        return JSON.readTree(res.body());
    }

    JsonNode cjApi(String pathAndQuery) throws IOException, InterruptedException {
        JsonNode token = JSON.readTree(http.send(
                        HttpRequest.newBuilder(URI.create(base() + "/api2.0/v1/authentication/getAccessToken"))
                                .header("Content-Type", "application/json")
                                .POST(HttpRequest.BodyPublishers.ofString("{\"apiKey\":\"mock_cj_api_key\"}"))
                                .build(),
                        HttpResponse.BodyHandlers.ofString())
                .body());
        return JSON.readTree(http.send(
                        HttpRequest.newBuilder(URI.create(base() + "/api2.0/v1/" + pathAndQuery))
                                .header(
                                        "CJ-Access-Token",
                                        token.get("data").get("accessToken").asString())
                                .GET()
                                .build(),
                        HttpResponse.BodyHandlers.ofString())
                .body());
    }

    JsonNode mockOrder(String poNo) throws IOException, InterruptedException {
        return cjApi("shopping/order/list?orderNumber=" + poNo)
                .get("data")
                .get("list")
                .get(0);
    }

    long createCalls(String poNo) throws IOException, InterruptedException {
        long n = 0;
        for (JsonNode r : control("GET", "/_mock/requests", null).get("requests")) {
            if ("shopping/order/createOrderV3".equals(r.path("op").asString())
                    && poNo.equals(r.path("orderNumber").asString())) {
                n++;
            }
        }
        return n;
    }

    Map<String, String> supplierOrders(String poNo) {
        Map<String, String> m = new java.util.LinkedHashMap<>();
        jdbc.sql("SELECT ext_order_id, status FROM supply_supplier_order WHERE po_id = ? ORDER BY id")
                .param(poId(poNo))
                .query((rs, i) -> m.put(rs.getString(1), rs.getString(2)))
                .list();
        return m;
    }

    String extOrderId(String poNo) {
        return jdbc.sql("SELECT ext_order_id FROM supply_purchase_order WHERE po_no = ?")
                .param(poNo)
                .query(String.class)
                .single();
    }

    long poId(String poNo) {
        return jdbc.sql("SELECT id FROM supply_purchase_order WHERE po_no = ?")
                .param(poNo)
                .query(Long.class)
                .single();
    }

    String lastAction(String poNo) {
        return jdbc.sql("SELECT last_action FROM supply_purchase_order WHERE po_no = ?")
                .param(poNo)
                .query(String.class)
                .single();
    }

    String status(String poNo) {
        return jdbc.sql("SELECT status FROM supply_purchase_order WHERE po_no = ?")
                .param(poNo)
                .query(String.class)
                .single();
    }

    List<String> trail(String poNo) {
        return jdbc.sql("SELECT CONCAT(operation, ':', outcome) FROM supply_po_call WHERE po_id = ? ORDER BY id")
                .param(poId(poNo))
                .query(String.class)
                .list();
    }

    long count(String sql, Object... params) {
        return jdbc.sql(sql).params(params).query(Long.class).single();
    }

    void setFlag(String key, boolean on) {
        jdbc.sql("UPDATE feature_flag SET enabled = ? WHERE flag_key = ?")
                .params(on ? 1 : 0, key)
                .update();
        flags.invalidate();
    }
}
