package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 切片 2 全链路（不用任何替身）：商品、价格、库存三个子域的真实实现经事件与 api 串起来。
 * 建类目与产品 → 建 offer（publish_intent）→ 库存监听 OfferChanged 建 0 库存行 → 前置条件原因 → 内容审核 → 设价（PriceChanged）
 * → 入库确认（StockChanged）→ 自动上架 → 类目护栏按产品类目生效 → 库存列表按商品标题搜索并补充 sellerSku / 标题。
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.flyway.enabled=true", "management.server.port=0"})
@ActiveProfiles({"web", "test"})
class ProductChainIntegrationTest {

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
            return new GenericContainer<>("redis:7.4-alpine").withExposedPorts(6379);
        }
    }

    @LocalServerPort
    int port;

    final JsonMapper json = JsonMapper.builder().build();
    final CookieManager cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
    final HttpClient http = HttpClient.newBuilder().cookieHandler(cookies).build();

    @Test
    void offerGoesOnShelfThroughRealPriceAndStock() throws Exception {
        login();

        // ---------- 类目、模板、品牌、款与产品 ----------
        String btu = ok(
                        "POST",
                        "/api/admin/v1/catalog/attributes",
                        Map.of(
                                "code", "cooling_btu",
                                "name", "Cooling capacity",
                                "type", "KEY",
                                "inputType", "NUMBER",
                                "unit", "BTU"))
                .get("id")
                .asString();
        String root = ok("POST", "/api/admin/v1/catalog/categories", Map.of("name", "Appliances"))
                .get("id")
                .asString();
        String leaf = ok(
                        "POST",
                        "/api/admin/v1/catalog/categories",
                        Map.of("parentId", root, "name", "Window Air Conditioners", "taxCode", "txcd_99999999"))
                .get("id")
                .asString();
        ok(
                "PUT",
                "/api/admin/v1/catalog/categories/" + leaf + "/template",
                Map.of("items", List.of(Map.of("attributeId", btu, "required", true, "searchable", true, "sort", 1))));
        String brand = ok("POST", "/api/admin/v1/catalog/brands", Map.of("name", "Chainco"))
                .get("id")
                .asString();
        String family = ok(
                        "POST",
                        "/api/admin/v1/product-library/families",
                        Map.of(
                                "categoryId",
                                leaf,
                                "brandId",
                                brand,
                                "name",
                                "Chain Breeze",
                                "variantAttrIds",
                                List.of()))
                .get("id")
                .asString();
        Map<String, Object> product = new HashMap<>();
        product.put("requestId", "chain-product-1");
        product.put("familyId", family);
        product.put("type", "GOODS");
        product.put("modelNumber", "CHN-6000");
        product.put("title", "Chainco Chain Breeze 6000 BTU Window AC");
        product.put("variantAttrs", List.of());
        product.put("attrs", List.of(Map.of("attrId", btu, "number", 6000)));
        product.put("weightLb", 40);
        product.put("mainImage", "http://localhost:9100/shop-media/product/chain.jpg");
        String productId = ok("POST", "/api/admin/v1/product-library/products", product)
                .get("productId")
                .asString();

        // ---------- offer（publish_intent）→ 库存监听 OfferChanged 建 0 库存行 ----------
        Map<String, Object> offer = new HashMap<>();
        offer.put("sellerSku", "CHN-6000-NEW");
        offer.put("productId", productId);
        offer.put("fulfillmentType", "PHYSICAL");
        offer.put(
                "returnPolicy",
                Map.of(
                        "returnable",
                        true,
                        "returnDays",
                        30,
                        "buyerPaysReturnShipping",
                        false,
                        "policyVersion",
                        "2026-11"));
        offer.put("publishIntent", true);
        String offerId =
                ok("POST", "/api/admin/v1/offers", offer).get("offerId").asString();
        await().atMost(Duration.ofSeconds(15))
                .untilAsserted(() -> assertThat(stockRow(offerId)).isNotNull());
        JsonNode row = stockRow(offerId);
        assertThat(row.get("available").asString()).isEqualTo("0");
        // 库存列表的商品信息由 web-admin 从商品模块补充
        assertThat(row.get("sellerSku").asString()).isEqualTo("CHN-6000-NEW");
        assertThat(row.get("title").asString()).isEqualTo("Chainco Chain Breeze 6000 BTU Window AC");
        assertThat(blockers(offerId))
                .containsExactlyInAnyOrder("CONTENT_NOT_APPROVED", "NO_EFFECTIVE_PRICE", "OUT_OF_STOCK");

        // ---------- 内容审核 + 真实设价：仍缺库存，不上架 ----------
        ok("POST", "/api/admin/v1/product-reviews/offers/" + offerId + "/content-review", Map.of("approve", true));
        JsonNode priced = ok("POST", "/api/admin/v1/prices/changes", change(offerId, "199.00"));
        assertThat(priced.get("items").get(0).get("status").asString()).isEqualTo("APPLIED");
        await().atMost(Duration.ofSeconds(15))
                .untilAsserted(() -> assertThat(blockers(offerId)).containsExactly("OUT_OF_STOCK"));
        assertThat(status(offerId)).isEqualTo("DRAFT");

        // ---------- 入库确认 → StockChanged(inStock) → publish_intent 自动上架 ----------
        String no = ok(
                        "POST",
                        "/api/admin/v1/inventory/adjustments",
                        Map.of(
                                "requestId", UUID.randomUUID().toString(),
                                "warehouseId", row.get("warehouseId").asString(),
                                "type", "INBOUND",
                                "supplierName", "Chain Supplier",
                                "lines", List.of(Map.of("offerId", offerId, "quantity", "5", "unitCost", "120.00"))))
                .get("adjustmentNo")
                .asString();
        ok("POST", "/api/admin/v1/inventory/adjustments/" + no + "/confirm", null);
        await().atMost(Duration.ofSeconds(15))
                .untilAsserted(() -> assertThat(status(offerId)).isEqualTo("ON_SHELF"));
        assertThat(blockers(offerId)).isEmpty();

        // ---------- 类目护栏：按 offer 所绑定产品的类目就近匹配 ----------
        ok(
                "PUT",
                "/api/admin/v1/prices/guardrails",
                Map.of("scope", "CATEGORY", "scopeId", leaf, "maxRisePct", 10, "requireApproval", true));
        JsonNode guarded = ok("POST", "/api/admin/v1/prices/changes", change(offerId, "260.00"));
        assertThat(guarded.get("items").get(0).get("status").asString()).isEqualTo("PENDING_APPROVAL");

        // ---------- 库存列表：按商品标题搜索（商品模块解析为 offerId） ----------
        JsonNode byTitle = ok("GET", "/api/admin/v1/inventory/stocks?keyword=Chain%20Breeze", null);
        assertThat(byTitle.get("total").asLong()).isEqualTo(1);
        assertThat(byTitle.get("items").get(0).get("available").asString()).isEqualTo("5");
        assertThat(ok("GET", "/api/admin/v1/inventory/stocks?keyword=no-such-title", null)
                        .get("total")
                        .asLong())
                .isZero();
    }

    // ---------------------------------------------------------------- helpers

    static Map<String, Object> change(String offerId, String amount) {
        return Map.of(
                "requestId",
                UUID.randomUUID().toString(),
                "reason",
                "chain",
                "items",
                List.of(Map.of(
                        "offerId", offerId, "type", "REGULAR", "amount", Map.of("amount", amount, "currency", "USD"))));
    }

    JsonNode stockRow(String offerId) throws Exception {
        for (JsonNode r : ok("GET", "/api/admin/v1/inventory/stocks?keyword=" + offerId, null)
                .get("items")) {
            if (r.get("offerId").asString().equals(offerId)) {
                return r;
            }
        }
        return null;
    }

    List<String> blockers(String offerId) throws Exception {
        List<String> codes = new ArrayList<>();
        ok("GET", "/api/admin/v1/offers/" + offerId, null)
                .get("blockers")
                .forEach(b -> codes.add(b.get("code").asString()));
        return codes;
    }

    String status(String offerId) throws Exception {
        return ok("GET", "/api/admin/v1/offers/" + offerId, null).get("status").asString();
    }

    void login() throws Exception {
        JsonNode first = ok(
                "POST",
                "/api/admin/v1/auth/login",
                Map.of("email", "admin@example.test", "password", "Test-Admin-Password-1"));
        ok(
                "POST",
                "/api/admin/v1/auth/mfa/enroll",
                Map.of(
                        "enrollToken",
                        first.get("enrollToken").asString(),
                        "totp",
                        AccountFlowIntegrationTest.totp(first.get("totpSecret").asString(), 0)));
    }

    JsonNode ok(String method, String path, Object body) throws Exception {
        if (xsrf() == null) {
            http.send(
                    HttpRequest.newBuilder(uri("/api/admin/v1/session")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
        }
        HttpRequest.Builder b = HttpRequest.newBuilder(uri(path))
                .header("Content-Type", "application/json")
                .method(
                        method,
                        body == null
                                ? HttpRequest.BodyPublishers.noBody()
                                : HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
        if (!"GET".equals(method)) {
            b.header("X-XSRF-TOKEN", xsrf());
        }
        HttpResponse<String> r = http.send(b.build(), HttpResponse.BodyHandlers.ofString());
        assertThat(r.statusCode()).as(method + " " + path + " → " + r.body()).isBetween(200, 299);
        return r.body().isEmpty() ? null : json.readTree(r.body());
    }

    String xsrf() {
        return cookies.getCookieStore().getCookies().stream()
                .filter(c -> c.getName().equals("XSRF-TOKEN"))
                .map(java.net.HttpCookie::getValue)
                .findFirst()
                .orElse(null);
    }

    URI uri(String path) {
        return URI.create("http://localhost:" + port + path);
    }
}
