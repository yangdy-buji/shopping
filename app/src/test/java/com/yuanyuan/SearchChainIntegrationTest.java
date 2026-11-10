package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.yuanyuan.search.application.CategoryCache;
import com.yuanyuan.search.application.IndexRebuildService;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 切片 4 全链路（不用替身；MySQL + Redis + OpenSearch 容器）：商品、价格、库存、搜索的真实实现经事件与 api 串起来。
 * 管理后台建类目 / 属性模板 / 前台类目 / 产品 / offer → 内容审核、设价、入库 → 自动上架 → 事件驱动索引
 * → 买家搜索接口按关键词、前台类目、属性筛到；后台改价后价格更新；首次全量重建（部署引导）与后台触发的重建；下架后移除。
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.flyway.enabled=true", "management.server.port=0"})
@ActiveProfiles({"web", "test"})
class SearchChainIntegrationTest {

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
        static DynamicPropertyRegistrar opensearch() {
            return OpenSearchTestContainer.registrar();
        }
    }

    static final Duration WAIT = Duration.ofSeconds(30);

    @LocalServerPort
    int port;

    @Autowired
    IndexRebuildService rebuild;

    @Autowired
    CategoryCache categoryCache;

    @Autowired
    org.springframework.jdbc.core.JdbcTemplate jdbc;

    final JsonMapper json = JsonMapper.builder().build();
    final CookieManager cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
    final HttpClient http = HttpClient.newBuilder().cookieHandler(cookies).build();
    /** 买家匿名访问（不带员工 Cookie）。 */
    final HttpClient buyer = HttpClient.newHttpClient();

    @Test
    void onShelfOffersAreSearchableThroughRealEvents() throws Exception {
        login();

        // ---------- 属性、类目模板、品牌、前台类目 ----------
        String btu = ok(
                        "POST",
                        "/api/admin/v1/catalog/attributes",
                        Map.of(
                                "code", "search_btu",
                                "name", "Cooling capacity",
                                "type", "KEY",
                                "inputType", "NUMBER",
                                "unit", "BTU"))
                .get("id")
                .asString();
        String energy = ok(
                        "POST",
                        "/api/admin/v1/catalog/attributes",
                        Map.of(
                                "code", "search_energy",
                                "name", "Energy rating",
                                "type", "NORMAL",
                                "inputType", "SINGLE",
                                "values", List.of("Energy Star", "Standard")))
                .get("id")
                .asString();
        String energyStar = null;
        String standard = null;
        for (JsonNode a : ok("GET", "/api/admin/v1/catalog/attributes", null)) {
            if (a.get("attributeId").asString().equals(energy)) {
                energyStar = a.get("values").get(0).get("valueId").asString();
                standard = a.get("values").get(1).get("valueId").asString();
            }
        }
        String root = ok("POST", "/api/admin/v1/catalog/categories", Map.of("name", "Home Appliances"))
                .get("id")
                .asString();
        String acLeaf = ok(
                        "POST",
                        "/api/admin/v1/catalog/categories",
                        Map.of("parentId", root, "name", "Window AC", "taxCode", "txcd_99999999"))
                .get("id")
                .asString();
        String fanLeaf = ok(
                        "POST",
                        "/api/admin/v1/catalog/categories",
                        Map.of("parentId", root, "name", "Tower Fans", "taxCode", "txcd_99999999"))
                .get("id")
                .asString();
        ok(
                "PUT",
                "/api/admin/v1/catalog/categories/" + acLeaf + "/template",
                Map.of(
                        "items",
                        List.of(
                                Map.of("attributeId", btu, "required", true, "searchable", true, "sort", 1),
                                Map.of("attributeId", energy, "required", false, "searchable", true, "sort", 2))));
        String brand = ok("POST", "/api/admin/v1/catalog/brands", Map.of("name", "Polarix"))
                .get("id")
                .asString();
        String cooling = ok("POST", "/api/admin/v1/catalog/frontend-categories", Map.of("name", "Air Conditioners"))
                .get("id")
                .asString();
        ok(
                "PUT",
                "/api/admin/v1/catalog/frontend-categories/" + cooling + "/bindings",
                Map.of("categoryIds", List.of(acLeaf)));
        // 前台类目在搜索侧缓存 60 秒（商品模块没有前台类目变更事件），测试里直接失效
        categoryCache.invalidate();

        // ---------- 两个产品经真实价格与库存上架 ----------
        String acProduct = product(
                acLeaf,
                brand,
                "Polar Breeze",
                "PLX-8000",
                "Polarix Polar Breeze 8000 BTU Window Air Conditioner",
                List.of(
                        Map.of("attrId", btu, "number", 8000),
                        Map.of("attrId", energy, "valueIds", List.of(energyStar))));
        String fanProduct = product(fanLeaf, brand, "Tower Whisper", "PLX-TF1", "Polarix Tower Whisper Fan", List.of());
        String acOffer = shelve(acProduct, "PLX-8000-NEW", "199.00");
        shelve(fanProduct, "PLX-TF1-NEW", "59.00");

        // ---------- 事件驱动索引 → 买家搜索 ----------
        await().atMost(WAIT)
                .untilAsserted(
                        () -> assertThat(productIds(search("q=polar+breeze"))).containsExactly(acProduct));
        JsonNode card = search("q=polar+breeze").get("items").get(0);
        assertThat(card.get("minPrice").get("amount").asString()).isEqualTo("199.00");
        assertThat(card.get("inStock").asBoolean()).isTrue();
        assertThat(card.get("brandName").asString()).isEqualTo("Polarix");
        // 款式 slug（品牌 + 款名），不是产品 slug
        assertThat(card.get("slug").asString()).isEqualTo("polarix-polar-breeze");
        assertThat(card.get("lowestOfferId").asString()).isEqualTo(acOffer);
        await().atMost(WAIT)
                .untilAsserted(() -> assertThat(productIds(search("q=polarix"))).contains(acProduct, fanProduct));
        // 型号精确匹配
        assertThat(productIds(search("q=PLX-TF1"))).containsExactly(fanProduct);
        // 前台类目展开为绑定的后台类目
        assertThat(productIds(search("q=polarix&categoryId=" + cooling))).containsExactly(acProduct);
        // 属性筛选（attrId:valueId）
        assertThat(productIds(search("attr=" + enc(energy + ":" + energyStar)))).containsExactly(acProduct);
        assertThat(productIds(search("attr=" + enc(energy + ":" + standard)))).isEmpty();

        // ---------- 后台改价（护栏内）→ PriceChanged → 搜索价格更新 ----------
        JsonNode priced = ok("POST", "/api/admin/v1/prices/changes", change(acOffer, "179.00"));
        assertThat(priced.get("items").get(0).get("status").asString()).isEqualTo("APPLIED");
        await().atMost(WAIT)
                .untilAsserted(() -> assertThat(search("q=polar+breeze")
                                .get("items")
                                .get(0)
                                .get("minPrice")
                                .get("amount")
                                .asString())
                        .isEqualTo("179.00"));

        // ---------- 部署引导：别名仍是增量写入引导出的 item_v1 → 首次全量重建 ----------
        assertThat(status().get("aliasIndex").asString()).isEqualTo("item_v1");
        assertThat(rebuild.initialBuildIfNeeded()).isTrue();
        String built = status().get("aliasIndex").asString();
        assertThat(built).startsWith("item_v").isNotEqualTo("item_v1");
        assertThat(status().get("documentCount").asLong()).isEqualTo(2);
        // 已全量构建过：再次检测不重建
        assertThat(rebuild.initialBuildIfNeeded()).isTrue();
        assertThat(status().get("aliasIndex").asString()).isEqualTo(built);
        assertThat(productIds(search("q=polarix"))).containsExactlyInAnyOrder(acProduct, fanProduct);

        // ---------- 管理后台触发全量重建（异步）→ 切别名 ----------
        Thread.sleep(1100); // 索引名精确到秒，避免与上一次同名
        HttpResponse<String> accepted = send("POST", "/api/admin/v1/search/index/rebuild", null);
        assertThat(accepted.statusCode()).isEqualTo(202);
        String next = json.readTree(accepted.body()).get("index").asString();
        await().atMost(WAIT).untilAsserted(() -> {
            JsonNode s = status();
            assertThat(s.get("aliasIndex").asString()).isEqualTo(next);
            assertThat(s.get("lastRebuildResult").asString()).startsWith("SUCCESS");
            assertThat(s.get("indices")).hasSize(1);
        });
        assertThat(productIds(search("q=polarix"))).containsExactlyInAnyOrder(acProduct, fanProduct);
        assertThat(search("q=polar+breeze")
                        .get("items")
                        .get(0)
                        .get("minPrice")
                        .get("amount")
                        .asString())
                .isEqualTo("179.00");

        // ---------- 变更 iteration-5 #338：不可搜索 → OfferChanged → 文档删除；旧 version 409；记审计；恢复 ----------
        int offerVersion = ok("GET", "/api/admin/v1/offers/" + acOffer, null)
                .get("version")
                .asInt();
        assertThat(send(
                                "PUT",
                                "/api/admin/v1/offers/" + acOffer + "/capabilities",
                                Map.of(
                                        "notSearchable",
                                        true,
                                        "priceHidden",
                                        false,
                                        "expectedVersion",
                                        offerVersion - 1))
                        .statusCode())
                .isEqualTo(409);
        JsonNode cap = ok(
                "PUT",
                "/api/admin/v1/offers/" + acOffer + "/capabilities",
                Map.of("notSearchable", true, "priceHidden", false, "expectedVersion", offerVersion));
        await().atMost(WAIT)
                .untilAsserted(() -> assertThat(productIds(search("q=polarix"))).containsExactly(fanProduct));
        JsonNode edited = ok("GET", "/api/admin/v1/offers/" + acOffer, null);
        assertThat(edited.get("notSearchable").asBoolean()).isTrue();
        assertThat(edited.get("priceHidden").asBoolean()).isFalse();
        assertThat(jdbc.queryForObject(
                        "SELECT COUNT(*) FROM operation_log WHERE action = 'product:offer:capabilities' AND target_id = ?",
                        Integer.class,
                        acOffer))
                .isEqualTo(1);
        ok(
                "PUT",
                "/api/admin/v1/offers/" + acOffer + "/capabilities",
                Map.of(
                        "notSearchable",
                        false,
                        "priceHidden",
                        false,
                        "expectedVersion",
                        cap.get("version").asInt()));
        await().atMost(WAIT)
                .untilAsserted(() ->
                        assertThat(productIds(search("q=polarix"))).containsExactlyInAnyOrder(acProduct, fanProduct));

        // ---------- 标签筛选（变更 iteration-5 #480–#483）：打标 → EntityTagChanged 增量写 ext_tags → 买家筛选与分面；内部标签不能筛；撤标移除
        // ----------
        ok("POST", "/api/admin/v1/tags/entities/PRODUCT/" + acProduct, Map.of("code", "plat.final_sale"));
        await().atMost(WAIT)
                .untilAsserted(() -> assertThat(productIds(search("q=polarix&tag=plat.final_sale")))
                        .containsExactly(acProduct));
        JsonNode tagged = search("q=polarix");
        assertThat(tagged.toString()).contains("\"key\":\"tag\"").contains("Final sale");
        ok("POST", "/api/admin/v1/tags/entities/PRODUCT/" + fanProduct, Map.of("code", "plat.oversize"));
        await().atMost(WAIT)
                .untilAsserted(() -> assertThat(jdbc.queryForObject(
                                "SELECT COUNT(*) FROM entity_tag WHERE entity_id = ? AND tag_code = 'plat.oversize'",
                                Integer.class,
                                fanProduct))
                        .isEqualTo(1));
        // 内部标签（非 buyer_visible）传了等于没传，也不出现在分面
        assertThat(productIds(search("q=polarix&tag=plat.oversize"))).containsExactlyInAnyOrder(acProduct, fanProduct);
        assertThat(search("q=polarix").toString()).doesNotContain("plat.oversize");
        // 后台商品列表按标签筛选（查实例表，不走索引）
        JsonNode byTag = ok("GET", "/api/admin/v1/offers?tag=plat.final_sale", null);
        assertThat(byTag.get("total").asLong()).isEqualTo(1);
        assertThat(ok("GET", "/api/admin/v1/offers?tag=plat.none", null)
                        .get("total")
                        .asLong())
                .isZero();
        assertThat(send("DELETE", "/api/admin/v1/tags/entities/PRODUCT/" + acProduct + "/plat.final_sale", null)
                        .statusCode())
                .isLessThan(300);
        await().atMost(WAIT)
                .untilAsserted(() -> assertThat(productIds(search("q=polarix&tag=plat.final_sale")))
                        .isEmpty());
        assertThat(send("DELETE", "/api/admin/v1/tags/entities/PRODUCT/" + fanProduct + "/plat.oversize", null)
                        .statusCode())
                .isLessThan(300);

        // ---------- 切片 U2：真实商品模块的 sitemap 增量、降级候选 SQL、后台接口（权限与审计） ----------
        searchOps(acProduct, fanProduct, brand, cooling);

        // ---------- 下架 → OfferChanged(OFF_SHELF) → 文档删除 ----------
        ok("POST", "/api/admin/v1/offers/off-shelf", Map.of("offerIds", List.of(acOffer), "reason", "test"));
        await().atMost(WAIT)
                .untilAsserted(() -> assertThat(productIds(search("q=polarix"))).containsExactly(fanProduct));
        JsonNode afterOffShelf = search("q=polar+breeze");
        assertThat(afterOffShelf.get("total").asLong())
                .as(afterOffShelf.toString())
                .isZero();
    }

    void searchOps(String acProduct, String fanProduct, String brand, String cooling) throws Exception {
        // 事件进 sitemap_entry（独立消费者，不被索引监听器的幂等挡掉）
        await().atMost(WAIT)
                .untilAsserted(() -> assertThat(jdbc.queryForObject(
                                "SELECT COUNT(*) FROM sitemap_entry WHERE state = 'ACTIVE' AND slug = 'polarix-polar-breeze'",
                                Long.class))
                        .isEqualTo(1));

        // 后台接口
        JsonNode synonym = ok(
                "POST",
                "/api/admin/v1/search/ops/synonyms",
                Map.of("terms", "ac, air conditioner", "status", "ACTIVE"));
        assertThat(synonym.get("terms").asString()).isEqualTo("ac, air conditioner");
        assertThat(jdbc.queryForObject(
                        "SELECT COUNT(*) FROM operation_log WHERE action = 'search:ops:synonym'", Long.class))
                .isEqualTo(1);
        JsonNode rule = ok(
                "POST",
                "/api/admin/v1/search/ops/term-rules",
                Map.of("query", "breeze", "action", "PIN", "productIds", List.of(fanProduct), "status", "ACTIVE"));
        assertThat(rule.get("productIds").get(0).asString()).isEqualTo(fanProduct);
        HttpResponse<String> bad = send(
                "POST",
                "/api/admin/v1/search/ops/term-rules",
                Map.of("query", "x", "action", "REDIRECT", "url", "//evil.example", "status", "ACTIVE"));
        assertThat(bad.statusCode()).isEqualTo(400);
        ok(
                "PUT",
                "/api/admin/v1/search/ops/term-rules/" + rule.get("id").asString(),
                Map.of(
                        "query", "breeze",
                        "action", "PIN",
                        "productIds", List.of(fanProduct),
                        "status", "OFFLINE",
                        "version", rule.get("version").asInt()));
        assertThat(ok("GET", "/api/admin/v1/search/ops/status", null)
                        .get("breakerState")
                        .asString())
                .isEqualTo("CLOSED");
        assertThat(ok("GET", "/api/admin/v1/search/ops/query-report?from=2026-01-01&to=2026-02-01", null)
                        .get("total")
                        .asLong())
                .isZero();
        // 未登录：401
        assertThat(buyer.send(
                                HttpRequest.newBuilder(uri("/api/admin/v1/search/ops/status"))
                                        .GET()
                                        .build(),
                                HttpResponse.BodyHandlers.discarding())
                        .statusCode())
                .isEqualTo(401);

        // 强制降级：真实 SQL（词前缀、类目含子类目、不要求词在开头）与建索引同一套卡片
        JsonNode flags = ok("GET", "/api/admin/v1/system/feature-flags", null);
        int version = 0;
        for (JsonNode f : flags) {
            if ("search.force-degraded".equals(f.get("key").asString())) {
                version = f.get("version").asInt();
            }
        }
        JsonNode on = ok(
                "PUT",
                "/api/admin/v1/system/feature-flags/search.force-degraded",
                Map.of("enabled", true, "version", version));
        expectDegraded = true;
        try {
            JsonNode degraded = search("q=breeze+polar");
            assertThat(degraded.get("degraded").asBoolean()).isTrue();
            assertThat(productIds(degraded)).containsExactly(acProduct);
            assertThat(degraded.get("items").get(0).get("slug").asString()).isEqualTo("polarix-polar-breeze");
            assertThat(productIds(search("q=whisper"))).containsExactly(fanProduct);
            assertThat(productIds(search("q=whisp%25"))).isEmpty();
            assertThat(productIds(search("categoryId=" + cooling))).containsExactly(acProduct);
            assertThat(search("q=not-a-product").get("total").asLong()).isZero();
        } finally {
            expectDegraded = false;
            ok(
                    "PUT",
                    "/api/admin/v1/system/feature-flags/search.force-degraded",
                    Map.of("enabled", false, "version", on.get("version").asInt()));
        }
    }

    // ---------------------------------------------------------------- 商品

    String product(
            String categoryId,
            String brandId,
            String familyName,
            String model,
            String title,
            List<Map<String, Object>> attrs)
            throws Exception {
        String family = ok(
                        "POST",
                        "/api/admin/v1/product-library/families",
                        Map.of(
                                "categoryId", categoryId,
                                "brandId", brandId,
                                "name", familyName,
                                "variantAttrIds", List.of()))
                .get("id")
                .asString();
        Map<String, Object> product = new HashMap<>();
        product.put("requestId", UUID.randomUUID().toString());
        product.put("familyId", family);
        product.put("type", "GOODS");
        product.put("modelNumber", model);
        product.put("title", title);
        product.put("variantAttrs", List.of());
        product.put("attrs", attrs);
        product.put("weightLb", 30);
        product.put("bulletPoints", List.of("Quiet operation"));
        product.put("mainImage", "http://localhost:9100/shop-media/product/" + model + ".jpg");
        return ok("POST", "/api/admin/v1/product-library/products", product)
                .get("productId")
                .asString();
    }

    /** 建 offer（publish_intent）→ 内容审核 → 设价 → 入库确认 → 自动上架。 */
    String shelve(String productId, String sku, String price) throws Exception {
        Map<String, Object> offer = new HashMap<>();
        offer.put("sellerSku", sku);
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
        ok("POST", "/api/admin/v1/product-reviews/offers/" + offerId + "/content-review", Map.of("approve", true));
        assertThat(ok("POST", "/api/admin/v1/prices/changes", change(offerId, price))
                        .get("items")
                        .get(0)
                        .get("status")
                        .asString())
                .isEqualTo("APPLIED");
        await().atMost(WAIT).untilAsserted(() -> assertThat(stockRow(offerId)).isNotNull());
        String no = ok(
                        "POST",
                        "/api/admin/v1/inventory/adjustments",
                        Map.of(
                                "requestId", UUID.randomUUID().toString(),
                                "warehouseId",
                                        stockRow(offerId).get("warehouseId").asString(),
                                "type", "INBOUND",
                                "supplierName", "Search Supplier",
                                "lines", List.of(Map.of("offerId", offerId, "quantity", "8", "unitCost", "40.00"))))
                .get("adjustmentNo")
                .asString();
        ok("POST", "/api/admin/v1/inventory/adjustments/" + no + "/confirm", null);
        await().atMost(WAIT)
                .untilAsserted(() -> assertThat(ok("GET", "/api/admin/v1/offers/" + offerId, null)
                                .get("status")
                                .asString())
                        .isEqualTo("ON_SHELF"));
        return offerId;
    }

    static Map<String, Object> change(String offerId, String amount) {
        return ProductChainIntegrationTest.change(offerId, amount);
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

    // ---------------------------------------------------------------- 搜索

    boolean expectDegraded;

    JsonNode search(String query) throws Exception {
        HttpResponse<String> r = buyer.send(
                HttpRequest.newBuilder(uri("/api/buyer/v1/catalog/search?" + query))
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(r.statusCode()).as("search " + query + " → " + r.body()).isEqualTo(200);
        JsonNode body = json.readTree(r.body());
        // 降级结果直接读 MySQL，比索引新：不能拿来判断“事件已进索引”
        assertThat(body.get("degraded").asBoolean()).as("degraded " + query).isEqualTo(expectDegraded);
        return body;
    }

    static List<String> productIds(JsonNode result) {
        List<String> ids = new ArrayList<>();
        result.get("items").forEach(i -> ids.add(i.get("productId").asString()));
        return ids;
    }

    JsonNode status() throws Exception {
        return ok("GET", "/api/admin/v1/search/index", null);
    }

    static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    // ---------------------------------------------------------------- HTTP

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
        HttpResponse<String> r = send(method, path, body);
        assertThat(r.statusCode()).as(method + " " + path + " → " + r.body()).isBetween(200, 299);
        return r.body().isEmpty() ? null : json.readTree(r.body());
    }

    HttpResponse<String> send(String method, String path, Object body) throws Exception {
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
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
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
