package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.config.application.DbFeatureFlags;
import com.yuanyuan.supply.api.PurchaseOrderApi;
import com.yuanyuan.supply.api.ShipToDto;
import com.yuanyuan.supply.application.PurchaseOrderSubmitter;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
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
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 人工供应商的后台接口（平台 SPI 计划 S4，变更 platform-spi #358）：经 HTTP 用管理员会话建虚拟仓、供应商、连接、货源、绑定，录库存；
 * 人工采购单的列表、明文收件信息（审计）、承运商字典、接单（Idempotency-Key 重放）、录运单（承运商须在字典里）、签收、拒单。
 * 履约交接（S6）还没有：采购单直接用 {@code PurchaseOrderApi.createForDelivery} 建。
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.flyway.enabled=true", "management.server.port=0"})
@ActiveProfiles({"web", "test"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class ManualSupplyAdminHttpIntegrationTest {

    static final String SUPPLY = "/api/admin/v1/supply";
    static final String MANUAL = SUPPLY + "/manual";

    @TestConfiguration(proxyBeanMethods = false)
    static class Infra {
        @Bean
        @ServiceConnection
        MySQLContainer mysql() {
            return SharedMySql.database();
        }

        @Bean
        @ServiceConnection(name = "redis")
        GenericContainer<?> redis() {
            return new GenericContainer<>("redis:7.4-alpine")
                    .withCommand("redis-server", "--notify-keyspace-events", "Egx")
                    .withExposedPorts(6379);
        }
    }

    @LocalServerPort
    int port;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    DbFeatureFlags flags;

    @Autowired
    PurchaseOrderApi purchaseOrders;

    @Autowired
    PurchaseOrderSubmitter submitter;

    final JsonMapper json = JsonMapper.builder().build();
    final String tag = UUID.randomUUID().toString().substring(0, 6).toUpperCase();
    Browser admin;
    String warehouse;
    String supplier;
    String offer;
    String extVariant;

    @BeforeAll
    void setUp() throws Exception {
        for (String f :
                List.of("supply.enabled", "supply.po.submit", "supply.manual", "inventory.supplier-warehouse")) {
            jdbc.sql("UPDATE feature_flag SET enabled = 1 WHERE flag_key = ?")
                    .param(f)
                    .update();
        }
        flags.invalidate();
        admin = new Browser();
        JsonNode first = body(admin.send(
                "POST",
                "/api/admin/v1/auth/login",
                "{\"email\":\"admin@example.test\",\"password\":\"Test-Admin-Password-1\"}",
                null));
        HttpResponse<String> enrolled = admin.send(
                "POST",
                "/api/admin/v1/auth/mfa/enroll",
                "{\"enrollToken\":\"" + first.get("enrollToken").asString() + "\",\"totp\":\""
                        + AccountFlowIntegrationTest.totp(
                                first.get("totpSecret").asString(), 0) + "\"}",
                null);
        assertThat(enrolled.statusCode()).as(enrolled.body()).isEqualTo(200);
    }

    @Test
    @Order(1)
    void adminSetsUpAManualSupplierOverHttp() throws Exception {
        warehouse = ok(
                        "POST",
                        "/api/admin/v1/inventory/warehouses",
                        Map.of(
                                "code", "MH" + tag,
                                "name", "Manual HTTP " + tag,
                                "type", "SUPPLIER",
                                "operatorType", "PLATFORM",
                                "line1", "1 Supplier Way",
                                "city", "Ontario",
                                "state", "CA",
                                "postalCode", "91761",
                                "timezone", "America/Los_Angeles",
                                "cutoffTime", "14:00"))
                .get("warehouseId")
                .asString();
        JsonNode s = ok(
                "POST",
                SUPPLY + "/suppliers",
                Map.of(
                        "code",
                        "MH" + tag,
                        "name",
                        "Manual HTTP supplier",
                        "providerCode",
                        "manual",
                        "fulfillmentModes",
                        List.of("DROPSHIP_TO_CONSUMER"),
                        "paymentMode",
                        "OFFLINE",
                        "defaultShipFrom",
                        "US",
                        "warehouseId",
                        warehouse,
                        "slaDays",
                        2));
        supplier = s.get("supplierId").asString();
        assertThat(s.get("providerCode").asString()).isEqualTo("manual");
        assertThat(ok("GET", SUPPLY + "/suppliers", null).toString()).contains("MH" + tag);

        JsonNode c =
                ok("POST", SUPPLY + "/suppliers/" + supplier + "/connections", Map.of("connectionId", "manual-main"));
        assertThat(c.get("providerCode").asString()).isEqualTo("manual");
        assertThat(ok("GET", SUPPLY + "/suppliers/" + supplier + "/connections", null)
                        .get(0)
                        .get("connectionId")
                        .asString())
                .isEqualTo("manual-main");

        extVariant = "MHV-" + tag;
        JsonNode sp = ok(
                "POST",
                SUPPLY + "/source-products",
                Map.of(
                        "supplierId",
                        supplier,
                        "extProductId",
                        "MHP-" + tag,
                        "title",
                        "Manual HTTP product",
                        "variants",
                        List.of(Map.of("extVariantId", extVariant, "cost", "6.00"))));
        String variant = sp.get("variants").get(0).get("sourceVariantId").asString();
        assertThat(ok("GET", SUPPLY + "/source-products?supplierId=" + supplier, null)
                        .toString())
                .contains("MHP-" + tag);

        offer = String.valueOf(System.nanoTime() % 1_000_000_000L);
        JsonNode b = ok(
                "POST",
                SUPPLY + "/bindings",
                Map.of(
                        "offerId",
                        offer,
                        "productId",
                        String.valueOf(Long.parseLong(offer) + 7),
                        "supplierId",
                        supplier,
                        "sourceVariantId",
                        variant,
                        "packQty",
                        1,
                        "priority",
                        1,
                        "warehouseId",
                        warehouse,
                        "stockCap",
                        "100"));
        assertThat(b.get("warehouseId").asString()).isEqualTo(warehouse);
        assertThat(ok("GET", SUPPLY + "/bindings?offerId=" + offer, null).size())
                .isEqualTo(1);

        JsonNode st = ok(
                "POST", MANUAL + "/stock", Map.of("supplierId", supplier, "extVariantId", extVariant, "available", 20));
        assertThat(st.get("syncedBindings").asInt()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT available FROM stock WHERE offer_id = ? AND warehouse_id = ?")
                        .params(Long.parseLong(offer), Long.parseLong(warehouse))
                        .query(java.math.BigDecimal.class)
                        .single())
                .isEqualByComparingTo("15");
        assertThat(admin.send("POST", SUPPLY + "/bindings", "{\"offerId\":\"x\"}", null)
                        .statusCode())
                .isEqualTo(400);
    }

    @Test
    @Order(2)
    void operatorWorksTheManualPurchaseOrderOverHttp() throws Exception {
        String poNo = createPo();
        JsonNode waiting = ok("GET", MANUAL + "/purchase-orders?tab=AWAITING_ACCEPT", null);
        assertThat(waiting.toString()).contains(poNo).doesNotContain("Jane Roe");
        assertThat(ok("GET", MANUAL + "/purchase-orders/" + poNo, null)
                        .get("stage")
                        .asString())
                .isEqualTo("WAITING_OPERATOR");
        assertThat(admin.get(MANUAL + "/purchase-orders?tab=NOPE").statusCode()).isEqualTo(400);

        assertThat(ok("GET", MANUAL + "/purchase-orders/" + poNo + "/ship-to", null)
                        .get("name")
                        .asString())
                .isEqualTo("Jane Roe");
        assertThat(audits("supply:manual:view-ship-to", poNo)).isEqualTo(1);

        String key = UUID.randomUUID().toString();
        String accept =
                "{\"extOrderId\":\"SUP-" + tag + "\",\"actualTotal\":{\"amount\":\"5.40\",\"currency\":\"USD\"}}";
        JsonNode accepted = body(admin.send("POST", MANUAL + "/purchase-orders/" + poNo + "/accept", accept, key));
        assertThat(accepted.get("status").asString()).isEqualTo("ACCEPTED");
        assertThat(accepted.get("actualTotal").get("amount").asString()).isEqualTo("5.40");
        // 同一 Idempotency-Key 重放：同一响应，不重复审计
        HttpResponse<String> replay = admin.send("POST", MANUAL + "/purchase-orders/" + poNo + "/accept", accept, key);
        assertThat(replay.statusCode()).isEqualTo(200);
        assertThat(audits("supply:manual:accept", poNo)).isEqualTo(1);
        assertThat(admin.send(
                                "POST",
                                MANUAL + "/purchase-orders/" + poNo + "/accept",
                                "{\"actualTotal\":{\"amount\":\"1.234\"}}",
                                null)
                        .statusCode())
                .isEqualTo(400);

        JsonNode carriers = ok("GET", MANUAL + "/carriers", null);
        assertThat(carriers.size()).isPositive();
        String carrier = carriers.get(0).get("carrierCode").asString();
        assertThat(admin.send(
                                "POST",
                                MANUAL + "/purchase-orders/" + poNo + "/ship",
                                "{\"carrierCode\":\"NOT-A-CARRIER\",\"trackingNo\":\"TRK" + tag + "\"}",
                                null)
                        .statusCode())
                .isEqualTo(400);
        JsonNode shipped = ok(
                "POST",
                MANUAL + "/purchase-orders/" + poNo + "/ship",
                Map.of(
                        "carrierCode",
                        carrier,
                        "carrierName",
                        "supplier courier",
                        "trackingNo",
                        "TRK" + tag,
                        "lines",
                        List.of(Map.of("itemId", "1", "quantity", 1))));
        assertThat(shipped.get("status").asString()).isEqualTo("SHIPPED");
        assertThat(shipped.get("shipments").get(0).get("carrierCode").asString())
                .isEqualTo(carrier);
        assertThat(ok("GET", MANUAL + "/purchase-orders?tab=SHIPPED", null).toString())
                .contains(poNo);

        assertThat(ok("POST", MANUAL + "/purchase-orders/" + poNo + "/delivered", null)
                        .get("status")
                        .asString())
                .isEqualTo("DELIVERED");
        assertThat(audits("supply:manual:ship", poNo)).isEqualTo(1);
        assertThat(audits("supply:manual:delivered", poNo)).isEqualTo(1);

        String other = createPo();
        JsonNode rejected = ok("POST", MANUAL + "/purchase-orders/" + other + "/reject", Map.of("reasonCode", "OTHER"));
        assertThat(rejected.get("status").asString()).isEqualTo("REJECTED");
        assertThat(admin.get(MANUAL + "/purchase-orders/NOPE-" + tag).statusCode())
                .isEqualTo(404);
    }

    // ---------------------------------------------------------------- 工具

    String createPo() {
        PurchaseOrderApi.PurchaseOrderView po =
                purchaseOrders.createForDelivery(new PurchaseOrderApi.CreatePurchaseOrderCommand(
                        "DLH" + System.nanoTime(),
                        "FOH" + System.nanoTime(),
                        "SOH" + System.nanoTime(),
                        1L,
                        Long.parseLong(warehouse),
                        List.of(new PurchaseOrderApi.Line(1, Long.parseLong(offer), 1)),
                        new ShipToDto(
                                "Jane Roe",
                                "555-0100",
                                "jane@example.test",
                                "1 Main St",
                                "",
                                "Ontario",
                                "CA",
                                "91761",
                                "US"),
                        1,
                        Instant.now().plus(Duration.ofDays(3)),
                        "dropship.self.vsmall.2c"));
        long id = jdbc.sql("SELECT id FROM supply_purchase_order WHERE po_no = ?")
                .param(po.poNo())
                .query(Long.class)
                .single();
        submitter.process(id);
        return po.poNo();
    }

    long audits(String action, String target) {
        return jdbc.sql("SELECT COUNT(*) FROM operation_log WHERE action = ? AND target_id = ?")
                .params(action, target)
                .query(Long.class)
                .single();
    }

    JsonNode ok(String method, String path, Object payload) throws Exception {
        HttpResponse<String> r =
                admin.send(method, path, payload == null ? null : json.writeValueAsString(payload), null);
        assertThat(r.statusCode()).as(method + " " + path + " → " + r.body()).isBetween(200, 299);
        return r.body().isEmpty() ? null : json.readTree(r.body());
    }

    JsonNode body(HttpResponse<String> r) {
        assertThat(r.statusCode()).as(r.body()).isBetween(200, 299);
        return json.readTree(r.body());
    }

    /** 管理员浏览器：独立 Cookie，写请求带 XSRF 头。 */
    class Browser {
        final CookieManager cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        final HttpClient http = HttpClient.newBuilder()
                .cookieHandler(cookies)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();

        HttpResponse<String> get(String path) throws Exception {
            return send("GET", path, null, null);
        }

        HttpResponse<String> send(String method, String path, String body, String idempotencyKey) throws Exception {
            if (cookie("XSRF-TOKEN") == null) {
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
            if (!"GET".equals(method) && cookie("XSRF-TOKEN") != null) {
                b.header("X-XSRF-TOKEN", cookie("XSRF-TOKEN"));
            }
            if (idempotencyKey != null) {
                b.header("Idempotency-Key", idempotencyKey);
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
