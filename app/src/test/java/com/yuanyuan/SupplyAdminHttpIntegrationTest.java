package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.AftersaleFlowIntegrationTest.AdminClient;
import com.yuanyuan.config.application.DbFeatureFlags;
import com.yuanyuan.supply.api.PurchaseOrderApi;
import com.yuanyuan.supply.api.ShipToDto;
import com.yuanyuan.supply.application.PurchaseOrderSubmitter;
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
 * 供应链管理后台（平台 SPI 计划 S8，变更 platform-spi #390–#396）经 HTTP：管理员一键建供应商与虚拟仓、修改与启停、可用连接下拉、连接修改、货源登记与
 * 自动校验与审核、绑定列表与停用、承运商映射（编码须在字典里）、采购单看板与详情（收件人掩码、状态流水）、异常工单列表、连接健康（调用统计来自接入包）。
 * 权限：财务（预置角色 5，只有 supply:read）能看、改任何东西 403；客服（预置角色 4，无供应链权限）连列表也 403。
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.flyway.enabled=true", "management.server.port=0"})
@ActiveProfiles({"web", "test"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class SupplyAdminHttpIntegrationTest {

    static final String SUPPLY = "/api/admin/v1/supply";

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
    AdminClient admin;
    AdminClient finance;
    AdminClient cs;
    String supplier;
    String warehouse;
    String sourceProduct;
    String variant;
    String offer;
    String binding;
    String poNo;

    @BeforeAll
    void setUp() throws Exception {
        for (String f :
                List.of("supply.enabled", "supply.po.submit", "supply.manual", "inventory.supplier-warehouse")) {
            jdbc.sql("UPDATE feature_flag SET enabled = 1 WHERE flag_key = ?")
                    .param(f)
                    .update();
        }
        flags.invalidate();
        admin = AdminClient.login(port, "admin@example.test", "Test-Admin-Password-1");
        finance = staff("finance", "5");
        cs = staff("cs", "4");
    }

    @Test
    @Order(1)
    void adminCreatesASupplierWithItsVirtualWarehouseAndMaintainsIt() throws Exception {
        JsonNode s = admin.ok(
                "POST",
                SUPPLY + "/suppliers",
                write(Map.of(
                        "code",
                        "S8" + tag,
                        "name",
                        "S8 supplier " + tag,
                        "providerCode",
                        "manual",
                        "fulfillmentModes",
                        List.of("DROPSHIP_TO_CONSUMER"),
                        "paymentMode",
                        "OFFLINE",
                        "defaultShipFrom",
                        "US",
                        "slaDays",
                        2,
                        "virtualWarehouse",
                        Map.of("line1", "1 Supplier Way", "city", "Ontario", "state", "CA", "postalCode", "91761"))));
        supplier = s.get("supplierId").asString();
        warehouse = s.get("warehouseId").asString();
        assertThat(jdbc.sql("SELECT type FROM warehouse WHERE id = ?")
                        .param(Long.parseLong(warehouse))
                        .query(String.class)
                        .single())
                .isEqualTo("SUPPLIER");
        assertThat(admin.ok("GET", SUPPLY + "/supplier-warehouses", null).toString())
                .contains("SUP-S8" + tag);

        JsonNode updated = admin.ok(
                "PUT",
                SUPPLY + "/suppliers/" + supplier,
                write(Map.of(
                        "name",
                        "S8 supplier renamed",
                        "fulfillmentModes",
                        List.of("DROPSHIP_TO_CONSUMER"),
                        "paymentMode",
                        "OFFLINE",
                        "defaultShipFrom",
                        "US",
                        "warehouseId",
                        warehouse,
                        "slaDays",
                        3,
                        "version",
                        s.get("version").asInt())));
        assertThat(updated.get("name").asString()).isEqualTo("S8 supplier renamed");
        // 旧版本号再改：并发冲突
        assertThat(admin.send(
                                "PUT",
                                SUPPLY + "/suppliers/" + supplier,
                                write(Map.of(
                                        "name",
                                        "stale",
                                        "fulfillmentModes",
                                        List.of("DROPSHIP_TO_CONSUMER"),
                                        "paymentMode",
                                        "OFFLINE",
                                        "warehouseId",
                                        warehouse,
                                        "slaDays",
                                        3,
                                        "version",
                                        s.get("version").asInt())))
                        .statusCode())
                .isEqualTo(409);
        assertThat(admin.ok("POST", SUPPLY + "/suppliers/" + supplier + "/status", "{\"status\":\"SUSPENDED\"}")
                        .get("status")
                        .asString())
                .isEqualTo("SUSPENDED");
        admin.ok("POST", SUPPLY + "/suppliers/" + supplier + "/status", "{\"status\":\"ACTIVE\"}");
        assertThat(audits("supply:supplier:status", supplier)).isEqualTo(2);

        // 连接：下拉只列部署配置里属于 manual、尚未被占用的连接
        assertThat(admin.ok("GET", SUPPLY + "/suppliers/" + supplier + "/available-connections", null)
                        .toString())
                .contains("manual-main");
        JsonNode c = admin.ok(
                "POST",
                SUPPLY + "/suppliers/" + supplier + "/connections",
                "{\"connectionId\":\"manual-main\",\"credentialRef\":\"shop/supply/manual\"}");
        assertThat(admin.ok("GET", SUPPLY + "/suppliers/" + supplier + "/available-connections", null)
                        .toString())
                .doesNotContain("manual-main");
        JsonNode cu = admin.ok(
                "PUT",
                SUPPLY + "/suppliers/" + supplier + "/connections/"
                        + c.get("id").asString(),
                write(Map.of(
                        "credentialRef",
                        "shop/supply/manual-2",
                        "qpsLimit",
                        2,
                        "version",
                        c.get("version").asInt())));
        assertThat(cu.get("credentialRef").asString()).isEqualTo("shop/supply/manual-2");
        assertThat(cu.get("qpsLimit").asInt()).isEqualTo(2);
        // 引用名不是密钥：带空格或超长的拒绝
        assertThat(admin.send(
                                "PUT",
                                SUPPLY + "/suppliers/" + supplier + "/connections/"
                                        + c.get("id").asString(),
                                write(Map.of(
                                        "credentialRef",
                                        "sk_live abc",
                                        "version",
                                        cu.get("version").asInt())))
                        .statusCode())
                .isEqualTo(400);
    }

    @Test
    @Order(2)
    void adminCuratesASourceBindsItAndMapsCarriers() throws Exception {
        JsonNode sp = admin.ok(
                "POST",
                SUPPLY + "/source-products",
                write(Map.of(
                        "supplierId",
                        supplier,
                        "extProductId",
                        "S8P-" + tag,
                        "title",
                        "S8 mug",
                        "variants",
                        List.of(Map.of("extVariantId", "S8V-" + tag, "cost", "6.00")))));
        sourceProduct = sp.get("sourceProductId").asString();
        variant = sp.get("variants").get(0).get("sourceVariantId").asString();
        assertThat(sp.get("curationStatus").asString()).isEqualTo("CANDIDATE");

        JsonNode checks = admin.ok("GET", SUPPLY + "/catalog/" + sourceProduct + "/checks", null);
        assertThat(checks.get("overall").asString()).isEqualTo("FAIL");
        assertThat(checks.toString()).contains("WEIGHT_DIMENSIONS").contains("no stock reported yet");
        assertThat(admin.ok("GET", SUPPLY + "/source-products?curationStatus=CANDIDATE", null)
                        .toString())
                .contains("S8P-" + tag);
        assertThat(admin.send("POST", SUPPLY + "/catalog/" + sourceProduct + "/reject", "{\"note\":\"\"}")
                        .statusCode())
                .isEqualTo(400);
        assertThat(admin.ok("POST", SUPPLY + "/catalog/" + sourceProduct + "/approve", null)
                        .get("curationStatus")
                        .asString())
                .isEqualTo("APPROVED");
        // 人工供应商没有目录端口
        assertThat(admin.send("GET", SUPPLY + "/catalog/search?supplierId=" + supplier + "&keyword=mug", null)
                        .statusCode())
                .isEqualTo(422);

        offer = String.valueOf(System.nanoTime() % 1_000_000_000L);
        JsonNode b = admin.ok(
                "POST",
                SUPPLY + "/bindings",
                write(Map.of(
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
                        "100")));
        binding = b.get("bindingId").asString();
        assertThat(admin.ok("GET", SUPPLY + "/bindings?supplierId=" + supplier, null)
                        .toString())
                .contains(binding);
        admin.ok(
                "POST",
                "/api/admin/v1/supply/manual/stock",
                write(Map.of("supplierId", supplier, "extVariantId", "S8V-" + tag, "available", 40)));

        JsonNode carriers = admin.ok("GET", SUPPLY + "/carrier-mappings/carriers", null);
        String code = carriers.get(0).get("carrierCode").asString();
        assertThat(admin.send(
                                "POST",
                                SUPPLY + "/carrier-mappings",
                                write(Map.of(
                                        "supplierId",
                                        supplier,
                                        "extCarrierName",
                                        "Yun Express",
                                        "carrierCode",
                                        "NOPE",
                                        "active",
                                        true)))
                        .statusCode())
                .isEqualTo(400);
        JsonNode m = admin.ok(
                "POST",
                SUPPLY + "/carrier-mappings",
                write(Map.of(
                        "supplierId",
                        supplier,
                        "extCarrierName",
                        " Yun Express ",
                        "carrierCode",
                        code,
                        "active",
                        true)));
        assertThat(m.get("extCarrierName").asString()).isEqualTo("yun express");
        assertThat(admin.ok("GET", SUPPLY + "/carrier-mappings?supplierId=" + supplier, null)
                        .size())
                .isEqualTo(1);
    }

    @Test
    @Order(3)
    void boardListsPurchaseOrdersWithMaskedRecipientsAndTheirTrail() throws Exception {
        poNo = createPo();
        JsonNode board = admin.ok("GET", SUPPLY + "/purchase-orders/board", null);
        assertThat(board.get("counts").size()).isEqualTo(8);
        assertThat(board.get("counts").get("SUBMITTING").asLong()).isGreaterThanOrEqualTo(1);

        JsonNode list = admin.ok("GET", SUPPLY + "/purchase-orders?status=SUBMITTING&supplierId=" + supplier, null);
        assertThat(list.toString()).contains(poNo).doesNotContain("Jane Roe").doesNotContain("1 Main St");
        assertThat(list.get(0).get("shipToMasked").asString()).contains("CA 917**");
        assertThat(list.get(0).get("stage").asString()).isEqualTo("WAITING_OPERATOR");
        assertThat(admin.send("GET", SUPPLY + "/purchase-orders?status=NOPE", null)
                        .statusCode())
                .isEqualTo(400);

        JsonNode detail = admin.ok("GET", SUPPLY + "/purchase-orders/" + poNo, null);
        assertThat(detail.toString()).doesNotContain("Jane Roe").doesNotContain("adapterState");
        assertThat(detail.get("calls").get(0).get("operation").asString()).isEqualTo("SUBMIT");
        assertThat(detail.get("lines").get(0).get("extVariantId").asString()).isEqualTo("S8V-" + tag);
        assertThat(admin.send("GET", SUPPLY + "/purchase-orders/NOPE-" + tag, null)
                        .statusCode())
                .isEqualTo(404);

        assertThat(admin.ok("GET", SUPPLY + "/exceptions?status=OPEN", null).isArray())
                .isTrue();
        JsonNode health = admin.ok("GET", SUPPLY + "/health", null);
        JsonNode conn = null;
        for (JsonNode h : health.get("connections")) {
            if (h.get("supplierId").asString().equals(supplier)) {
                conn = h;
            }
        }
        assertThat(conn).isNotNull();
        assertThat(conn.get("callStats").get("packageCode").asString()).isEqualTo("supply-manual");
        assertThat(conn.get("callStats").get("calls").asLong()).isGreaterThanOrEqualTo(1);
    }

    @Test
    @Order(4)
    void financeCanOnlyReadAndCustomerServiceCannotSeeSupply() throws Exception {
        assertThat(finance.ok("GET", SUPPLY + "/suppliers", null).toString()).contains("S8" + tag);
        assertThat(finance.ok("GET", SUPPLY + "/purchase-orders/" + poNo, null).toString())
                .doesNotContain("Jane Roe");
        assertThat(finance.ok("GET", SUPPLY + "/health", null).has("connections"))
                .isTrue();
        for (String[] w : List.of(
                new String[] {"POST", SUPPLY + "/suppliers/" + supplier + "/status", "{\"status\":\"SUSPENDED\"}"},
                new String[] {"POST", SUPPLY + "/catalog/" + sourceProduct + "/reject", "{\"note\":\"x\"}"},
                new String[] {"POST", SUPPLY + "/bindings/" + binding + "/unbind?offerId=" + offer, null},
                new String[] {"POST", SUPPLY + "/carrier-mappings", "{\"supplierId\":\"" + supplier + "\"}"},
                new String[] {"POST", SUPPLY + "/exceptions/1/claim", "{\"version\":0}"},
                new String[] {"POST", "/api/admin/v1/supply/manual/purchase-orders/" + poNo + "/accept", "{}"},
                new String[] {"GET", "/api/admin/v1/supply/manual/purchase-orders/" + poNo + "/ship-to", null})) {
            assertThat(finance.send(w[0], w[1], w[2]).statusCode())
                    .as(w[0] + " " + w[1])
                    .isEqualTo(403);
        }
        assertThat(cs.send("GET", SUPPLY + "/suppliers", null).statusCode()).isEqualTo(403);
        assertThat(cs.send("GET", SUPPLY + "/purchase-orders/board", null).statusCode())
                .isEqualTo(403);
        assertThat(cs.send("GET", SUPPLY + "/health", null).statusCode()).isEqualTo(403);

        // 管理员停用绑定：只停用不删除
        JsonNode unbound = admin.ok("POST", SUPPLY + "/bindings/" + binding + "/unbind?offerId=" + offer, null);
        assertThat(unbound.get("active").asBoolean()).isFalse();
        assertThat(audits("supply:binding:unbind", binding)).isEqualTo(1);
    }

    // ---------------------------------------------------------------- 工具

    AdminClient staff(String name, String roleId) throws Exception {
        String email = name + "." + UUID.randomUUID().toString().substring(0, 8) + "@example.test";
        JsonNode created = admin.ok(
                "POST",
                "/api/admin/v1/system/accounts",
                "{\"loginEmail\":\"" + email + "\",\"name\":\"" + name + "\",\"roleIds\":[\"" + roleId + "\"]}");
        return AdminClient.login(port, email, created.get("initialPassword").asString());
    }

    String createPo() {
        PurchaseOrderApi.PurchaseOrderView po =
                purchaseOrders.createForDelivery(new PurchaseOrderApi.CreatePurchaseOrderCommand(
                        "DLS" + System.nanoTime(),
                        "FOS" + System.nanoTime(),
                        "SOS" + System.nanoTime(),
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

    String write(Object payload) {
        return json.writeValueAsString(payload);
    }
}
