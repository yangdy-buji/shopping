package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.Quantity;
import com.yuanyuan.config.application.DbFeatureFlags;
import com.yuanyuan.events.inventory.StockChanged;
import com.yuanyuan.events.inventory.StockValueChanged;
import com.yuanyuan.events.trade.OrderPaid;
import com.yuanyuan.inventory.api.InventoryError;
import com.yuanyuan.inventory.api.StockApi;
import com.yuanyuan.inventory.api.StockManageApi;
import com.yuanyuan.inventory.api.StockManageApi.SupplierSyncResult;
import com.yuanyuan.inventory.api.StockManageApi.SyncSupplierStockCommand;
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
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
import org.springframework.context.annotation.Bean;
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
 * 供应商虚拟仓（供应链 S1，评审页 B5、B6；变更 platform-spi #300–#319），MySQL + Redis + stripe-mock + Mailpit，不用替身：
 *
 * <ol>
 *   <li>后台：开关关闭时不能建 SUPPLIER 仓；打开后建虚拟仓（缺省优先级 500、不能设为默认）；商品 D 只在虚拟仓有货（经
 *       {@code StockManageApi.syncSupplierAvailable} 同步写入），商品 S 在自营默认仓入库
 *   <li>买家同时买 D 与 S：结算按现有逻辑拆两张子单（选仓、运费、税照常），虚拟仓子单 biz_code = dropship.self.vsmall.2c，
 *       自营仓子单 self.vsmall.2c；经 stripe-mock + webhook 支付成功
 *   <li>不记库存价值：虚拟仓的同步、预占、扣减、出库都不产生 StockValueChanged（事件发布登记表与监听都没有），offer_cost 没有 D，
 *       出库流水与 shippedCosts 成本为空；自营仓入库照常有 StockValueChanged（对照）
 *   <li>同步规则：报告 10、默认安全水位 5、已锁 2 → 可售 3；旧观测时间忽略；同一请求号重复返回 DUPLICATE；报告降为 0 时 StockChanged 无货
 *   <li>禁止人工改数与退货入虚拟仓；非虚拟仓不能同步
 * </ol>
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.flyway.enabled=true", "management.server.port=0"})
@ActiveProfiles({"web", "test"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class SupplierWarehouseIntegrationTest {

    static final String WEBHOOK_SECRET = "whsec_test_local_only";
    static final String BUYER_EMAIL = "supplier.buyer@example.test";
    static final long SELLER = 1L;
    static final long OAK = 1L;
    static final String DROPSHIP = "dropship.self.vsmall.2c";
    static final String SELF = "self.vsmall.2c";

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
        Recorded recorded() {
            return new Recorded();
        }
    }

    /** 只记录事件（事务结束后），不替代任何实现。 */
    static class Recorded {
        final List<DomainEvent> events = new CopyOnWriteArrayList<>();

        @RecordedAfterCommit
        public void on(StockChanged e) {
            events.add(e);
        }

        @RecordedAfterCommit
        public void on(StockValueChanged e) {
            events.add(e);
        }

        @RecordedAfterCommit
        public void on(OrderPaid e) {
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
    Recorded recorded;

    @Autowired
    DbFeatureFlags flags;

    @Autowired
    StockManageApi stockManage;

    @Autowired
    StockApi stockApi;

    final JsonMapper json = JsonMapper.builder().build();
    final String tag = UUID.randomUUID().toString().substring(0, 6);
    Browser admin;
    Browser buyer;
    String addressId;
    long supplierWh;
    String offerD;
    String offerS;
    String productD;
    String dropshipOrder;

    // ---------------------------------------------------------------- 1. 后台：虚拟仓、商品、同步与入库

    @Test
    @Order(1)
    void adminCreatesSupplierWarehouseOnlyWhenEnabledAndSyncsItsStock() throws Exception {
        admin = new Browser();
        adminLogin(admin);

        // 开关默认关闭：不能建虚拟仓
        HttpResponse<String> disabled = createSupplierWarehouse("SUP" + tag, false);
        assertThat(disabled.statusCode()).as(disabled.body()).isBetween(400, 499);
        assertThat(body(disabled).get("code").asString()).isEqualTo("INV_SUPPLIER_WAREHOUSE_DISABLED");

        setFlag(true);
        // 不能设为默认仓
        HttpResponse<String> asDefault = createSupplierWarehouse("SUPD" + tag, true);
        assertThat(asDefault.statusCode()).as(asDefault.body()).isEqualTo(400);
        HttpResponse<String> created = createSupplierWarehouse("SUP" + tag, false);
        assertThat(created.statusCode()).as(created.body()).isBetween(200, 299);
        supplierWh = Long.parseLong(body(created).get("warehouseId").asString());
        JsonNode listed = adminOk("GET", "/api/admin/v1/inventory/warehouses/" + supplierWh, null);
        assertThat(listed.get("type").asString()).isEqualTo("SUPPLIER");
        assertThat(listed.get("operatorType").asString()).isEqualTo("PLATFORM");
        assertThat(listed.get("priority").asInt()).isEqualTo(500); // 缺省优先级：平手时排在自营仓（100）之后
        assertThat(listed.get("isDefault").asBoolean()).isFalse();

        String root = adminOk("POST", "/api/admin/v1/catalog/categories", Map.of("name", "Garden " + tag))
                .get("id")
                .asString();
        String leaf = adminOk(
                        "POST",
                        "/api/admin/v1/catalog/categories",
                        Map.of("parentId", root, "name", "Planters " + tag, "taxCode", "txcd_99999999"))
                .get("id")
                .asString();
        String brand = adminOk("POST", "/api/admin/v1/catalog/brands", Map.of("name", "Dropbrand " + tag))
                .get("id")
                .asString();
        String[] d = offer(family(leaf, brand, "Planter"), "PLT", "Dropship Planter " + tag, 3);
        offerD = d[0];
        productD = d[1];
        offerS = offer(family(leaf, brand, "Trowel"), "TRW", "Self Trowel " + tag, 1)[0];
        adminOk("POST", "/api/admin/v1/prices/changes", priceChange(offerD, "39.00"));
        adminOk("POST", "/api/admin/v1/prices/changes", priceChange(offerS, "12.50"));

        // D 只在虚拟仓有货：供应链（S3）以后调用的同步入口，这里直接调用；默认仓 OAK1 只有 OfferChanged 建的 0 库存行
        SupplierSyncResult r = sync(offerD, "20", null, Instant.now(), "sync-" + tag + "-1");
        assertThat(r.outcome()).isEqualTo(SupplierSyncResult.APPLIED);
        assertThat(r.available()).isEqualByComparingTo("15"); // 20 − 默认安全水位 max(5, 2)
        assertThat(stock(offerD, supplierWh, "ext_available")).isEqualByComparingTo("20");
        assertThat(stock(offerD, OAK, "available")).isEqualByComparingTo("0");
        // S 在自营默认仓入库（对照：自营仓照常计价）
        inbound(OAK, offerS, 30);
        for (String o : List.of(offerD, offerS)) {
            await().atMost(Duration.ofSeconds(20))
                    .untilAsserted(() -> assertThat(adminOk("GET", "/api/admin/v1/offers/" + o, null)
                                    .get("status")
                                    .asString())
                            .isEqualTo("ON_SHELF"));
        }
        assertThat(recorded.of(StockChanged.class).stream()
                        .filter(e -> e.offerId() == Long.parseLong(offerD))
                        .map(StockChanged::inStock))
                .containsExactly(true);

        // 平台配送默认运费模板：固定 6.99（同一卖家 + 配送方 + 配送方式只算一次）
        adminOk(
                "POST",
                "/api/admin/v1/fulfillment/freight-templates",
                json.readTree(
                        "{\"name\":\"Supplier flat " + tag + "\",\"deliveryBy\":\"PLATFORM\",\"chargeMode\":\"FIXED\","
                                + "\"isDefault\":true,\"rules\":[{\"serviceLevel\":\"STANDARD\",\"regionType\":\"ALL\","
                                + "\"undeliverable\":false,\"firstUnit\":\"1\",\"firstFee\":{\"amount\":\"6.99\",\"currency\":\"USD\"},"
                                + "\"priority\":10}]}"));
    }

    // ---------------------------------------------------------------- 2. 下单：虚拟仓子单为直发身份

    @Test
    @Order(2)
    void offerOnlyInSupplierWarehouseCanBeOrdered() throws Exception {
        buyer = new Browser();
        login(buyer, BUYER_EMAIL);
        addressId = createAddress(buyer, "CO", "80202", "Denver");
        add(offerD, 1);
        add(offerS, 2);

        JsonNode page = checkoutFromCart();
        JsonNode summary = component(page, "summary").get("data");
        assertThat(money(summary, "itemAmount")).isEqualByComparingTo("64.00"); // 39.00 + 2 × 12.50
        assertThat(money(summary, "freight")).isEqualByComparingTo("6.99");
        assertThat(money(summary, "tax")).isPositive();
        assertThat(component(page, "submitBar").get("data").get("orderCount").asInt())
                .isEqualTo(2);

        JsonNode r = submit(page, "ctoken_supplier_paid");
        String parent = r.get("parentOrderNo").asString();
        Map<Long, String> bizByWarehouse = new HashMap<>();
        Map<Long, String> orderByWarehouse = new HashMap<>();
        jdbc.sql("SELECT order_no, warehouse_id, biz_code FROM trade_order WHERE parent_order_no = ?")
                .param(parent)
                .query((rs, i) -> {
                    bizByWarehouse.put(rs.getLong("warehouse_id"), rs.getString("biz_code"));
                    orderByWarehouse.put(rs.getLong("warehouse_id"), rs.getString("order_no"));
                    return null;
                })
                .list();
        // 拆单：D 从虚拟仓发、S 从自营默认仓发；业务身份按发货仓类型解析
        assertThat(bizByWarehouse).containsOnly(Map.entry(supplierWh, DROPSHIP), Map.entry(OAK, SELF));
        dropshipOrder = orderByWarehouse.get(supplierWh);
        assertThat(stock(offerD, supplierWh, "locked")).isEqualByComparingTo("1");
        assertThat(stock(offerD, supplierWh, "available")).isEqualByComparingTo("14");

        String pi = paymentIntentOf(parent);
        long cents = total(parent).movePointRight(2).longValueExact();
        HttpResponse<String> hook = webhook(succeeded("evt_" + UUID.randomUUID(), pi, cents, "ch_" + tag));
        assertThat(hook.statusCode()).as(hook.body()).isEqualTo(200);
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            assertThat(column("SELECT pay_status FROM parent_order WHERE parent_order_no = ?", parent))
                    .isEqualTo("PAID");
            assertThat(jdbc.sql("SELECT status FROM trade_order WHERE parent_order_no = ?")
                            .param(parent)
                            .query(String.class)
                            .list())
                    .containsOnly("WAIT_SHIP");
            assertThat(stock(offerD, supplierWh, "committed")).isEqualByComparingTo("1");
        });
        assertThat(stock(offerD, supplierWh, "locked")).isEqualByComparingTo("0");
        assertThat(recorded.of(OrderPaid.class).stream()
                        .filter(e -> e.bizNo().equals(dropshipOrder))
                        .map(OrderPaid::bizCode))
                .containsExactly(DROPSHIP);
    }

    // ---------------------------------------------------------------- 3. 不记库存价值

    @Test
    @Order(3)
    void supplierWarehouseHasNoStockValue() {
        long itemId = jdbc.sql("SELECT item_id FROM order_item WHERE order_no = ? AND offer_id = ?")
                .params(dropshipOrder, Long.parseLong(offerD))
                .query(Long.class)
                .single();
        String deliveryNo = "S1PKG" + tag;
        stockApi.ship(new StockApi.ShipCommand(
                deliveryNo, dropshipOrder, List.of(new StockApi.ShipLine(itemId, supplierWh, Quantity.of(1)))));
        assertThat(stock(offerD, supplierWh, "committed")).isEqualByComparingTo("0");
        assertThat(stockApi.shippedCosts(deliveryNo)).singleElement().satisfies(c -> {
            assertThat(c.warehouseId()).isEqualTo(supplierWh);
            assertThat(c.unitCost()).isNull();
            assertThat(c.cost()).isNull();
        });
        assertThat(count("SELECT COUNT(*) FROM offer_cost WHERE offer_id = " + offerD))
                .isZero();
        assertThat(count("SELECT COUNT(*) FROM stock_log WHERE offer_id = " + offerD + " AND unit_cost IS NOT NULL"))
                .isZero();
        // 同步（SUPPLIER_SYNC）、预占、扣减、出库都有流水，但没有任何 StockValueChanged
        assertThat(jdbc.sql("SELECT DISTINCT biz_type FROM stock_log WHERE offer_id = ? AND warehouse_id = ?")
                        .params(Long.parseLong(offerD), supplierWh)
                        .query(String.class)
                        .list())
                .contains("SUPPLIER_SYNC", "LOCK", "DEDUCT", "SHIP");
        assertThat(valueEventsMentioning(offerD)).isZero();
        assertThat(recorded.of(StockValueChanged.class).stream()
                        .flatMap(e -> e.lines().stream())
                        .filter(l -> l.offerId() == Long.parseLong(offerD) || l.warehouseId() == supplierWh))
                .isEmpty();
        // 对照：自营仓入库照常计价
        assertThat(valueEventsMentioning(offerS)).isPositive();
        assertThat(count("SELECT COUNT(*) FROM offer_cost WHERE offer_id = " + offerS))
                .isEqualTo(1);
    }

    // ---------------------------------------------------------------- 4. 同步规则

    @Test
    @Order(4)
    void syncRespectsLockedAndSafety() {
        String parent = "S1LOCK" + tag;
        StockApi.SourceAndLockResult locked = stockApi.sourceAndLock(new StockApi.SourceAndLockCommand(
                parent,
                SELLER,
                new StockApi.ShipToDto("80202", "CO", "US"),
                List.of(new StockApi.LockLine(
                        parent + "-1",
                        9_100_001L,
                        "GOODS",
                        null,
                        Long.parseLong(offerD),
                        Long.parseLong(productD),
                        Quantity.of(2),
                        Money.usd("78.00"),
                        Set.of(),
                        null))));
        assertThat(locked.allocations()).singleElement().satisfies(a -> {
            assertThat(a.warehouse().id()).isEqualTo(supplierWh);
            assertThat(a.warehouse().type()).isEqualTo("SUPPLIER");
        });
        assertThat(stock(offerD, supplierWh, "locked")).isEqualByComparingTo("2");

        Instant t = Instant.now();
        // 报告 10、默认安全水位 max(5, 1) = 5、已锁 2 → 可售 3
        SupplierSyncResult r = sync(offerD, "10", null, t, "sync-" + tag + "-2");
        assertThat(r.outcome()).isEqualTo(SupplierSyncResult.APPLIED);
        assertThat(stock(offerD, supplierWh, "available")).isEqualByComparingTo("3");
        // 同一请求号重复：不再处理
        assertThat(sync(offerD, "10", null, t, "sync-" + tag + "-2").outcome()).isEqualTo(SupplierSyncResult.DUPLICATE);
        // 更早观测时间的旧报文忽略
        SupplierSyncResult stale = sync(offerD, "100", null, t.minusSeconds(60), "sync-" + tag + "-3");
        assertThat(stale.outcome()).isEqualTo(SupplierSyncResult.STALE);
        assertThat(stock(offerD, supplierWh, "available")).isEqualByComparingTo("3");
        assertThat(stock(offerD, supplierWh, "ext_available")).isEqualByComparingTo("10");
        // 上限生效：报告 100、上限 4 → 目标 4、已锁 2 → 2
        assertThat(sync(offerD, "100", "4", t.plusSeconds(1), "sync-" + tag + "-4")
                        .available())
                .isEqualByComparingTo("2");

        // 报告降为 0：可售 0，offer 级变为无货
        sync(offerD, "0", null, t.plusSeconds(2), "sync-" + tag + "-5");
        assertThat(stock(offerD, supplierWh, "available")).isEqualByComparingTo("0");
        assertThat(recorded.of(StockChanged.class).stream()
                        .filter(e -> e.offerId() == Long.parseLong(offerD))
                        .map(StockChanged::inStock)
                        .toList())
                .last()
                .isEqualTo(false);
        // 已锁的 2 件仍在（平台本地预占不因供应商数量下降而丢失），释放后回到可售
        assertThat(stock(offerD, supplierWh, "locked")).isEqualByComparingTo("2");
        stockApi.unlock(new StockApi.UnlockCommand(parent, List.of(), "TEST"));
        assertThat(stock(offerD, supplierWh, "locked")).isEqualByComparingTo("0");
        assertThat(valueEventsMentioning(offerD)).isZero();
    }

    // ---------------------------------------------------------------- 5. 禁止人工改数、退货入虚拟仓

    @Test
    @Order(5)
    void manualAdjustmentRejected() throws Exception {
        HttpResponse<String> inbound = admin.send(
                "POST",
                "/api/admin/v1/inventory/adjustments",
                json.writeValueAsString(Map.of(
                        "requestId", UUID.randomUUID().toString(),
                        "warehouseId", String.valueOf(supplierWh),
                        "type", "INBOUND",
                        "supplierName", "Manual",
                        "lines", List.of(Map.of("offerId", offerD, "quantity", "5", "unitCost", "10.00")))),
                true);
        assertThat(inbound.statusCode()).as(inbound.body()).isBetween(400, 499);
        assertThat(body(inbound).get("code").asString()).isEqualTo("INV_SUPPLIER_WAREHOUSE_MANUAL");

        // 已发出的直发货不能退回虚拟仓（直发退货回平台自己的退货地址）
        long itemId = jdbc.sql("SELECT item_id FROM order_item WHERE order_no = ? AND offer_id = ?")
                .params(dropshipOrder, Long.parseLong(offerD))
                .query(Long.class)
                .single();
        assertThatThrownBy(() -> stockApi.restore(new StockApi.RestoreCommand(
                        "AS-S1-" + tag, dropshipOrder, itemId, supplierWh, Quantity.of(1), true)))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.code()).isEqualTo(InventoryError.INV_SUPPLIER_WAREHOUSE_RESTORE.code()));

        // 非虚拟仓不能同步
        assertThatThrownBy(() -> stockManage.syncSupplierAvailable(new SyncSupplierStockCommand(
                        SELLER,
                        OAK,
                        Long.parseLong(offerS),
                        0L,
                        new BigDecimal("5"),
                        null,
                        Instant.now(),
                        "sync-" + tag + "-oak")))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.code()).isEqualTo(InventoryError.INV_NOT_SUPPLIER_WAREHOUSE.code()));

        // 开关关闭后不能再同步；已有虚拟仓库存行保持不变
        setFlag(false);
        assertThatThrownBy(() -> sync(offerD, "50", null, Instant.now(), "sync-" + tag + "-off"))
                .isInstanceOfSatisfying(
                        BizException.class,
                        e -> assertThat(e.code()).isEqualTo(InventoryError.INV_SUPPLIER_WAREHOUSE_DISABLED.code()));
        setFlag(true);
    }

    // ---------------------------------------------------------------- 工具：库存

    SupplierSyncResult sync(String offerId, String reported, String cap, Instant observedAt, String requestId) {
        return stockManage.syncSupplierAvailable(new SyncSupplierStockCommand(
                SELLER,
                supplierWh,
                Long.parseLong(offerId),
                Long.parseLong(productD),
                new BigDecimal(reported),
                cap == null ? null : new BigDecimal(cap),
                observedAt,
                requestId));
    }

    void setFlag(boolean on) {
        jdbc.sql("UPDATE feature_flag SET enabled = ? WHERE flag_key = 'inventory.supplier-warehouse'")
                .param(on ? 1 : 0)
                .update();
        flags.invalidate();
    }

    /** 事件发布登记表里提到该 offer 的 StockValueChanged 条数。 */
    long valueEventsMentioning(String offerId) {
        return jdbc.sql("SELECT COUNT(*) FROM EVENT_PUBLICATION WHERE event_type LIKE ? AND serialized_event LIKE ?")
                .params("%StockValueChanged", "%\"offerId\":" + offerId + ",%")
                .query(Long.class)
                .single();
    }

    long count(String sql) {
        return jdbc.sql(sql).query(Long.class).single();
    }

    BigDecimal stock(String offerId, long warehouseId, String col) {
        return jdbc.sql("SELECT " + col + " FROM stock WHERE offer_id = ? AND warehouse_id = ?")
                .params(Long.parseLong(offerId), warehouseId)
                .query(BigDecimal.class)
                .single();
    }

    // ---------------------------------------------------------------- 工具：后台

    HttpResponse<String> createSupplierWarehouse(String code, boolean isDefault) throws Exception {
        // 不带 priority：接口层对 SUPPLIER 取缺省 500
        return admin.send(
                "POST",
                "/api/admin/v1/inventory/warehouses",
                "{\"code\":\"" + code + "\",\"name\":\"Supplier Ontario " + tag
                        + "\",\"type\":\"SUPPLIER\",\"operatorType\":\"PLATFORM\",\"line1\":\"1 Supplier Way\","
                        + "\"city\":\"Ontario\",\"state\":\"CA\",\"postalCode\":\"91761\","
                        + "\"timezone\":\"America/Los_Angeles\",\"cutoffTime\":\"12:00\",\"handlingDays\":2,"
                        + "\"capabilities\":[],\"isDefault\":" + isDefault + "}",
                true);
    }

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
    String[] offer(String family, String sku, String title, int weightLb) throws Exception {
        Map<String, Object> product = new HashMap<>();
        product.put("requestId", "s1-" + tag + "-" + sku);
        product.put("familyId", family);
        product.put("type", "GOODS");
        product.put("modelNumber", "S1-" + tag + "-" + sku);
        product.put("title", title);
        product.put("variantAttrs", List.of());
        product.put("attrs", List.of());
        product.put("weightLb", weightLb);
        product.put("mainImage", "http://localhost:9100/shop-media/product/" + sku + ".jpg");
        String productId = adminOk("POST", "/api/admin/v1/product-library/products", product)
                .get("productId")
                .asString();
        Map<String, Object> offer = new HashMap<>();
        offer.put("sellerSku", "S1-" + tag + "-" + sku);
        offer.put("productId", productId);
        offer.put("fulfillmentType", "PHYSICAL");
        offer.put(
                "returnPolicy",
                Map.of("returnable", true, "returnDays", 30, "buyerPaysReturnShipping", false, "policyVersion", "v1"));
        offer.put("publishIntent", true);
        String offerId =
                adminOk("POST", "/api/admin/v1/offers", offer).get("offerId").asString();
        await().atMost(Duration.ofSeconds(20))
                .until(() -> jdbc.sql("SELECT COUNT(*) FROM stock WHERE offer_id = ?")
                                .param(Long.parseLong(offerId))
                                .query(Long.class)
                                .single()
                        > 0);
        adminOk("POST", "/api/admin/v1/product-reviews/offers/" + offerId + "/content-review", Map.of("approve", true));
        return new String[] {offerId, productId};
    }

    static Map<String, Object> priceChange(String offerId, String amount) {
        return Map.of(
                "requestId",
                UUID.randomUUID().toString(),
                "reason",
                "s1",
                "items",
                List.of(Map.of(
                        "offerId", offerId, "type", "REGULAR", "amount", Map.of("amount", amount, "currency", "USD"))));
    }

    void inbound(long warehouseId, String offerId, int qty) throws Exception {
        String no = adminOk(
                        "POST",
                        "/api/admin/v1/inventory/adjustments",
                        Map.of(
                                "requestId", UUID.randomUUID().toString(),
                                "warehouseId", String.valueOf(warehouseId),
                                "type", "INBOUND",
                                "supplierName", "S1 Supplier",
                                "lines",
                                        List.of(Map.of(
                                                "offerId",
                                                offerId,
                                                "quantity",
                                                String.valueOf(qty),
                                                "unitCost",
                                                "4.00"))))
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

    // ---------------------------------------------------------------- 工具：买家

    String login(Browser b, String email) throws Exception {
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
        return body(verified).get("userId").asString();
    }

    String createAddress(Browser b, String state, String zip, String city) throws Exception {
        HttpResponse<String> r = b.post(
                "/api/buyer/v1/addresses",
                "{\"address\":{\"receiverName\":\"Supplier Buyer\",\"phone\":\"+13035550100\",\"country\":\"US\","
                        + "\"region\":\"" + state + "\",\"city\":\"" + city
                        + "\",\"line1\":\"1600 Glenarm Pl\",\"postalCode\":\"" + zip + "\"},\"verified\":false}");
        assertThat(r.statusCode()).as(r.body()).isEqualTo(201);
        return body(r).get("id").asString();
    }

    void add(String offerId, int qty) throws Exception {
        HttpResponse<String> r = buyer.post(
                "/api/buyer/v1/cart/items", "{\"offerId\":\"" + offerId + "\",\"quantity\":\"" + qty + "\"}");
        assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
    }

    JsonNode checkoutFromCart() throws Exception {
        JsonNode cart = body(buyer.get("/api/buyer/v1/cart"));
        List<String> ids = new ArrayList<>();
        cart.get("components").forEach(c -> {
            if ("line".equals(c.get("type").asString())) {
                ids.add("\"" + c.get("data").get("cartItemId").asString() + "\"");
            }
        });
        assertThat(ids).hasSize(2);
        HttpResponse<String> created = buyer.post(
                "/api/buyer/v1/checkout/sessions",
                "{\"source\":\"FROM_CART\",\"cartItemIds\":[" + String.join(",", ids) + "],\"addressId\":\"" + addressId
                        + "\"}");
        assertThat(created.statusCode()).as(created.body()).isEqualTo(200);
        return body(created);
    }

    JsonNode submit(JsonNode page, String confirmationToken) throws Exception {
        String sid = page.get("sid").asString();
        String token =
                component(page, "submitBar").get("data").get("submitToken").asString();
        String pay = component(page, "summary")
                .get("data")
                .get("payAmount")
                .get("amount")
                .asString();
        HttpResponse<String> r = buyer.post(
                "/api/buyer/v1/checkout/sessions/" + sid + "/submit",
                "{\"expectVersion\":" + page.get("version").asLong() + ",\"submitToken\":\"" + token
                        + "\",\"expectedPayAmount\":{\"amount\":\"" + pay + "\",\"currency\":\"USD\"},"
                        + "\"paymentMethod\":{\"methodType\":\"CARD\",\"confirmationRef\":\"" + confirmationToken
                        + "\"}}");
        assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
        return body(r);
    }

    // ---------------------------------------------------------------- 工具：Stripe webhook（用 webhook 密钥自签）

    String paymentIntentOf(String parent) {
        return jdbc.sql("SELECT t.channel_payment_id FROM pay_transaction t JOIN pay_order o ON o.pay_no = t.pay_no"
                        + " WHERE o.parent_order_no = ? ORDER BY t.attempt_no DESC LIMIT 1")
                .param(parent)
                .query(String.class)
                .single();
    }

    static String succeeded(String id, String pi, long amount, String charge) {
        return "{\"id\":\"" + id + "\",\"object\":\"event\",\"api_version\":\"2026-09-30.preview\","
                + "\"type\":\"payment_intent.succeeded\",\"created\":"
                + Instant.now().getEpochSecond()
                + ",\"data\":{\"object\":{\"id\":\"" + pi + "\",\"object\":\"payment_intent\",\"amount\":" + amount
                + ",\"amount_received\":" + amount
                + ",\"currency\":\"usd\",\"status\":\"succeeded\",\"latest_charge\":\""
                + charge + "\",\"metadata\":{}}}}";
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

    // ---------------------------------------------------------------- 工具：Mailpit 与通用

    /** 发给该地址的邮件主题。 */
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

    BigDecimal total(String parent) {
        return jdbc.sql("SELECT total_pay_amount FROM parent_order WHERE parent_order_no = ?")
                .param(parent)
                .query(BigDecimal.class)
                .single();
    }

    String column(String sql, String param) {
        return jdbc.sql(sql).param(param).query(String.class).single();
    }

    static BigDecimal money(JsonNode data, String field) {
        JsonNode m = data.get(field);
        return m == null || m.isNull()
                ? BigDecimal.ZERO
                : new BigDecimal(m.get("amount").asString());
    }

    static JsonNode component(JsonNode page, String id) {
        JsonNode c = page.get("components").get(id);
        assertThat(c).as("component " + id).isNotNull();
        return c;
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
