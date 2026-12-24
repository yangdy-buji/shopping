package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.model.DeliveryBy;
import com.yuanyuan.events.inventory.StockChanged;
import com.yuanyuan.events.product.OfferChangeType;
import com.yuanyuan.events.product.OfferChanged;
import com.yuanyuan.events.product.PriceChanged;
import com.yuanyuan.events.product.ProductChangeType;
import com.yuanyuan.events.product.ProductChanged;
import com.yuanyuan.events.product.ProductSubmissionReviewed;
import com.yuanyuan.inventory.api.StockQueryApi;
import com.yuanyuan.product.api.OfferInternalApi;
import com.yuanyuan.product.api.PriceQueryApi;
import com.yuanyuan.product.api.ProductBuyerApi;
import com.yuanyuan.product.api.ProductStatus;
import com.yuanyuan.product.application.price.PricedOfferLookup;
import java.math.BigDecimal;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.redis.autoconfigure.DataRedisConnectionDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 商品切片端到端（真实 HTTP + 员工会话，MySQL + Redis 容器）：建类目 / 属性 / 模板 / 品牌 / 前台类目 → 建款与产品 →
 * 先匹配 → 建 offer（人工审核 / 快速通道）→ 前置条件不满足的原因 → 替身给出有价有货后上架 → 下架 → publish_intent 监听价格与库存
 * 事件自动上架 → 新产品提交审核通过回填 PRODUCT_BOUND → 封禁 / 解封 / 停产 → 买家与内部读接口 → 审计与事件。
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.flyway.enabled=true", "management.server.port=0"})
@ActiveProfiles({"web", "test"})
class CatalogFlowIntegrationTest {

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
        EventRecorder eventRecorder() {
            return new EventRecorder();
        }

        /** 本测试自己控制“有价 / 有货”：@Primary 覆盖临时替身，合并真实的价格与库存实现后照样确定。 */
        @Bean
        @Primary
        ControlledPrices controlledPrices() {
            return new ControlledPrices();
        }

        @Bean
        @Primary
        ControlledStock controlledStock() {
            return new ControlledStock();
        }
    }

    /** priced 中的 offer 视为有有效价格。 */
    static class ControlledPrices implements PriceQueryApi {
        final Set<Long> priced = ConcurrentHashMap.newKeySet();

        @Override
        public List<EffectivePriceView> getEffectivePrices(EffectivePriceQuery query) {
            return List.of();
        }

        @Override
        public Map<Long, ProductPriceSummaryView> getProductPriceSummaries(List<Long> productIds) {
            return Map.of();
        }

        @Override
        public Map<Long, Boolean> hasEffectivePrice(List<Long> offerIds, Instant at) {
            return offerIds.stream().distinct().collect(Collectors.toMap(Function.identity(), priced::contains));
        }
    }

    /** inStock 中的 offer 视为有货。 */
    static class ControlledStock implements StockQueryApi {
        final Set<Long> inStock = ConcurrentHashMap.newKeySet();

        @Override
        public List<OfferStockView> batchGetStock(List<Long> offerIds) {
            return offerIds.stream()
                    .map(id -> new OfferStockView(
                            id,
                            0,
                            inStock.contains(id) ? BigDecimal.TEN : BigDecimal.ZERO,
                            BigDecimal.ZERO,
                            inStock.contains(id),
                            List.of()))
                    .toList();
        }
    }

    /** 记录提交后的商品事件（事务回滚的不会出现）。 */
    static class EventRecorder {
        final List<DomainEvent> events = new CopyOnWriteArrayList<>();

        @TransactionalEventListener
        public void on(ProductChanged e) {
            events.add(e);
        }

        @TransactionalEventListener
        public void on(OfferChanged e) {
            events.add(e);
        }

        @TransactionalEventListener
        public void on(ProductSubmissionReviewed e) {
            events.add(e);
        }

        @TransactionalEventListener
        public void on(com.yuanyuan.events.product.ProductRecallOpened e) {
            events.add(e);
        }

        List<DomainEvent> all() {
            return new ArrayList<>(events);
        }
    }

    @LocalServerPort
    int port;

    List<com.yuanyuan.events.product.ProductChanged> blockedEvents(String productId) {
        return recorder.all().stream()
                .filter(com.yuanyuan.events.product.ProductChanged.class::isInstance)
                .map(com.yuanyuan.events.product.ProductChanged.class::cast)
                .filter(e -> e.changeType() == com.yuanyuan.events.product.ProductChangeType.BLOCKED
                        && e.productId() == Long.parseLong(productId))
                .toList();
    }

    long blockTasks(String productId) {
        return jdbc.sql("SELECT COUNT(*) FROM recall_notice_task WHERE kind = 'BLOCK' AND recall_no LIKE ?")
                .param("BLK" + productId + "-%")
                .query(Long.class)
                .single();
    }

    @Autowired
    JdbcClient jdbc;

    @Autowired
    EventRecorder recorder;

    @Autowired
    ControlledPrices prices;

    @Autowired
    ControlledStock stock;

    @Autowired
    ApplicationEventPublisher publisher;

    @Autowired
    TransactionTemplate tx;

    @Autowired
    ProductBuyerApi buyerApi;

    @Autowired
    OfferInternalApi internalApi;

    @Autowired
    PricedOfferLookup pricedOffers;

    final JsonMapper json = JsonMapper.builder().build();
    final CookieManager cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
    final HttpClient http = HttpClient.newBuilder().cookieHandler(cookies).build();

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

    JsonNode ok(String method, String path, Object body) throws Exception {
        HttpResponse<String> r = send(method, path, body);
        assertThat(r.statusCode()).as(method + " " + path + " → " + r.body()).isBetween(200, 299);
        return r.body().isEmpty() ? null : json.readTree(r.body());
    }

    JsonNode get(String path) throws Exception {
        return ok("GET", path, null);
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

    void login() throws Exception {
        JsonNode first = ok(
                "POST",
                "/api/admin/v1/auth/login",
                Map.of("email", "admin@example.test", "password", "Test-Admin-Password-1"));
        assertThat(first.get("status").asString()).isEqualTo("MFA_ENROLL_REQUIRED");
        ok(
                "POST",
                "/api/admin/v1/auth/mfa/enroll",
                Map.of(
                        "enrollToken", first.get("enrollToken").asString(),
                        "totp",
                                AccountFlowIntegrationTest.totp(
                                        first.get("totpSecret").asString(), 0)));
    }

    static Map<String, Object> returns() {
        return Map.of(
                "returnable", true, "returnDays", 30, "buyerPaysReturnShipping", false, "policyVersion", "2026-11");
    }

    Map<String, Object> offer(String sku, String productId, String submissionId, boolean publishIntent) {
        Map<String, Object> m = new HashMap<>();
        m.put("sellerSku", sku);
        m.put("productId", productId);
        m.put("submissionId", submissionId);
        m.put("fulfillmentType", "PHYSICAL");
        m.put("returnPolicy", returns());
        m.put("publishIntent", publishIntent);
        return m;
    }

    List<String> blockers(String offerId) throws Exception {
        List<String> codes = new ArrayList<>();
        get("/api/admin/v1/offers/" + offerId)
                .get("blockers")
                .forEach(b -> codes.add(b.get("code").asString()));
        return codes;
    }

    String status(String offerId) throws Exception {
        return get("/api/admin/v1/offers/" + offerId).get("status").asString();
    }

    long offerEvents(String offerId, OfferChangeType type) {
        return recorder.all().stream()
                .filter(e ->
                        e instanceof OfferChanged o && o.offerId() == Long.parseLong(offerId) && o.changeType() == type)
                .count();
    }

    @Test
    void catalogToOnShelfFlow() throws Exception {
        login();

        // ---------- 属性、类目、模板、品牌、前台类目 ----------
        String color = ok(
                        "POST",
                        "/api/admin/v1/catalog/attributes",
                        Map.of(
                                "code",
                                "color",
                                "name",
                                "Color",
                                "type",
                                "VARIANT",
                                "inputType",
                                "SINGLE",
                                "values",
                                List.of("Black", "White")))
                .get("id")
                .asString();
        String btu = ok(
                        "POST",
                        "/api/admin/v1/catalog/attributes",
                        Map.of(
                                "code",
                                "cooling_btu",
                                "name",
                                "Cooling capacity",
                                "type",
                                "KEY",
                                "inputType",
                                "NUMBER",
                                "unit",
                                "BTU"))
                .get("id")
                .asString();
        assertThat(send(
                                "POST",
                                "/api/admin/v1/catalog/attributes",
                                Map.of("code", "color", "name", "Dup", "type", "NORMAL", "inputType", "TEXT"))
                        .statusCode())
                .isEqualTo(409);
        JsonNode attrs = get("/api/admin/v1/catalog/attributes");
        String black = null;
        String white = null;
        for (JsonNode a : attrs) {
            if (a.get("code").asString().equals("color")) {
                black = a.get("values").get(0).get("valueId").asString();
                white = a.get("values").get(1).get("valueId").asString();
            }
        }

        String root = ok("POST", "/api/admin/v1/catalog/categories", Map.of("name", "Appliances"))
                .get("id")
                .asString();
        String leaf = ok(
                        "POST",
                        "/api/admin/v1/catalog/categories",
                        Map.of(
                                "parentId",
                                root,
                                "name",
                                "Window Air Conditioners",
                                "taxCode",
                                "txcd_99999999",
                                "defaultReturnPolicy",
                                returns()))
                .get("id")
                .asString();
        String food = ok(
                        "POST",
                        "/api/admin/v1/catalog/categories",
                        Map.of("parentId", root, "name", "Snacks", "restrictedType", "FOOD"))
                .get("id")
                .asString();
        JsonNode tree = get("/api/admin/v1/catalog/categories");
        assertThat(tree.get(0).get("leaf").asBoolean()).isFalse();
        assertThat(tree.get(0).get("children").size()).isEqualTo(2);
        ok(
                "PUT",
                "/api/admin/v1/catalog/categories/" + leaf + "/template",
                Map.of(
                        "items",
                        List.of(
                                Map.of("attributeId", btu, "required", true, "searchable", true, "sort", 1),
                                Map.of("attributeId", color, "required", true, "searchable", true, "sort", 2))));
        JsonNode template = get("/api/admin/v1/catalog/categories/" + leaf + "/template");
        assertThat(template.get("categoryPath").asString()).isEqualTo("Appliances > Window Air Conditioners");
        assertThat(template.get("attributes").size()).isEqualTo(2);
        assertThat(send("PUT", "/api/admin/v1/catalog/categories/" + root + "/template", Map.of("items", List.of()))
                        .statusCode())
                .isEqualTo(422);

        String brand = ok("POST", "/api/admin/v1/catalog/brands", Map.of("name", "Coolio"))
                .get("id")
                .asString();
        assertThat(get("/api/admin/v1/catalog/brands").get(0).get("name").asString())
                .isEqualTo("Coolio");
        String fc = ok("POST", "/api/admin/v1/catalog/frontend-categories", Map.of("name", "Cooling"))
                .get("id")
                .asString();
        ok(
                "PUT",
                "/api/admin/v1/catalog/frontend-categories/" + fc + "/bindings",
                Map.of("categoryIds", List.of(leaf)));
        assertThat(get("/api/admin/v1/catalog/frontend-categories")
                        .get(0)
                        .get("categoryIds")
                        .get(0)
                        .asString())
                .isEqualTo(leaf);
        assertThat(buyerApi.getFrontendCategoryTree().getFirst().categoryIds()).containsExactly(Long.parseLong(leaf));

        // 一期不售品类拒绝建款
        HttpResponse<String> restricted = send(
                "POST",
                "/api/admin/v1/product-library/families",
                Map.of("categoryId", food, "name", "Chips", "variantAttrIds", List.of()));
        assertThat(restricted.body()).contains("PRODUCT_CATEGORY_NOT_ALLOWED");

        // ---------- 款与产品 ----------
        String family = ok(
                        "POST",
                        "/api/admin/v1/product-library/families",
                        Map.of(
                                "categoryId",
                                leaf,
                                "brandId",
                                brand,
                                "name",
                                "Breeze 8000",
                                "variantAttrIds",
                                List.of(color)))
                .get("id")
                .asString();
        Map<String, Object> product = new HashMap<>();
        product.put("requestId", "req-product-black-1");
        product.put("familyId", family);
        product.put("type", "GOODS");
        product.put("gtin", "036000291452");
        product.put("modelNumber", "BRZ-8000");
        product.put("title", "Coolio Breeze 8000 BTU Window AC, Black");
        product.put("variantAttrs", List.of(Map.of("attrId", color, "valueId", black)));
        product.put("weightLb", 52.5);
        product.put("mainImage", "http://localhost:9100/shop-media/product/a.jpg");
        product.put("detailHtml", "<p>Quiet</p><script>alert(1)</script>");
        product.put("bulletPoints", List.of("Quiet", "Efficient", "Remote"));
        HttpResponse<String> missing = send("POST", "/api/admin/v1/product-library/products", product);
        assertThat(missing.statusCode()).isEqualTo(400);
        assertThat(missing.body())
                .contains("PRODUCT_REQUIRED_ATTRIBUTE_MISSING")
                .contains("cooling_btu");
        product.put("attrs", List.of(Map.of("attrId", btu, "number", 8000)));
        JsonNode saved = ok("POST", "/api/admin/v1/product-library/products", product);
        String blackProduct = saved.get("productId").asString();
        // 幂等：同一 requestId 返回同一产品
        assertThat(ok("POST", "/api/admin/v1/product-library/products", product)
                        .get("productId")
                        .asString())
                .isEqualTo(blackProduct);
        JsonNode detail = get("/api/admin/v1/product-library/products/" + blackProduct);
        assertThat(detail.get("gtin").asString()).isEqualTo("00036000291452");
        assertThat(detail.get("status").asString()).isEqualTo("ACTIVE");
        assertThat(detail.get("detailHtml").asString()).doesNotContain("script");
        assertThat(detail.get("variantAttrs").get(0).get("value").asString()).isEqualTo("Black");

        product.put("requestId", "req-product-white-1");
        product.put("gtin", null);
        product.put("title", "Coolio Breeze 8000 BTU Window AC, White");
        product.put("variantAttrs", List.of(Map.of("attrId", color, "valueId", white)));
        String whiteProduct = ok("POST", "/api/admin/v1/product-library/products", product)
                .get("productId")
                .asString();
        // 同款同变体重复
        product.put("requestId", "req-product-white-dup");
        assertThat(send("POST", "/api/admin/v1/product-library/products", product)
                        .body())
                .contains("PRODUCT_VARIANT_DUPLICATED");
        // 编辑：旧版本号冲突
        product.put("requestId", null);
        product.put("version", 5);
        assertThat(send("PUT", "/api/admin/v1/product-library/products/" + whiteProduct, product)
                        .statusCode())
                .isEqualTo(409);
        product.put("version", 0);
        assertThat(ok("PUT", "/api/admin/v1/product-library/products/" + whiteProduct, product)
                        .get("version")
                        .asInt())
                .isEqualTo(1);
        assertThat(get("/api/admin/v1/product-library/products?keyword=Breeze")
                        .get("total")
                        .asLong())
                .isEqualTo(2);
        assertThat(get("/api/admin/v1/product-library/families?keyword=Breeze")
                        .get("items")
                        .get(0)
                        .get("productCount")
                        .asInt())
                .isEqualTo(2);

        // 图片预签名上传
        JsonNode ticket = ok(
                "POST",
                "/api/admin/v1/product-library/media/uploads",
                Map.of("fileName", "front.jpg", "contentType", "image/jpeg", "sizeBytes", 123456));
        assertThat(ticket.get("putUrl").asString())
                .startsWith("http://localhost:9100/shop-media/product/")
                .contains("X-Amz-Signature=");
        assertThat(ticket.get("publicUrl").asString()).endsWith(".jpg");
        assertThat(send(
                                "POST",
                                "/api/admin/v1/product-library/media/uploads",
                                Map.of("fileName", "x.gif", "contentType", "image/gif", "sizeBytes", 10))
                        .body())
                .contains("PRODUCT_MEDIA_INVALID");

        // ---------- 先匹配 ----------
        JsonNode byGtin = ok("POST", "/api/admin/v1/product-library/match", Map.of("gtin", "0036000291452"));
        assertThat(byGtin.get(0).get("matchedBy").asString()).isEqualTo("GTIN");
        assertThat(byGtin.get(0).get("productId").asString()).isEqualTo(blackProduct);
        JsonNode byModel = ok(
                "POST",
                "/api/admin/v1/product-library/match",
                Map.of(
                        "brandId",
                        brand,
                        "modelNumber",
                        "brz 8000",
                        "keyAttrs",
                        List.of(Map.of("attrId", btu, "number", 8000))));
        assertThat(byModel.size()).isEqualTo(2);
        assertThat(byModel.get(0).get("matchedBy").asString()).isEqualTo("MODEL");
        assertThat(byModel.get(0).get("score").asDouble()).isEqualTo(0.99);
        JsonNode fuzzy = ok("POST", "/api/admin/v1/product-library/match", Map.of("keyword", "breeze window ac"));
        assertThat(fuzzy.get(0).get("matchedBy").asString()).isEqualTo("FUZZY");

        // ---------- offer：人工审核路径与前置条件原因 ----------
        JsonNode created = ok("POST", "/api/admin/v1/offers", offer("BRZ-BLK", blackProduct, null, false));
        String offer1 = created.get("offerId").asString();
        assertThat(created.get("onShelf").asBoolean()).isFalse();
        assertThat(send("POST", "/api/admin/v1/offers", offer("BRZ-BLK", whiteProduct, null, false))
                        .body())
                .contains("PRODUCT_OFFER_SKU_TAKEN");
        assertThat(send("POST", "/api/admin/v1/offers", offer("BRZ-BLK-2", blackProduct, null, false))
                        .body())
                .contains("PRODUCT_OFFER_DUPLICATED");
        JsonNode edit = get("/api/admin/v1/offers/" + offer1);
        assertThat(edit.get("contentReviewStatus").asString()).isEqualTo("PENDING");
        assertThat(edit.get("product").get("title").asString()).contains("Black");
        assertThat(blockers(offer1))
                .containsExactlyInAnyOrder("CONTENT_NOT_APPROVED", "NO_EFFECTIVE_PRICE", "OUT_OF_STOCK");
        JsonNode refused = ok("POST", "/api/admin/v1/offers/on-shelf", Map.of("offerIds", List.of(offer1)));
        // 失败原因按请求语言转成文案（变更 iteration-5 #779），这里未带 Accept-Language → 英文
        assertThat(refused.get("failed").get(offer1).asString())
                .contains("The content isn't approved.")
                .contains("Set a price first.");

        // 内容审核通过 + 替身有价有货 → 上架
        ok("POST", "/api/admin/v1/product-reviews/offers/" + offer1 + "/content-review", Map.of("approve", true));
        prices.priced.add(Long.parseLong(offer1));
        stock.inStock.add(Long.parseLong(offer1));
        assertThat(blockers(offer1)).isEmpty();
        JsonNode shelved = ok("POST", "/api/admin/v1/offers/on-shelf", Map.of("offerIds", List.of(offer1)));
        assertThat(shelved.get("succeeded").get(0).asString()).isEqualTo(offer1);
        assertThat(status(offer1)).isEqualTo("ON_SHELF");
        assertThat(get("/api/admin/v1/offers?status=ON_SHELF").get("total").asLong())
                .isEqualTo(1);

        // 买家详情与内部快照
        ProductBuyerApi.ProductDetailView view = buyerApi.getProductDetail(Long.parseLong(blackProduct));
        assertThat(view.offers()).hasSize(1);
        assertThat(view.siblings()).hasSize(2);
        assertThat(view.canonicalUrl()).isEqualTo("/p/coolio-breeze-8000-" + family);
        assertThat(view.attrs()).anyMatch(a -> a.code().equals("cooling_btu") && a.searchable());
        assertThat(buyerApi.batchGetCards(List.of(Long.parseLong(blackProduct), 1L)))
                .singleElement()
                .satisfies(c -> assertThat(c.onSale()).isTrue());
        OfferInternalApi.OfferSnapshotView snap = internalApi
                .batchGetOfferSnapshot(List.of(Long.parseLong(offer1)))
                .getFirst();
        assertThat(snap.taxCode()).isEqualTo("txcd_99999999");
        assertThat(snap.deliveryModes()).containsExactly(DeliveryBy.PLATFORM);
        assertThat(snap.returnPolicy().returnDays()).isEqualTo(30);
        OfferInternalApi.ProductIndexView index = internalApi.getProductForIndex(Long.parseLong(blackProduct));
        assertThat(index.categoryPathNames()).containsExactly("Appliances", "Window Air Conditioners");
        assertThat(index.frontendCategoryIds()).containsExactly(Long.parseLong(fc));
        assertThat(index.offers()).hasSize(1);
        assertThat(internalApi.listIndexableProductIds(null, 1).nextCursor()).isNotNull();
        assertThat(internalApi.listIndexableProductIds(null, 10).items()).hasSize(2);
        assertThat(pricedOffers
                        .find(List.of(Long.parseLong(offer1)))
                        .get(Long.parseLong(offer1))
                        .status())
                .isEqualTo("ON_SHELF");
        assertThat(pricedOffers.findByProducts(List.of(Long.parseLong(blackProduct))))
                .hasSize(1);

        // 下架
        JsonNode off = ok(
                "POST", "/api/admin/v1/offers/off-shelf", Map.of("offerIds", List.of(offer1), "reason", "season end"));
        assertThat(off.get("succeeded").size()).isEqualTo(1);
        assertThat(status(offer1)).isEqualTo("OFF_SHELF");
        assertThat(offerEvents(offer1, OfferChangeType.ON_SHELF)).isEqualTo(1);
        assertThat(offerEvents(offer1, OfferChangeType.OFF_SHELF)).isEqualTo(1);

        // ---------- 快速通道 + publish_intent 监听价格 / 库存事件自动上架 ----------
        String auth = ok(
                        "POST",
                        "/api/admin/v1/offers/brand-authorizations",
                        Map.of(
                                "brandId",
                                brand,
                                "authType",
                                "AUTHORIZED_DEALER",
                                "evidence",
                                List.of("http://localhost:9100/shop-media/auth.pdf")))
                .get("id")
                .asString();
        assertThat(get("/api/admin/v1/product-reviews/brand-authorizations?status=PENDING")
                        .get("total")
                        .asLong())
                .isEqualTo(1);
        ok("POST", "/api/admin/v1/product-reviews/brand-authorizations/" + auth + "/review", Map.of("approve", true));
        assertThat(get("/api/admin/v1/product-reviews/brand-authorizations?status=ACTIVE")
                        .get("total")
                        .asLong())
                .isEqualTo(1);
        // 店铺保修条款：文本变化即新版本，offer 引用后进入下单快照
        String terms = ok(
                        "POST",
                        "/api/admin/v1/offers/warranty-terms",
                        Map.of("name", "1-year limited", "durationDays", 365, "coverage", "Parts and labor"))
                .get("id")
                .asString();
        ok(
                "PUT",
                "/api/admin/v1/offers/warranty-terms/" + terms,
                Map.of("name", "1-year limited", "durationDays", 365, "coverage", "Parts and labor, excluding misuse"));
        assertThat(get("/api/admin/v1/offers/warranty-terms")
                        .get(0)
                        .get("version")
                        .asInt())
                .isEqualTo(2);
        Map<String, Object> whiteOffer = offer("BRZ-WHT", whiteProduct, null, true);
        whiteOffer.put("warrantyTermsId", terms);
        String offer2 =
                ok("POST", "/api/admin/v1/offers", whiteOffer).get("offerId").asString();
        assertThat(internalApi
                        .batchGetOfferSnapshot(List.of(Long.parseLong(offer2)))
                        .getFirst()
                        .warranty()
                        .version())
                .isEqualTo(2);
        assertThat(get("/api/admin/v1/offers/" + offer2)
                        .get("contentReviewStatus")
                        .asString())
                .isEqualTo("APPROVED");
        assertThat(blockers(offer2)).containsExactlyInAnyOrder("NO_EFFECTIVE_PRICE", "OUT_OF_STOCK");
        long o2 = Long.parseLong(offer2);
        prices.priced.add(o2);
        tx.executeWithoutResult(s -> publisher.publishEvent(new PriceChanged(
                DomainEvent.newEventId(),
                offer2,
                Instant.now(),
                o2,
                Long.parseLong(whiteProduct),
                1L,
                "LIST",
                null,
                Money.usd("199.00"),
                1L,
                Instant.now(),
                null)));
        // 只有价格、还没货：不上架
        await().during(Duration.ofMillis(500))
                .atMost(Duration.ofSeconds(3))
                .until(() -> status(offer2).equals("DRAFT"));
        stock.inStock.add(o2);
        StockChanged inStock = new StockChanged(
                DomainEvent.newEventId(), offer2, Instant.now(), o2, Long.parseLong(whiteProduct), 1L, true, null);
        tx.executeWithoutResult(s -> publisher.publishEvent(inStock));
        await().atMost(Duration.ofSeconds(10)).until(() -> status(offer2).equals("ON_SHELF"));
        assertThat(get("/api/admin/v1/offers/" + offer2).get("publishIntent").asBoolean())
                .isFalse();
        // 同一事件重复投递只处理一次
        tx.executeWithoutResult(s -> publisher.publishEvent(inStock));
        await().atMost(Duration.ofSeconds(5))
                .until(() -> jdbc.sql("SELECT COUNT(*) FROM consumed_event WHERE event_id = ?")
                                .param(inStock.eventId())
                                .query(Long.class)
                                .single()
                        == 1L);

        // ---------- 新产品提交 → 审核通过 → PRODUCT_BOUND ----------
        Map<String, Object> variant = new HashMap<>();
        variant.put("type", "GOODS");
        variant.put("title", "Coolio Breeze 10000 BTU Window AC, Black");
        variant.put("gtin", "4006381333931");
        variant.put("modelNumber", "BRZ-10000");
        variant.put("variantAttrs", List.of(Map.of("attrId", color, "valueId", black)));
        variant.put("attrs", List.of(Map.of("attrId", btu, "number", 10000)));
        variant.put("weightLb", 61);
        String submission = ok(
                        "POST",
                        "/api/admin/v1/product-library/submissions",
                        Map.of(
                                "requestId",
                                "req-submit-10000",
                                "categoryId",
                                leaf,
                                "brandId",
                                brand,
                                "familyName",
                                "Breeze 10000",
                                "variantAttrIds",
                                List.of(color),
                                "variants",
                                List.of(variant),
                                "evidenceUrls",
                                List.of("https://coolio.example/specs")))
                .get("id")
                .asString();
        String pending = ok("POST", "/api/admin/v1/offers", offer("BRZ10-BLK", null, submission, true))
                .get("offerId")
                .asString();
        JsonNode pendingView = get("/api/admin/v1/offers/" + pending);
        assertThat(pendingView.get("productId").isNull()).isTrue();
        assertThat(blockers(pending)).contains("PRODUCT_PENDING_REVIEW", "CONTENT_NOT_APPROVED", "NO_EFFECTIVE_PRICE");
        assertThat(get("/api/admin/v1/offers?keyword=BRZ10")
                        .get("items")
                        .get(0)
                        .get("title")
                        .asString())
                .isEqualTo("Breeze 10000");
        JsonNode queue = get("/api/admin/v1/product-reviews/submissions?status=PENDING");
        assertThat(queue.get("total").asLong()).isEqualTo(1);
        assertThat(queue.get("items").get(0).get("offerIds").get(0).asString()).isEqualTo(pending);
        assertThat(send(
                                "POST",
                                "/api/admin/v1/product-reviews/submissions/" + submission + "/review",
                                Map.of("approve", false))
                        .statusCode())
                .isEqualTo(400);
        JsonNode reviewed = ok(
                "POST",
                "/api/admin/v1/product-reviews/submissions/" + submission + "/review",
                Map.of("approve", true, "note", "ok"));
        String newProduct = reviewed.get("productId").asString();
        assertThat(reviewed.get("boundOfferIds").get(0).asString()).isEqualTo(pending);
        JsonNode bound = get("/api/admin/v1/offers/" + pending);
        assertThat(bound.get("productId").asString()).isEqualTo(newProduct);
        assertThat(bound.get("contentReviewStatus").asString()).isEqualTo("APPROVED");
        assertThat(offerEvents(pending, OfferChangeType.PRODUCT_BOUND)).isEqualTo(1);
        assertThat(recorder.all())
                .anyMatch(e -> e instanceof ProductSubmissionReviewed r
                        && r.submissionId() == Long.parseLong(submission)
                        && r.approved()
                        && r.productId() == Long.parseLong(newProduct));
        assertThat(get("/api/admin/v1/product-library/products/" + newProduct)
                        .get("dataSource")
                        .asString())
                .isEqualTo("SELLER");

        // 修改建议：审核通过后生效
        String suggestion = ok(
                        "POST",
                        "/api/admin/v1/product-library/edit-suggestions",
                        Map.of(
                                "productId",
                                newProduct,
                                "fields",
                                Map.of("title", "Coolio Breeze 10000 BTU Window AC (Black)")))
                .get("id")
                .asString();
        ok("POST", "/api/admin/v1/product-reviews/submissions/" + suggestion + "/review", Map.of("approve", true));
        assertThat(get("/api/admin/v1/product-library/products/" + newProduct)
                        .get("title")
                        .asString())
                .endsWith("(Black)");
        assertThat(get("/api/admin/v1/product-library/submissions?status=APPROVED")
                        .get("total")
                        .asLong())
                .isEqualTo(2);

        // ---------- 封禁 / 解封 / 停产 / 封禁产品 ----------
        JsonNode banned = ok(
                "POST",
                "/api/admin/v1/product-reviews/offers/ban",
                Map.of("offerIds", List.of(offer2), "reason", "IP_NOTICE:CS1"));
        assertThat(banned.get("succeeded").size()).isEqualTo(1);
        assertThat(blockers(offer2)).containsExactly("BANNED");
        assertThat(ok("POST", "/api/admin/v1/offers/on-shelf", Map.of("offerIds", List.of(offer2)))
                        .get("failed")
                        .get(offer2)
                        .asString())
                .isEqualTo("The offer is suspended by the platform.");
        ok("POST", "/api/admin/v1/product-reviews/offers/unban", Map.of("offerIds", List.of(offer2)));
        assertThat(status(offer2)).isEqualTo("OFF_SHELF");
        assertThat(ok("POST", "/api/admin/v1/offers/on-shelf", Map.of("offerIds", List.of(offer2)))
                        .get("succeeded")
                        .size())
                .isEqualTo(1);
        ok(
                "POST",
                "/api/admin/v1/product-library/products/" + whiteProduct + "/retire",
                Map.of("reason", "discontinued"));
        assertThat(status(offer2)).isEqualTo("OFF_SHELF");
        assertThat(send("POST", "/api/admin/v1/offers", offer("BRZ-WHT-2", whiteProduct, null, false))
                        .statusCode())
                .isEqualTo(409);
        ok(
                "POST",
                "/api/admin/v1/product-library/products/" + blackProduct + "/block",
                Map.of("reason", "CPSC recall"));
        assertThat(status(offer1)).isEqualTo("BANNED");
        // 单纯封禁（真实入口）：没有来源，交易登记 BLOCK 任务（变更 iteration-5 #181）
        assertThat(blockedEvents(blackProduct))
                .singleElement()
                .satisfies(e -> assertThat(e.blockSource()).isNull());
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(blockTasks(blackProduct)).isEqualTo(1L));
        assertThat(ok("POST", "/api/admin/v1/product-reviews/offers/unban", Map.of("offerIds", List.of(offer1)))
                        .get("failed")
                        .get(offer1)
                        .asString())
                .isEqualTo("The product is blocked.");
        assertThat(buyerApi.getProductDetail(Long.parseLong(blackProduct)).status())
                .isEqualTo(ProductStatus.BLOCKED);
        assertThat(get("/api/admin/v1/product-reviews/offers?status=BANNED")
                        .get("total")
                        .asLong())
                .isEqualTo(1);

        // ---------- 召回单（迭代 5 切片 5C，变更 iteration-5 #64–#67、#72） ----------
        assertThat(send("POST", "/api/admin/v1/recalls", Map.of("requestId", "rc-empty", "title", "x"))
                        .statusCode())
                .isEqualTo(400);
        Map<String, Object> recallReq = new java.util.LinkedHashMap<>();
        recallReq.put("requestId", "rc-white-1");
        recallReq.put("productIds", List.of(whiteProduct));
        recallReq.put("title", "Coolio Breeze window AC recall");
        recallReq.put("hazard", "The power cord can overheat, posing a fire hazard.");
        recallReq.put("remedy", "REFUND");
        recallReq.put("cpscRef", "26-123");
        recallReq.put("noticeUrl", "https://www.cpsc.gov/Recalls/2026/example");
        recallReq.put("noticeText", "Stop using the air conditioner and unplug it. You do not need to return it.");
        HttpResponse<String> opened = send("POST", "/api/admin/v1/recalls", recallReq);
        assertThat(opened.statusCode()).as(opened.body()).isEqualTo(201);
        String recallNo = json.readTree(opened.body()).get("recallNo").asString();
        assertThat(recallNo).startsWith("RC");
        // 同一 requestId 重放返回同一召回单
        assertThat(json.readTree(
                                send("POST", "/api/admin/v1/recalls", recallReq).body())
                        .get("recallNo")
                        .asString())
                .isEqualTo(recallNo);
        assertThat(buyerApi.getProductDetail(Long.parseLong(whiteProduct)).status())
                .isEqualTo(ProductStatus.BLOCKED);
        assertThat(status(offer2)).isEqualTo("BANNED");
        assertThat(recorder.all())
                .anyMatch(e -> e instanceof com.yuanyuan.events.product.ProductRecallOpened r
                        && r.recallNo().equals(recallNo)
                        && r.productIds().equals(List.of(Long.parseLong(whiteProduct)))
                        && "REFUND".equals(r.remedy()));
        // 召回单发起的封禁（RecallService → blockForRecall）：带 RECALL 来源，交易只按召回处理、不产生 BLK 任务，
        // 否则未出库的行会被两条路径各处理一次（变更 iteration-5 #181）
        assertThat(blockedEvents(whiteProduct))
                .singleElement()
                .satisfies(e -> assertThat(e.blockSource())
                        .isEqualTo(com.yuanyuan.events.product.ProductChanged.SOURCE_RECALL));
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(jdbc.sql("SELECT kind FROM recall_notice_task WHERE recall_no = ?")
                                .param(recallNo)
                                .query(String.class)
                                .optional())
                        .contains("RECALL"));
        await().during(Duration.ofSeconds(2))
                .atMost(Duration.ofSeconds(10))
                .untilAsserted(() -> assertThat(blockTasks(whiteProduct)).isZero());
        JsonNode recallDetail = get("/api/admin/v1/recalls/" + recallNo);
        assertThat(recallDetail.at("/recall/status").asString()).isEqualTo("OPEN");
        assertThat(recallDetail.at("/recall/products/0/productId").asString()).isEqualTo(whiteProduct);
        assertThat(recallDetail.at("/progress/affectedOrders").asLong()).isZero();
        assertThat(get("/api/admin/v1/recalls?status=OPEN").get("total").asLong())
                .isEqualTo(1);
        // 每次调用都记审计（含幂等重放）
        assertThat(get("/api/admin/v1/system/audit-logs?action=product:recall:open")
                        .get("total")
                        .asLong())
                .isEqualTo(2);
        // 买家端公开公告（不登录）
        HttpResponse<String> notice = HttpClient.newHttpClient()
                .send(
                        HttpRequest.newBuilder(uri("/api/buyer/v1/recalls/" + recallNo))
                                .GET()
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
        assertThat(notice.statusCode()).isEqualTo(200);
        assertThat(json.readTree(notice.body()).get("hazard").asString()).contains("fire hazard");
        assertThat(json.readTree(notice.body()).has("createdBy")).isFalse();
        // 结束召回：version 条件更新，旧版本 409
        JsonNode closedRecall = ok("POST", "/api/admin/v1/recalls/" + recallNo + "/close", Map.of("version", 0));
        assertThat(closedRecall.get("status").asString()).isEqualTo("CLOSED");
        assertThat(send("POST", "/api/admin/v1/recalls/" + recallNo + "/close", Map.of("version", 0))
                        .statusCode())
                .isEqualTo(409);
        assertThat(send("GET", "/api/admin/v1/recalls/RC-none", null).statusCode())
                .isEqualTo(404);

        // ---------- 删除商品与类目（变更 iteration-5 #1054） ----------
        deleteProductsAndCategories(root, leaf, brand, color, black, blackProduct, offer1);

        // ---------- 事件与审计 ----------
        List<DomainEvent> events = recorder.all();
        assertThat(events).anyMatch(e -> e instanceof ProductChanged p && p.changeType() == ProductChangeType.CREATED);
        assertThat(events).anyMatch(e -> e instanceof ProductChanged p && p.changeType() == ProductChangeType.RETIRED);
        assertThat(events).anyMatch(e -> e instanceof ProductChanged p && p.changeType() == ProductChangeType.BLOCKED);
        assertThat(events)
                .anyMatch(e -> e instanceof OfferChanged o
                        && o.changeType() == OfferChangeType.BANNED
                        && "GOODS".equals(o.productType()));
        assertThat(get("/api/admin/v1/system/audit-logs?action=product:offer:save")
                        .get("total")
                        .asLong())
                .isGreaterThanOrEqualTo(3);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM product_version WHERE product_id = ?")
                        .param(Long.parseLong(whiteProduct))
                        .query(Long.class)
                        .single())
                .isEqualTo(4L); // 召回封禁另写一版快照（变更 iteration-5 #64）
    }

    /** 删除后后台与买家端都看不到、货号与条码可重用，但按 id 的历史快照仍在；封禁的商品、有商品的类目删不掉。 */
    private void deleteProductsAndCategories(
            String root,
            String usedLeaf,
            String brand,
            String color,
            String black,
            String blockedProduct,
            String bannedOffer)
            throws Exception {
        String catalog = "/api/admin/v1/catalog";
        String library = "/api/admin/v1/product-library";
        String leaf = ok(
                        "POST",
                        catalog + "/categories",
                        Map.of("parentId", root, "name", "Fans", "taxCode", "txcd_99999999"))
                .get("id")
                .asString();
        ok(
                "PUT",
                catalog + "/categories/" + leaf + "/template",
                Map.of(
                        "items",
                        List.of(Map.of("attributeId", color, "required", false, "searchable", true, "sort", 1))));
        String fc = ok("POST", catalog + "/frontend-categories", Map.of("name", "Fans"))
                .get("id")
                .asString();
        ok("PUT", catalog + "/frontend-categories/" + fc + "/bindings", Map.of("categoryIds", List.of(leaf)));
        String family = createFamily(library, leaf, brand, color);
        Map<String, Object> product = new HashMap<>();
        product.put("requestId", "req-del-1");
        product.put("familyId", family);
        product.put("type", "GOODS");
        product.put("gtin", "012345678905");
        product.put("title", "Deletable Fan, Black");
        product.put("variantAttrs", List.of(Map.of("attrId", color, "valueId", black)));
        product.put("weightLb", 5);
        product.put("mainImage", "http://localhost:9100/shop-media/product/fan.jpg");
        String productId =
                ok("POST", library + "/products", product).get("productId").asString();
        String offerId = ok("POST", "/api/admin/v1/offers", offer("DEL-1", productId, null, false))
                .get("offerId")
                .asString();
        await().atMost(Duration.ofSeconds(10))
                .untilAsserted(() -> assertThat(stockRows(offerId, false)).isEqualTo(1L));

        // 还有商品的类目、封禁的商品删不掉
        assertThat(send("DELETE", catalog + "/categories/" + leaf, null).body()).contains("PRODUCT_CATEGORY_IN_USE");
        assertThat(send("DELETE", catalog + "/categories/" + root, null).body())
                .contains("PRODUCT_CATEGORY_HAS_CHILDREN");
        assertThat(send("DELETE", catalog + "/categories/" + usedLeaf, null).statusCode())
                .isEqualTo(422);
        assertThat(send("DELETE", catalog + "/frontend-categories/" + fc, null).body())
                .contains("PRODUCT_FRONTEND_CATEGORY_IN_USE");
        assertThat(send("DELETE", library + "/products/" + blockedProduct, null).body())
                .contains("PRODUCT_DELETE_SUSPENDED");
        JsonNode mixed =
                ok("POST", "/api/admin/v1/offers/delete", Map.of("offerIds", List.of(bannedOffer, offerId, "999")));
        assertThat(mixed.get("succeeded").size()).isEqualTo(1);
        assertThat(mixed.get("succeeded").get(0).asString()).isEqualTo(offerId);
        assertThat(mixed.get("failed").size()).isEqualTo(2);

        // 后台看不到，产品与款随最后一个 offer 删除
        assertThat(send("GET", "/api/admin/v1/offers/" + offerId, null).statusCode())
                .isEqualTo(404);
        assertThat(get("/api/admin/v1/offers?keyword=DEL-1").get("total").asLong())
                .isZero();
        assertThat(send("GET", library + "/products/" + productId, null).statusCode())
                .isEqualTo(404);
        assertThat(get(library + "/families?keyword=Deletable").get("total").asLong())
                .isZero();
        assertThat(offerEvents(offerId, OfferChangeType.DELETED)).isEqualTo(1);
        await().atMost(Duration.ofSeconds(10))
                .untilAsserted(() -> assertThat(stockRows(offerId, true)).isEqualTo(1L));
        // 历史订单按 id 仍读得到快照
        assertThat(internalApi.batchGetOfferSnapshot(List.of(Long.parseLong(offerId))))
                .hasSize(1);

        // 货号与条码可以重新使用；整个产品删除
        String family2 = createFamily(library, leaf, brand, color);
        product.put("requestId", "req-del-2");
        product.put("familyId", family2);
        String again =
                ok("POST", library + "/products", product).get("productId").asString();
        assertThat(again).isNotEqualTo(productId);
        String offerAgain = ok("POST", "/api/admin/v1/offers", offer("DEL-1", again, null, false))
                .get("offerId")
                .asString();
        ok("DELETE", library + "/products/" + again, null);
        assertThat(send("GET", "/api/admin/v1/offers/" + offerAgain, null).statusCode())
                .isEqualTo(404);

        // 商品删完后，前台与后台类目都能删；父类目还有其他子类目，仍不是叶子
        ok("DELETE", catalog + "/frontend-categories/" + fc, null);
        ok("DELETE", catalog + "/categories/" + leaf, null);
        assertThat(send("DELETE", catalog + "/categories/" + leaf, null).statusCode())
                .isEqualTo(404);
        JsonNode tree = get(catalog + "/categories");
        assertThat(tree.toString()).doesNotContain("\"Fans\"").contains("Window Air Conditioners");
        assertThat(get(catalog + "/frontend-categories").toString()).doesNotContain("\"Fans\"");
        // 已删除商品的索引视图仍可生成（类目已删）
        assertThat(internalApi.getProductForIndex(Long.parseLong(productId)).offers())
                .isEmpty();

        // 唯一的子类目删除后，父类目变回叶子，可以直接删除
        String parent = ok("POST", catalog + "/categories", Map.of("name", "Empty parent"))
                .get("id")
                .asString();
        String child = ok("POST", catalog + "/categories", Map.of("parentId", parent, "name", "Empty child"))
                .get("id")
                .asString();
        ok("DELETE", catalog + "/categories/" + child, null);
        ok("DELETE", catalog + "/categories/" + parent, null);
        assertThat(get(catalog + "/categories").toString()).doesNotContain("Empty parent");
    }

    private String createFamily(String library, String leaf, String brand, String color) throws Exception {
        return ok(
                        "POST",
                        library + "/families",
                        Map.of(
                                "categoryId",
                                leaf,
                                "brandId",
                                brand,
                                "name",
                                "Deletable Fan",
                                "variantAttrIds",
                                List.of(color)))
                .get("id")
                .asString();
    }

    private long stockRows(String offerId, boolean deleted) {
        return jdbc.sql("SELECT COUNT(*) FROM stock WHERE offer_id = ? AND offer_deleted = ?")
                .param(Long.parseLong(offerId))
                .param(deleted ? 1 : 0)
                .query(Long.class)
                .single();
    }

    @Test
    void productEndpointsRequirePermissions() throws Exception {
        // 未登录：默认拒绝
        assertThat(send("GET", "/api/admin/v1/catalog/categories", null).statusCode())
                .isEqualTo(401);
        assertThat(send("GET", "/api/admin/v1/offers", null).statusCode()).isEqualTo(401);
        assertThat(send("GET", "/api/admin/v1/product-reviews/submissions", null)
                        .statusCode())
                .isEqualTo(401);
    }
}
