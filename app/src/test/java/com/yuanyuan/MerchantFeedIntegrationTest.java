package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.yuanyuan.common.storage.ObjectStorage;
import com.yuanyuan.config.application.DbFeatureFlags;
import com.yuanyuan.product.api.OfferSellerApi;
import com.yuanyuan.search.application.MerchantFeedService;
import java.io.ByteArrayInputStream;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.mysql.MySQLContainer;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 平台 SPI 计划 K4：Google Merchant Center 商品 feed 全链路（真实商品、价格、库存模块，不用替身；对象存储为内存实现）。
 * 后台建两个实物商品上架 + 一个服务券商品 → 事件写 merchant_feed_item → 生成 feed：两条 in_stock、链接带约定 UTM、
 * 服务券不进文件；经 OfferSellerApi 下架一条 → 下一次生成该条 out_of_stock；离线超过 30 天从文件移除；
 * 买家出口 GET /api/buyer/v1/catalog/feeds/google-merchant.xml 返回同一内容，开关关闭 404。
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.flyway.enabled=true",
            "management.server.port=0",
            "shop.buyer.base-url=https://www.example.test"
        })
@ActiveProfiles({"web", "test"})
class MerchantFeedIntegrationTest {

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

        @Bean
        @Primary
        ObjectStorage memoryStorage() {
            return new MemoryStorage();
        }
    }

    /** 内存对象存储：put 的内容 get 原样取回（feed 写入与买家出口读取走同一份）。 */
    static class MemoryStorage implements ObjectStorage {
        final Map<String, byte[]> files = new ConcurrentHashMap<>();

        @Override
        public PresignedPut presignPut(String key, String contentType, long contentLength, Duration ttl) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void put(String key, String contentType, byte[] content) {
            files.put(key, content.clone());
        }

        @Override
        public String publicUrl(String key) {
            return "https://static.example.test/" + key;
        }

        @Override
        public Optional<byte[]> get(String key, long maxBytes) {
            return Optional.ofNullable(files.get(key));
        }

        @Override
        public void delete(String key) {
            files.remove(key);
        }

        @Override
        public boolean exists(String key) {
            return files.containsKey(key);
        }
    }

    static final Duration WAIT = Duration.ofSeconds(30);
    static final String FEED = "/api/buyer/v1/catalog/feeds/google-merchant.xml";

    @LocalServerPort
    int port;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    DbFeatureFlags flags;

    @Autowired
    MerchantFeedService feed;

    @Autowired
    OfferSellerApi sellerApi;

    @Autowired
    ObjectStorage storage;

    final JsonMapper json = JsonMapper.builder().build();
    final CookieManager cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
    final HttpClient http = HttpClient.newBuilder().cookieHandler(cookies).build();
    final HttpClient buyer = HttpClient.newHttpClient();

    @Test
    void feedFollowsShelfStatusAndCarriesUtm() throws Exception {
        // 开关关闭：出口 404，生成跳过
        assertThat(get(FEED).statusCode()).isEqualTo(404);
        feed.generate();
        assertThat(storage.exists("feeds/google-merchant.xml")).isFalse();
        flag(true);

        login();
        String root = ok("POST", "/api/admin/v1/catalog/categories", Map.of("name", "Feed Appliances"))
                .get("id")
                .asString();
        String leaf = ok(
                        "POST",
                        "/api/admin/v1/catalog/categories",
                        Map.of("parentId", root, "name", "Feed Fans", "taxCode", "txcd_99999999"))
                .get("id")
                .asString();
        String brand = ok("POST", "/api/admin/v1/catalog/brands", Map.of("name", "Feedrix"))
                .get("id")
                .asString();

        // ---------- 两个实物商品（一个有品牌与型号、一个无品牌）+ 一个服务券 ----------
        String branded = product(leaf, brand, "Breeze One", "FDX-100", "Feedrix Breeze One Fan", "GOODS");
        String plain = product(leaf, null, "Plain Fan", null, "Plain Desk Fan", "GOODS");
        String brandedOffer = shelve(branded, "FDX-100-NEW", "79.00");
        String plainOffer = shelve(plain, "PLAIN-NEW", "19.90");
        String voucherOffer = voucher(leaf);

        await().atMost(WAIT).untilAsserted(() -> {
            assertThat(availability(brandedOffer)).isEqualTo("in_stock");
            assertThat(availability(plainOffer)).isEqualTo("in_stock");
            assertThat(excludedReason(voucherOffer)).isEqualTo("not_physical");
        });

        feed.generate();
        Map<String, Map<String, String>> items =
                items(storage.get("feeds/google-merchant.xml", 1 << 20).orElseThrow());
        assertThat(items.keySet()).containsExactlyInAnyOrder(brandedOffer, plainOffer);
        Map<String, String> a = items.get(brandedOffer);
        String familyA = jdbc.queryForObject(
                "SELECT family_id FROM product WHERE id = ?", String.class, Long.parseLong(branded));
        assertThat(a)
                .containsEntry("g:availability", "in_stock")
                .containsEntry("g:price", "79.00 USD")
                .containsEntry("g:condition", "new")
                .containsEntry("g:brand", "Feedrix")
                .containsEntry("g:mpn", "FDX-100")
                .containsEntry("title", "Feedrix Breeze One Fan");
        assertThat(a.get("link"))
                .startsWith("https://www.example.test/p/")
                .contains("-" + familyA + "?v=" + brandedOffer)
                .endsWith("&utm_source=google_shopping&utm_medium=feed&utm_campaign=gmc_free_listings");
        assertThat(a.get("g:image_link")).startsWith("https://");
        // 无品牌、无 GTIN：按无标识商品申报，品牌填店铺品牌（评审页 A11）
        assertThat(items.get(plainOffer))
                .containsEntry("g:identifier_exists", "no")
                .containsEntry("g:brand", "vsmall")
                .containsEntry("g:price", "19.90 USD")
                .doesNotContainKeys("g:gtin", "g:mpn");

        // 买家出口返回同一内容
        HttpResponse<byte[]> served = get(FEED);
        assertThat(served.statusCode()).isEqualTo(200);
        assertThat(served.headers().firstValue("Content-Type").orElse("")).contains("xml");
        assertThat(served.body())
                .isEqualTo(storage.get("feeds/google-merchant.xml", 1 << 20).orElseThrow());
        assertThat(get("/api/buyer/v1/catalog/feeds/other.xml").statusCode()).isEqualTo(404);

        // ---------- 下架（经 OfferSellerApi）→ 下一次生成标 out_of_stock（评审页 A7） ----------
        sellerApi.offShelf(1L, List.of(Long.parseLong(plainOffer)), "merchant feed test");
        await().atMost(WAIT)
                .untilAsserted(() -> assertThat(availability(plainOffer)).isEqualTo("out_of_stock"));
        feed.generate();
        Map<String, Map<String, String>> after = items(get(FEED).body());
        assertThat(after.get(plainOffer)).containsEntry("g:availability", "out_of_stock");
        assertThat(after.get(brandedOffer)).containsEntry("g:availability", "in_stock");

        // ---------- 离线超过 30 天：从文件与表中移除 ----------
        jdbc.update(
                "UPDATE merchant_feed_item SET unavailable_since = DATE_SUB(UTC_TIMESTAMP(3), INTERVAL 31 DAY)"
                        + " WHERE offer_id = ?",
                Long.parseLong(plainOffer));
        feed.generate();
        assertThat(items(get(FEED).body()).keySet()).containsExactly(brandedOffer);
        assertThat(jdbc.queryForObject(
                        "SELECT COUNT(*) FROM merchant_feed_item WHERE offer_id = ?",
                        Long.class,
                        Long.parseLong(plainOffer)))
                .isZero();

        // ---------- 开关关闭：出口 404（不读对象存储里的旧文件） ----------
        flag(false);
        assertThat(get(FEED).statusCode()).isEqualTo(404);
    }

    // ---------------------------------------------------------------- feed

    static Map<String, Map<String, String>> items(byte[] xml) throws Exception {
        DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
        f.setNamespaceAware(true);
        f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        NodeList nodes =
                f.newDocumentBuilder().parse(new ByteArrayInputStream(xml)).getElementsByTagName("item");
        Map<String, Map<String, String>> out = new LinkedHashMap<>();
        for (int i = 0; i < nodes.getLength(); i++) {
            Map<String, String> fields = new LinkedHashMap<>();
            for (Node n = nodes.item(i).getFirstChild(); n != null; n = n.getNextSibling()) {
                if (n instanceof Element e) {
                    String key = "http://base.google.com/ns/1.0".equals(e.getNamespaceURI())
                            ? "g:" + e.getLocalName()
                            : e.getLocalName();
                    fields.put(key, e.getTextContent());
                }
            }
            out.put(fields.get("g:id"), fields);
        }
        return out;
    }

    String availability(String offerId) {
        return jdbc
                .query(
                        "SELECT availability FROM merchant_feed_item WHERE offer_id = ?",
                        (rs, n) -> String.valueOf(rs.getString(1)),
                        Long.parseLong(offerId))
                .stream()
                .findFirst()
                .orElse(null);
    }

    String excludedReason(String offerId) {
        return jdbc
                .query(
                        "SELECT excluded_reason FROM merchant_feed_item WHERE offer_id = ?",
                        (rs, n) -> rs.getString(1),
                        Long.parseLong(offerId))
                .stream()
                .findFirst()
                .orElse(null);
    }

    void flag(boolean on) {
        jdbc.update("UPDATE feature_flag SET enabled = ? WHERE flag_key = 'search.merchant-feed'", on ? 1 : 0);
        flags.invalidate();
    }

    // ---------------------------------------------------------------- 商品

    String product(String categoryId, String brandId, String familyName, String model, String title, String type)
            throws Exception {
        Map<String, Object> fam = new HashMap<>();
        fam.put("categoryId", categoryId);
        if (brandId != null) {
            fam.put("brandId", brandId);
        }
        fam.put("name", familyName);
        fam.put("variantAttrIds", List.of());
        String family = ok("POST", "/api/admin/v1/product-library/families", fam)
                .get("id")
                .asString();
        Map<String, Object> product = new HashMap<>();
        product.put("requestId", UUID.randomUUID().toString());
        product.put("familyId", family);
        product.put("type", type);
        if (model != null) {
            product.put("modelNumber", model);
        }
        product.put("title", title);
        product.put("variantAttrs", List.of());
        product.put("attrs", List.of());
        product.put("weightLb", 5);
        product.put("bulletPoints", List.of("Quiet operation"));
        product.put("mainImage", "https://static.example.test/product/" + familyName.replace(' ', '-') + ".jpg");
        return ok("POST", "/api/admin/v1/product-library/products", product)
                .get("productId")
                .asString();
    }

    /** 建 offer → 内容审核 → 设价 → 入库 → 自动上架（同 SearchChainIntegrationTest）。 */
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
        ok("POST", "/api/admin/v1/prices/changes", ProductChainIntegrationTest.change(offerId, price));
        await().atMost(WAIT).untilAsserted(() -> assertThat(stockRow(offerId)).isNotNull());
        String no = ok(
                        "POST",
                        "/api/admin/v1/inventory/adjustments",
                        Map.of(
                                "requestId", UUID.randomUUID().toString(),
                                "warehouseId",
                                        stockRow(offerId).get("warehouseId").asString(),
                                "type", "INBOUND",
                                "supplierName", "Feed Supplier",
                                "lines", List.of(Map.of("offerId", offerId, "quantity", "5", "unitCost", "10.00"))))
                .get("adjustmentNo")
                .asString();
        ok("POST", "/api/admin/v1/inventory/adjustments/" + no + "/confirm", null);
        awaitOnShelf(offerId);
        return offerId;
    }

    /** 服务券商品（VOUCHER，同 VirtualGoodsChainIntegrationTest）：在售但不进 feed。 */
    String voucher(String leaf) throws Exception {
        String store = ok(
                        "POST",
                        "/api/admin/v1/merchant/stores",
                        Map.of(
                                "name", "Feed Wash Center",
                                "address", "500 Broadway",
                                "city", "Oakland",
                                "state", "CA",
                                "zip", "94607",
                                "timezone", "America/Los_Angeles"))
                .get("id")
                .asString();
        String productId = product(leaf, null, "Wash Pass", null, "4-Wash Pass", "VIRTUAL");
        Map<String, Object> cfg = new LinkedHashMap<>();
        cfg.put("totalUses", 4);
        cfg.put("validDays", 30);
        cfg.put("storeIds", List.of(Long.parseLong(store)));
        cfg.put("maxUsesPerRedemption", 2);
        cfg.put("refundPolicy", "EXPIRE_AUTO_REFUND");
        Map<String, Object> o = new HashMap<>();
        o.put("sellerSku", "FEED-WASH");
        o.put("productId", productId);
        o.put("fulfillmentType", "VOUCHER");
        o.put("fulfillmentConfig", cfg);
        o.put(
                "returnPolicy",
                Map.of("returnable", false, "returnDays", 0, "buyerPaysReturnShipping", false, "policyVersion", "v1"));
        o.put("publishIntent", true);
        String offerId = ok("POST", "/api/admin/v1/offers", o).get("offerId").asString();
        ok("POST", "/api/admin/v1/product-reviews/offers/" + offerId + "/content-review", Map.of("approve", true));
        ok("POST", "/api/admin/v1/prices/changes", ProductChainIntegrationTest.change(offerId, "40.00"));
        awaitOnShelf(offerId);
        return offerId;
    }

    void awaitOnShelf(String offerId) {
        await().atMost(WAIT)
                .untilAsserted(() -> assertThat(ok("GET", "/api/admin/v1/offers/" + offerId, null)
                                .get("status")
                                .asString())
                        .isEqualTo("ON_SHELF"));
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

    // ---------------------------------------------------------------- HTTP

    HttpResponse<byte[]> get(String path) throws Exception {
        return buyer.send(HttpRequest.newBuilder(uri(path)).GET().build(), HttpResponse.BodyHandlers.ofByteArray());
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
