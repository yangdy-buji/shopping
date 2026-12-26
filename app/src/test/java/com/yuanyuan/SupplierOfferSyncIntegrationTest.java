package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import com.yuanyuan.config.application.DbFeatureFlags;
import com.yuanyuan.events.supply.SupplierCostChanged;
import com.yuanyuan.events.supply.SupplierProductDelisted;
import com.yuanyuan.inventory.api.WarehouseAdminApi;
import com.yuanyuan.supply.api.BindingApi;
import com.yuanyuan.supply.api.SourceCatalogApi;
import com.yuanyuan.supply.api.SupplierAdminApi;
import com.yuanyuan.supply.api.SupplyExceptionApi;
import com.yuanyuan.supply.api.SupplyExceptionApi.ExceptionView;
import com.yuanyuan.supply.application.SupplyInboxService;
import com.yuanyuan.trade.api.CartApi;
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
import java.time.LocalTime;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
import org.springframework.boot.data.redis.autoconfigure.DataRedisConnectionDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 供应商下架 / 成本暂停联动 offer（平台 SPI 计划 S10，设计变更 platform-spi #317–#319）。MySQL + Redis；货源提供方是内存供应商测试包，
 * 从 Webhook（{@code /webhooks/supply/memory/sos-hook}）驱动整条链路：收件 → 供应链停掉货源（虚拟仓清零 / 按备用货源重算、成本暂停绑定）
 * → 发事件 → 商品模块判定其他可售来源后下架、成本暂停开运营工单。商品、价格、上下架经管理后台接口，买家能否购买经购物车判定（与结算同一套）。
 *
 * <ol>
 *   <li>货源下架：只在虚拟仓有货的 offer 下架（原因 SUPPLIER_DELISTED）、虚拟仓清零、买家不能加购；之后再推库存仍为 0；供应商重新上架货源后
 *       offer 不自动上架，运营重新上架后重放同一事件不再处理
 *   <li>成本暂停：涨 20% → 下架（SUPPLIER_COST_PAUSED）、绑定暂停、虚拟仓清零、开 COST_PAUSED 工单（成本变化与建议价）；暂停期间库存推送不写入；
 *       处理工单「重试」立即按最近货源库存恢复可售、offer 仍不自动上架，运营重新上架；重放事件不重复开单
 *   <li>有其他可售来源：自营仓有库存的 offer 只停该货源、不下架；同一虚拟仓有备用绑定时按备用货源重算可售，不清零
 *   <li>开关 supply.offer-sync 关闭：不停货源、不下架、不登记消费
 * </ol>
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.flyway.enabled=true",
            "management.server.port=0",
            "SUPPLY_OFFER_SYNC_IT_SECRET=" + SupplierOfferSyncIntegrationTest.SECRET,
            "shop.biz.connections.sos-hook.provider=memory",
            "shop.biz.connections.sos-hook.credentials[webhookSecret]=env:SUPPLY_OFFER_SYNC_IT_SECRET",
        })
@ActiveProfiles({"web", "test"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class SupplierOfferSyncIntegrationTest {

    static final String SECRET = "whsec_supply_offer_sync_it_local_only";
    static final String CONNECTION = "sos-hook";
    static final String CONSUMER = "product.supplier-offer-sync";
    static final long OAK = 1L;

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
        Recorded offerSyncRecorded() {
            return new Recorded();
        }
    }

    /** 只记录供应链下架与成本事件（事务结束后），用于重放。 */
    static class Recorded {
        final List<DomainEvent> events = new CopyOnWriteArrayList<>();

        @RecordedAfterCommit
        public void on(SupplierProductDelisted e) {
            events.add(e);
        }

        @RecordedAfterCommit
        public void on(SupplierCostChanged e) {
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
    WarehouseAdminApi warehouses;

    @Autowired
    SupplierAdminApi suppliers;

    @Autowired
    SourceCatalogApi catalog;

    @Autowired
    BindingApi bindings;

    @Autowired
    SupplyInboxService inbox;

    @Autowired
    SupplyExceptionApi exceptions;

    @Autowired
    CartApi cart;

    @Autowired
    ApplicationEventPublisher publisher;

    @Autowired
    TransactionTemplate tx;

    final JsonMapper json = JsonMapper.builder().build();
    final String tag = UUID.randomUUID().toString().substring(0, 6);
    final AtomicLong seq = new AtomicLong(System.nanoTime() % 1_000_000L * 1000);
    final HttpClient http = HttpClient.newHttpClient();
    Browser admin;
    long warehouse;
    long supplier;
    String leaf;
    String brand;

    /** 每个场景一个货源商品 + 变体 + offer（只在虚拟仓有货、在售）。 */
    record Source(String extProduct, String extVariant, long variantId, long offerId, long productId) {}

    // ---------------------------------------------------------------- 1. 货源下架

    @Test
    @Order(1)
    void delistedSourceTakesOfferOffShelfAndBuyerCannotOrder() throws Exception {
        setUpOnce();
        Source a = source("DLA", "3.00");
        assertThat(sellable(a)).isTrue();
        assertThat(guestAdd(a.offerId()).statusCode()).isEqualTo(200);

        webhook("type=DELISTED\nproduct=" + a.extProduct());
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(offerStatus(a.offerId())).isEqualTo("OFF_SHELF"));
        assertThat(offShelfReason(a.offerId())).isEqualTo("SUPPLIER_DELISTED");
        assertThat(stock(a.offerId(), warehouse, "available")).isEqualByComparingTo("0");
        assertThat(publishIntent(a.offerId())).isFalse();
        // 买家不能下单：购物车判定与结算同一套（商品不在售）
        assertThat(sellable(a)).isFalse();
        assertThat(guestAdd(a.offerId()).statusCode()).isBetween(400, 499);
        assertThat(consumed(a.offerId(), SupplierProductDelisted.class)).isEqualTo(1);

        // 下架后再推库存：已下架变体不再同步，可售仍为 0
        stockWebhook(a.extVariant(), 50);
        assertThat(stock(a.offerId(), warehouse, "available")).isEqualByComparingTo("0");

        // 供应商重新上架货源（重新登记）并推库存：可售恢复，但 offer 不自动上架（publish_intent 已清）
        importSource(a.extProduct(), a.extVariant(), "3.00");
        stockWebhook(a.extVariant(), 40);
        assertThat(stock(a.offerId(), warehouse, "available")).isEqualByComparingTo("35");
        assertThat(offerStatus(a.offerId())).isEqualTo("OFF_SHELF");
        // 运营沿现有上架接口重新上架：原因码清空
        onShelf(a.offerId());
        assertThat(offShelfReason(a.offerId())).isNull();

        // 重放同一事件（同一 eventId）：不再处理，offer 仍在售
        SupplierProductDelisted original = recorded.of(SupplierProductDelisted.class).stream()
                .filter(e -> e.offerIds().contains(a.offerId()))
                .findFirst()
                .orElseThrow();
        replay(original);
        assertThat(offerStatus(a.offerId())).isEqualTo("ON_SHELF");
        assertThat(consumedEvent(original.eventId())).isEqualTo(1);
    }

    // ---------------------------------------------------------------- 2. 成本暂停

    @Test
    @Order(2)
    void costPauseTakesOfferOffShelfOpensTicketAndResumesOnlyByOperator() throws Exception {
        setUpOnce();
        Source b = source("CPB", "3.00");

        webhook("type=COST\nvariant=" + b.extVariant() + "\ncost=3.60");
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(offerStatus(b.offerId())).isEqualTo("OFF_SHELF"));
        assertThat(offShelfReason(b.offerId())).isEqualTo("SUPPLIER_COST_PAUSED");
        assertThat(stock(b.offerId(), warehouse, "available")).isEqualByComparingTo("0");
        assertThat(holdReason(b.variantId())).isEqualTo("COST_PAUSED");
        assertThat(sellable(b)).isFalse();
        ExceptionView ticket = ticket(b.variantId());
        assertThat(ticket.status()).isEqualTo(SupplyExceptionApi.OPEN);
        assertThat(ticket.reasonCode()).isEqualTo("COST_UP");
        assertThat(ticket.supplierId()).isEqualTo(supplier);
        // 成本 3.00 → 3.60（+20%）；建议价保持原加价倍数：39.00 × 1.2 = 46.80 → 46.99
        assertThat(ticket.detail())
                .contains("cost 3.00 -> 3.60 USD (+20.0%)")
                .contains("offer " + b.offerId() + ": price 39.00, suggested 46.99, taken off shelf");

        // 暂停期间库存推送不写入虚拟仓
        stockWebhook(b.extVariant(), 60);
        assertThat(stock(b.offerId(), warehouse, "available")).isEqualByComparingTo("0");

        // 运营处理工单「重试」= 恢复货源：立即按最近一次货源库存（60，安全水位 6）恢复可售；offer 不自动上架
        ExceptionView resolved = exceptions.resolve(new SupplyExceptionApi.ResolveCommand(
                ticket.id(), ticket.version(), SupplyExceptionApi.Action.RETRY, "price adjusted", null, 1L));
        assertThat(resolved.status()).isEqualTo(SupplyExceptionApi.RESOLVED);
        assertThat(holdReason(b.variantId())).isNull();
        assertThat(stock(b.offerId(), warehouse, "available")).isEqualByComparingTo("54");
        assertThat(offerStatus(b.offerId())).isEqualTo("OFF_SHELF");
        onShelf(b.offerId());

        // 重放同一事件：不重复处理，不另开工单
        SupplierCostChanged original = recorded.of(SupplierCostChanged.class).stream()
                .filter(e -> e.sourceVariantId() == b.variantId() && e.paused())
                .findFirst()
                .orElseThrow();
        replay(original);
        assertThat(offerStatus(b.offerId())).isEqualTo("ON_SHELF");
        assertThat(consumedEvent(original.eventId())).isEqualTo(1);
        assertThat(count(
                        "SELECT COUNT(*) FROM supply_exception WHERE type = 'COST_PAUSED' AND ref_type = 'VARIANT'"
                                + " AND ref_id = ?",
                        String.valueOf(b.variantId())))
                .isEqualTo(1);

        // 涨幅不超过阈值（5%）：只记录，不暂停
        Source small = source("CPS", "4.00");
        webhook("type=COST\nvariant=" + small.extVariant() + "\ncost=4.10");
        await().atMost(Duration.ofSeconds(10))
                .until(() -> recorded.of(SupplierCostChanged.class).stream()
                        .anyMatch(e -> e.sourceVariantId() == small.variantId()));
        drainPublications();
        assertThat(offerStatus(small.offerId())).isEqualTo("ON_SHELF");
        assertThat(holdReason(small.variantId())).isNull();
    }

    // ---------------------------------------------------------------- 3. 有其他可售来源

    @Test
    @Order(3)
    void otherSourceKeepsOfferOnSale() throws Exception {
        setUpOnce();
        // 自营默认仓另有库存：只停该货源（虚拟仓清零），不下架
        Source c = source("OSC", "3.00");
        inbound(OAK, c.offerId(), 30);
        webhook("type=DELISTED\nproduct=" + c.extProduct());
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(consumed(c.offerId(), SupplierProductDelisted.class))
                        .isEqualTo(1));
        drainPublications();
        assertThat(stock(c.offerId(), warehouse, "available")).isEqualByComparingTo("0");
        assertThat(offerStatus(c.offerId())).isEqualTo("ON_SHELF");
        assertThat(offShelfReason(c.offerId())).isNull();
        assertThat(sellable(c)).isTrue();

        // 同一虚拟仓有备用绑定（另一货源，priority 更大）：按备用货源的库存重算（20 − 5 = 15），不清零、不下架
        Source e = source("BKE", "3.00");
        long backup = importSource("P-BKE2-" + tag, "V-BKE2-" + tag, "3.20");
        bindings.bind(
                new BindingApi.BindCommand(e.offerId(), e.productId(), supplier, backup, 1, 5, warehouse, null, 1L));
        stockWebhook("V-BKE2-" + tag, 20);
        stockWebhook(e.extVariant(), 40);
        assertThat(stock(e.offerId(), warehouse, "available")).isEqualByComparingTo("35");
        webhook("type=DELISTED\nproduct=" + e.extProduct());
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(consumed(e.offerId(), SupplierProductDelisted.class))
                        .isEqualTo(1));
        drainPublications();
        assertThat(stock(e.offerId(), warehouse, "available")).isEqualByComparingTo("15");
        assertThat(offerStatus(e.offerId())).isEqualTo("ON_SHELF");
    }

    // ---------------------------------------------------------------- 4. 开关关闭

    @Test
    @Order(4)
    void flagOffChangesNothing() throws Exception {
        setUpOnce();
        Source d = source("FOD", "3.00");
        setFlag("supply.offer-sync", false);
        try {
            webhook("type=DELISTED\nproduct=" + d.extProduct());
            webhook("type=COST\nvariant=" + d.extVariant() + "\ncost=9.00");
            await().atMost(Duration.ofSeconds(10))
                    .until(() -> recorded.of(SupplierProductDelisted.class).stream()
                            .anyMatch(x -> x.offerIds().contains(d.offerId())));
            drainPublications();
            assertThat(offerStatus(d.offerId())).isEqualTo("ON_SHELF");
            assertThat(stock(d.offerId(), warehouse, "available")).isEqualByComparingTo("35");
            assertThat(holdReason(d.variantId())).isNull();
            assertThat(consumed(d.offerId(), SupplierProductDelisted.class)).isZero();
            assertThat(consumed(d.offerId(), SupplierCostChanged.class)).isZero();
        } finally {
            setFlag("supply.offer-sync", true);
        }
    }

    // ---------------------------------------------------------------- 准备

    void setUpOnce() throws Exception {
        if (admin != null) {
            return;
        }
        for (String f : List.of("supply.enabled", "supply.sync", "inventory.supplier-warehouse", "supply.offer-sync")) {
            setFlag(f, true);
        }
        admin = new Browser();
        adminLogin(admin);
        warehouse = warehouses.createWarehouse(new WarehouseAdminApi.SaveWarehouseCommand(
                1L,
                "SOS" + tag,
                "Supplier offer sync " + tag,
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
        supplier = suppliers.createSupplier(new SupplierAdminApi.SaveSupplierCommand(
                "SOS" + tag,
                "Supplier offer sync",
                "memory",
                Set.of("DROPSHIP_TO_CONSUMER"),
                "PREPAID_WALLET",
                "US",
                warehouse,
                2,
                null,
                1L));
        suppliers.createConnection(new SupplierAdminApi.SaveConnectionCommand(
                supplier, CONNECTION, "secret:test/" + CONNECTION, null, Map.of("note", "it"), null, null, 1L));
        String root = adminOk("POST", "/api/admin/v1/catalog/categories", Map.of("name", "Kitchen " + tag))
                .get("id")
                .asString();
        leaf = adminOk(
                        "POST",
                        "/api/admin/v1/catalog/categories",
                        Map.of("parentId", root, "name", "Mugs " + tag, "taxCode", "txcd_99999999"))
                .get("id")
                .asString();
        brand = adminOk("POST", "/api/admin/v1/catalog/brands", Map.of("name", "Syncbrand " + tag))
                .get("id")
                .asString();
    }

    /** 货源商品 + 变体 → 平台商品与 offer（价格 39.00）→ 绑定虚拟仓 → 推库存 40（可售 35）→ 自动上架。 */
    Source source(String key, String cost) throws Exception {
        String extProduct = "P-" + key + "-" + tag;
        String extVariant = "V-" + key + "-" + tag;
        long variantId = importSource(extProduct, extVariant, cost);
        String[] o = offer(key);
        long offerId = Long.parseLong(o[0]);
        long productId = Long.parseLong(o[1]);
        adminOk("POST", "/api/admin/v1/prices/changes", priceChange(o[0], "39.00"));
        bindings.bind(new BindingApi.BindCommand(offerId, productId, supplier, variantId, 1, 1, warehouse, null, 1L));
        stockWebhook(extVariant, 40);
        assertThat(stock(offerId, warehouse, "available")).isEqualByComparingTo("35");
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(offerStatus(offerId)).isEqualTo("ON_SHELF"));
        return new Source(extProduct, extVariant, variantId, offerId, productId);
    }

    long importSource(String extProduct, String extVariant, String cost) {
        return catalog.importProduct(new SourceCatalogApi.ImportSourceProductCommand(
                        supplier,
                        extProduct,
                        "Product " + extProduct,
                        null,
                        Map.of(),
                        List.of(new SourceCatalogApi.VariantInput(
                                extVariant, null, Map.of(), 500, null, null, Money.usd(cost))),
                        1L))
                .variants()
                .getFirst()
                .sourceVariantId();
    }

    /** @return [offerId, productId] */
    String[] offer(String key) throws Exception {
        String family = adminOk(
                        "POST",
                        "/api/admin/v1/product-library/families",
                        Map.of(
                                "categoryId",
                                leaf,
                                "brandId",
                                brand,
                                "name",
                                "Mug " + key + " " + tag,
                                "variantAttrIds",
                                List.of()))
                .get("id")
                .asString();
        Map<String, Object> product = new HashMap<>();
        product.put("requestId", "s10-" + tag + "-" + key);
        product.put("familyId", family);
        product.put("type", "GOODS");
        product.put("modelNumber", "S10-" + tag + "-" + key);
        product.put("title", "Dropship Mug " + key + " " + tag);
        product.put("variantAttrs", List.of());
        product.put("attrs", List.of());
        product.put("weightLb", 1);
        product.put("mainImage", "http://localhost:9100/shop-media/product/" + key + ".jpg");
        String productId = adminOk("POST", "/api/admin/v1/product-library/products", product)
                .get("productId")
                .asString();
        Map<String, Object> offer = new HashMap<>();
        offer.put("sellerSku", "S10-" + tag + "-" + key);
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
                "s10",
                "items",
                List.of(Map.of(
                        "offerId", offerId, "type", "REGULAR", "amount", Map.of("amount", amount, "currency", "USD"))));
    }

    void inbound(long warehouseId, long offerId, int qty) throws Exception {
        String no = adminOk(
                        "POST",
                        "/api/admin/v1/inventory/adjustments",
                        Map.of(
                                "requestId", UUID.randomUUID().toString(),
                                "warehouseId", String.valueOf(warehouseId),
                                "type", "INBOUND",
                                "supplierName", "S10 Supplier",
                                "lines",
                                        List.of(Map.of(
                                                "offerId",
                                                String.valueOf(offerId),
                                                "quantity",
                                                String.valueOf(qty),
                                                "unitCost",
                                                "4.00"))))
                .get("adjustmentNo")
                .asString();
        adminOk("POST", "/api/admin/v1/inventory/adjustments/" + no + "/confirm", null);
    }

    void onShelf(long offerId) throws Exception {
        JsonNode r =
                adminOk("POST", "/api/admin/v1/offers/on-shelf", Map.of("offerIds", List.of(String.valueOf(offerId))));
        assertThat(r.toString()).contains(String.valueOf(offerId));
        await().atMost(Duration.ofSeconds(10))
                .untilAsserted(() -> assertThat(offerStatus(offerId)).isEqualTo("ON_SHELF"));
    }

    // ---------------------------------------------------------------- 工具：Webhook 与事件

    void webhook(String fields) throws Exception {
        String body = "messageId=m-" + seq.incrementAndGet() + "\nat=" + Instant.now() + "\n" + fields;
        HttpResponse<String> r = http.send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/webhooks/supply/memory/" + CONNECTION))
                        .header("Content-Type", "text/plain")
                        .header("X-Memory-Signature", sign(body))
                        .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
        consumeAll();
    }

    void stockWebhook(String extVariant, int available) throws Exception {
        webhook("type=STOCK\nvariant=" + extVariant + "\navailable=" + available);
    }

    void consumeAll() {
        await().atMost(Duration.ofSeconds(10)).until(() -> {
            inbox.runDue();
            return count("SELECT COUNT(*) FROM supply_inbox WHERE status = 'RECEIVED'") == 0;
        });
    }

    static String sign(String body) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return HexFormat.of().formatHex(mac.doFinal(body.getBytes(StandardCharsets.UTF_8)));
    }

    /** 重放一个已处理的事件（同一 eventId），等所有监听都处理完。 */
    void replay(DomainEvent e) {
        tx.executeWithoutResult(s -> publisher.publishEvent(e));
        drainPublications();
    }

    /** 等供应链事件在发布登记里没有未完成的条目（异步监听都已处理完）。 */
    void drainPublications() {
        await().atMost(Duration.ofSeconds(20))
                .until(() -> count("SELECT COUNT(*) FROM EVENT_PUBLICATION WHERE completion_date IS NULL"
                                + " AND event_type LIKE 'com.yuanyuan.events.supply.%'")
                        == 0);
    }

    /** 本监听器对提到该 offer 的某类事件登记的消费数。 */
    long consumed(long offerId, Class<? extends DomainEvent> type) {
        return recorded.events.stream()
                .filter(type::isInstance)
                .filter(e -> offerIds(e).contains(offerId))
                .mapToLong(e -> consumedEvent(e.eventId()))
                .sum();
    }

    static List<Long> offerIds(DomainEvent e) {
        return switch (e) {
            case SupplierProductDelisted d -> d.offerIds();
            case SupplierCostChanged c -> c.offerIds();
            default -> List.of();
        };
    }

    long consumedEvent(String eventId) {
        return count("SELECT COUNT(*) FROM consumed_event WHERE event_id = ? AND consumer = ?", eventId, CONSUMER);
    }

    // ---------------------------------------------------------------- 工具：查询

    boolean sellable(Source s) {
        return Boolean.TRUE.equals(
                cart.sellableProducts(List.of(s.productId()), null).get(s.productId()));
    }

    /** 游客加购（买家站同一接口）。 */
    HttpResponse<String> guestAdd(long offerId) throws Exception {
        return new Browser().post("/api/buyer/v1/cart/items", "{\"offerId\":\"" + offerId + "\",\"quantity\":\"1\"}");
    }

    ExceptionView ticket(long variantId) {
        return exceptions.list(null, SupplyExceptionApi.COST_PAUSED, 100).stream()
                .filter(e -> e.refType().equals(SupplyExceptionApi.REF_VARIANT)
                        && e.refId().equals(String.valueOf(variantId)))
                .findFirst()
                .orElseThrow();
    }

    String offerStatus(long offerId) {
        return jdbc.sql("SELECT status FROM offer WHERE id = ?")
                .param(offerId)
                .query(String.class)
                .single();
    }

    String offShelfReason(long offerId) {
        return jdbc.sql("SELECT off_shelf_reason FROM offer WHERE id = ?")
                .param(offerId)
                .query(String.class)
                .optional()
                .orElse(null);
    }

    boolean publishIntent(long offerId) {
        return jdbc.sql("SELECT publish_intent FROM offer WHERE id = ?")
                .param(offerId)
                .query(Boolean.class)
                .single();
    }

    String holdReason(long variantId) {
        return jdbc.sql("SELECT hold_reason FROM supply_sku_binding WHERE source_variant_id = ? ORDER BY id LIMIT 1")
                .param(variantId)
                .query(String.class)
                .optional()
                .orElse(null);
    }

    BigDecimal stock(long offerId, long warehouseId, String col) {
        return jdbc.sql("SELECT " + col + " FROM stock WHERE offer_id = ? AND warehouse_id = ?")
                .params(offerId, warehouseId)
                .query(BigDecimal.class)
                .single();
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

    // ---------------------------------------------------------------- 工具：后台

    void adminLogin(Browser b) throws Exception {
        JsonNode first = json.readTree(b.post(
                        "/api/admin/v1/auth/login",
                        "{\"email\":\"admin@example.test\",\"password\":\"Test-Admin-Password-1\"}")
                .body());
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

    /** 一个浏览器：独立 Cookie 存储，自动带 XSRF 请求头。 */
    class Browser {
        final CookieManager cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        final HttpClient client = HttpClient.newBuilder()
                .cookieHandler(cookies)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();

        HttpResponse<String> post(String path, String body) throws Exception {
            return send("POST", path, body, true);
        }

        HttpResponse<String> send(String method, String path, String body, boolean withCsrf) throws Exception {
            if (cookie("XSRF-TOKEN") == null) {
                client.send(
                        HttpRequest.newBuilder(uri("/api/buyer/v1/auth/providers"))
                                .GET()
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
                client.send(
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
            return client.send(b.build(), HttpResponse.BodyHandlers.ofString());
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
