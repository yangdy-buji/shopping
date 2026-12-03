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
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.redis.autoconfigure.DataRedisConnectionDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 切片 2 全链路（不用任何替身）：商品、价格、库存三个子域的真实实现经事件与 api 串起来。
 * 建类目与产品 → 建 offer（publish_intent）→ 库存监听 OfferChanged 建 0 库存行 → 前置条件原因 → 内容审核 → 设价（PriceChanged）
 * → 入库确认（StockChanged）→ 自动上架 → 类目护栏按产品类目生效 → 库存列表按商品标题搜索并补充 sellerSku / 标题。
 *
 * <p>切片 5 买家详情（同一上下文，不用替身）：后台建品 → 设价 → 入库 → 上架 → 买家详情（游客、无 Cookie）返回价格与可售
 * → 后台改价 → 详情立即返回新价 → 限时价与 MSRP 划线 → 隐藏价格 → 下架标缺货 → 停产 → 封禁 410。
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
            return SharedMySql.database();
        }

        @Bean
        DataRedisConnectionDetails redis() {
            return SharedContainers.redis();
        }
    }

    @LocalServerPort
    int port;

    final JsonMapper json = JsonMapper.builder().build();
    // 同一 Spring 上下文内的测试方法共用员工会话（TOTP 只能绑定一次）
    static final CookieManager cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
    static final HttpClient http =
            HttpClient.newBuilder().cookieHandler(cookies).build();
    /** 买家：不带任何 Cookie（详情是公开接口）。 */
    static final HttpClient anonymous = HttpClient.newHttpClient();

    @Autowired
    JdbcClient jdbc;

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

    /** 中国站 §5.11 第 1 条（C4-1c）：导出产品为 product-transfer/v1，再导入为待审核的发品提交，重复导入修订号递增。 */
    @Test
    void exportedProductImportsAsDraftSubmission() throws Exception {
        login();
        String color = ok(
                        "POST",
                        "/api/admin/v1/catalog/attributes",
                        Map.of("code", "xfer_finish", "name", "Finish", "type", "KEY", "inputType", "TEXT"))
                .get("id")
                .asString();
        String root = ok("POST", "/api/admin/v1/catalog/categories", Map.of("name", "Transfer Root"))
                .get("id")
                .asString();
        String leaf = ok(
                        "POST",
                        "/api/admin/v1/catalog/categories",
                        Map.of(
                                "parentId",
                                root,
                                "name",
                                "Transfer Lamps",
                                "taxCode",
                                "txcd_99999999",
                                "defaultReturnPolicy",
                                Map.of(
                                        "returnable",
                                        true,
                                        "returnDays",
                                        30,
                                        "buyerPaysReturnShipping",
                                        false,
                                        "policyVersion",
                                        "2026-11")))
                .get("id")
                .asString();
        ok(
                "PUT",
                "/api/admin/v1/catalog/categories/" + leaf + "/template",
                Map.of(
                        "items",
                        List.of(Map.of("attributeId", color, "required", false, "searchable", true, "sort", 1))));
        String brand = ok("POST", "/api/admin/v1/catalog/brands", Map.of("name", "Xferco"))
                .get("id")
                .asString();
        String family = ok(
                        "POST",
                        "/api/admin/v1/product-library/families",
                        Map.of("categoryId", leaf, "brandId", brand, "name", "Xfer Lamp", "variantAttrIds", List.of()))
                .get("id")
                .asString();
        Map<String, Object> product = new HashMap<>();
        product.put("requestId", "xfer-product-1");
        product.put("familyId", family);
        product.put("type", "GOODS");
        product.put("modelNumber", "XF-1");
        product.put("title", "Xferco Desk Lamp");
        product.put("bulletPoints", List.of("Warm 2700K light", "Brass finish base", "Touch dimmer with three levels"));
        product.put("variantAttrs", List.of());
        product.put("attrs", List.of(Map.of("attrId", color, "text", "Brass")));
        product.put("weightLb", 3);
        product.put("mainImage", "http://localhost:9100/shop-media/product/xfer.jpg");
        String productId = ok("POST", "/api/admin/v1/product-library/products", product)
                .get("productId")
                .asString();

        JsonNode doc = ok("GET", "/api/admin/v1/product-library/products/" + productId + "/export", null);
        assertThat(doc.get("format").asString()).isEqualTo("product-transfer/v1");
        assertThat(doc.get("title").asString()).isEqualTo("Xferco Desk Lamp");
        assertThat(doc.get("brand").asString()).isEqualTo("Xferco");
        assertThat(doc.get("categoryPath").toString()).contains("Transfer Lamps");
        assertThat(doc.get("attributes").get("xfer_finish").get(0).asString()).isEqualTo("Brass");
        assertThat(doc.has("price")).isFalse();

        JsonNode hits =
                ok("POST", "/api/admin/v1/product-library/import/category-suggestions", Map.of("document", doc));
        assertThat(hits.toString()).contains(leaf);

        Map<String, Object> imp = Map.of("document", doc, "categoryId", leaf, "packageDimsIn", List.of(10, 8, 6));
        JsonNode first = ok("POST", "/api/admin/v1/product-library/import", imp);
        assertThat(first.get("submissionNo").asString()).isNotBlank();
        assertThat(first.get("externalRef").asString()).endsWith("-" + productId);
        assertThat(first.get("revision").asInt()).isEqualTo(1);
        // 测试环境的图片在 localhost，发品校验按私网地址拒绝；除此之外导出文件转成的发品文档本站校验通过
        List<String> issues = new ArrayList<>();
        first.get("issues")
                .forEach(i -> issues.add(
                        i.get("code").asString() + "@" + i.get("path").asString()));
        assertThat(issues).containsExactly("IMAGE_FETCH_FAILED@images[0].url");
        assertThat(first.get("droppedAttributes")).isEmpty();
        assertThat(first.get("markdown").asString())
                .contains("xfer_finish: \"Brass\"")
                .contains("publish: false");
        JsonNode second = ok("POST", "/api/admin/v1/product-library/import", imp);
        assertThat(second.get("revision").asInt()).isEqualTo(2);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM operation_log WHERE action IN ('product:product:export',"
                                + " 'product:product:import')")
                        .query(Long.class)
                        .single())
                .isGreaterThanOrEqualTo(3);
    }

    @Test
    void buyerDetailReflectsPriceStockAndStatusImmediately() throws Exception {
        login();

        // ---------- 变体维度、类目、品牌、款与两个变体（Black 上架、White 不建 offer） ----------
        String color = ok(
                        "POST",
                        "/api/admin/v1/catalog/attributes",
                        Map.of(
                                "code", "detail_color",
                                "name", "Color",
                                "type", "VARIANT",
                                "inputType", "SINGLE",
                                "values", List.of("Black", "White")))
                .get("id")
                .asString();
        String black = null;
        String white = null;
        for (JsonNode a : ok("GET", "/api/admin/v1/catalog/attributes", null)) {
            if (a.get("code").asString().equals("detail_color")) {
                black = a.get("values").get(0).get("valueId").asString();
                white = a.get("values").get(1).get("valueId").asString();
            }
        }
        String root = ok("POST", "/api/admin/v1/catalog/categories", Map.of("name", "Detail Fans"))
                .get("id")
                .asString();
        String leaf = ok(
                        "POST",
                        "/api/admin/v1/catalog/categories",
                        Map.of("parentId", root, "name", "Tower Fans", "taxCode", "txcd_99999999"))
                .get("id")
                .asString();
        String brand = ok("POST", "/api/admin/v1/catalog/brands", Map.of("name", "Detailco"))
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
                                "Detail Tower Fan",
                                "variantAttrIds",
                                List.of(color)))
                .get("id")
                .asString();
        String blackId = ok("POST", "/api/admin/v1/product-library/products", fan(family, color, black, "Black"))
                .get("productId")
                .asString();
        String whiteId = ok("POST", "/api/admin/v1/product-library/products", fan(family, color, white, "White"))
                .get("productId")
                .asString();

        // ---------- offer → 审核 → 设价 → 入库 → 上架 ----------
        Map<String, Object> offer = new HashMap<>();
        offer.put("sellerSku", "DTF-BLACK");
        offer.put("productId", blackId);
        offer.put("fulfillmentType", "PHYSICAL");
        offer.put(
                "returnPolicy",
                Map.of("returnable", true, "returnDays", 30, "buyerPaysReturnShipping", false, "policyVersion", "v1"));
        offer.put("publishIntent", true);
        String offerId =
                ok("POST", "/api/admin/v1/offers", offer).get("offerId").asString();
        await().atMost(Duration.ofSeconds(15))
                .untilAsserted(() -> assertThat(stockRow(offerId)).isNotNull());
        ok("POST", "/api/admin/v1/product-reviews/offers/" + offerId + "/content-review", Map.of("approve", true));
        ok("POST", "/api/admin/v1/prices/changes", change(offerId, "199.00"));
        String no = ok(
                        "POST",
                        "/api/admin/v1/inventory/adjustments",
                        Map.of(
                                "requestId", UUID.randomUUID().toString(),
                                "warehouseId",
                                        stockRow(offerId).get("warehouseId").asString(),
                                "type", "INBOUND",
                                "supplierName", "Detail Supplier",
                                "lines", List.of(Map.of("offerId", offerId, "quantity", "3", "unitCost", "90.00"))))
                .get("adjustmentNo")
                .asString();
        ok("POST", "/api/admin/v1/inventory/adjustments/" + no + "/confirm", null);
        await().atMost(Duration.ofSeconds(15))
                .untilAsserted(() -> assertThat(status(offerId)).isEqualTo("ON_SHELF"));

        // ---------- 买家详情：游客、无 Cookie；不带 v 取在售的默认变体 ----------
        HttpResponse<String> first = buyer("/api/buyer/v1/product-families/" + family);
        assertThat(first.statusCode()).as(first.body()).isEqualTo(200);
        assertThat(first.headers().firstValue("Cache-Control")).hasValue("no-cache");
        JsonNode page = json.readTree(first.body());
        assertThat(page.get("productId").asString()).isEqualTo(blackId);
        assertThat(page.get("familyId").asString()).isEqualTo(family);
        String canonical = page.get("canonicalUrl").asString();
        assertThat(canonical).startsWith("/p/").endsWith("-" + family);
        assertThat(page.get("url").asString()).isEqualTo(canonical + "?v=" + blackId);
        assertThat(page.get("status").asString()).isEqualTo("ACTIVE");
        assertThat(page.get("availability").asString()).isEqualTo("IN_STOCK");
        assertThat(page.get("brandName").asString()).isEqualTo("Detailco");
        assertThat(page.get("variantDimensions").get(0).get("name").asString()).isEqualTo("Color");
        assertThat(page.get("siblings")).hasSize(2);
        assertThat(page.get("bulletPoints").get(0).asString()).isEqualTo("Quiet");
        assertThat(page.get("detailHtml").asString()).doesNotContain("script");
        JsonNode o = page.get("offers").get(0);
        assertThat(o.get("offerId").asString()).isEqualTo(offerId);
        assertThat(o.get("shopName").asString()).isNotBlank();
        assertThat(o.get("inStock").asBoolean()).isTrue();
        assertThat(o.get("purchasable").asBoolean()).isTrue();
        assertThat(o.get("price").get("unitPrice").get("amount").asString()).isEqualTo("199.00");
        assertThat(o.get("price").get("source").asString()).isEqualTo("LIST");
        assertThat(o.get("price").get("strikeType").asString()).isEqualTo("NONE");

        // ---------- 后台改价 → 详情立即返回新价（无缓存） ----------
        ok("POST", "/api/admin/v1/prices/changes", change(offerId, "189.00"));
        assertThat(offerOf(family, null)
                        .get("price")
                        .get("unitPrice")
                        .get("amount")
                        .asString())
                .isEqualTo("189.00");

        // ---------- 限时价（立即开始）与 MSRP 划线 ----------
        Instant now = Instant.now();
        ok(
                "POST",
                "/api/admin/v1/prices/sales",
                Map.of(
                        "requestId", UUID.randomUUID().toString(),
                        "offerId", offerId,
                        "amount", Map.of("amount", "179.00", "currency", "USD"),
                        "startAt", now.toString(),
                        "endAt", now.plus(Duration.ofDays(3)).toString()));
        String msrp = ok(
                        "POST",
                        "/api/admin/v1/prices/msrp",
                        Map.of(
                                "offerId",
                                offerId,
                                "amount",
                                Map.of("amount", "229.99"),
                                "evidenceRef",
                                "s3://evidence/detail-fan.pdf"))
                .get("priceId")
                .asString();
        ok("POST", "/api/admin/v1/prices/msrp/" + msrp + "/verify", Map.of("approve", true));
        JsonNode sale = offerOf(family, blackId).get("price");
        assertThat(sale.get("unitPrice").get("amount").asString()).isEqualTo("179.00");
        assertThat(sale.get("source").asString()).isEqualTo("SALE");
        assertThat(sale.get("saleEndsAt").asString()).isNotBlank();
        assertThat(sale.get("strikeType").asString()).isEqualTo("MSRP");
        assertThat(sale.get("strikePrice").get("amount").asString()).isEqualTo("229.99");

        // ---------- 隐藏价格（cap_flags 位 3；一期无打标入口，直接写库模拟）：不输出价格，仍可购买 ----------
        jdbc.sql("UPDATE offer SET cap_flags = 8 WHERE id = ?")
                .param(Long.parseLong(offerId))
                .update();
        JsonNode hidden = offerOf(family, blackId);
        assertThat(hidden.get("priceHidden").asBoolean()).isTrue();
        assertThat(hidden.has("price") && !hidden.get("price").isNull()).isFalse();
        assertThat(hidden.get("purchasable").asBoolean()).isTrue();
        jdbc.sql("UPDATE offer SET cap_flags = 0 WHERE id = ?")
                .param(Long.parseLong(offerId))
                .update();

        // ---------- 变体参数：White 无 offer → 200 缺货；不属于该款 → requestedMatched = false ----------
        JsonNode whitePage = json.readTree(buyer("/api/buyer/v1/product-families/" + family + "?v=" + whiteId)
                .body());
        assertThat(whitePage.get("productId").asString()).isEqualTo(whiteId);
        assertThat(whitePage.get("availability").asString()).isEqualTo("OUT_OF_STOCK");
        JsonNode route = json.readTree(
                buyer("/api/buyer/v1/product-families/" + family + "/route?v=1").body());
        assertThat(route.get("requestedMatched").asBoolean()).isFalse();
        assertThat(route.get("productId").asString()).isEqualTo(blackId);
        assertThat("/p/" + route.get("familySlug").asString() + "-" + family).isEqualTo(canonical);
        assertThat(buyer("/api/buyer/v1/product-families/1").statusCode()).isEqualTo(404);
        assertThat(buyer("/api/buyer/v1/product-families/not-a-number").statusCode())
                .isEqualTo(404);

        // ---------- 下架 → 200 + 缺货 ----------
        ok("POST", "/api/admin/v1/offers/off-shelf", Map.of("offerIds", List.of(offerId), "reason", "detail test"));
        JsonNode off = json.readTree(buyer("/api/buyer/v1/product-families/" + family + "?v=" + blackId)
                .body());
        assertThat(off.get("offers")).isEmpty();
        assertThat(off.get("availability").asString()).isEqualTo("OUT_OF_STOCK");

        // ---------- 停产 → 200 + DISCONTINUED ----------
        ok("POST", "/api/admin/v1/product-library/products/" + whiteId + "/retire", Map.of("reason", "eol"));
        assertThat(json.readTree(buyer("/api/buyer/v1/product-families/" + family + "?v=" + whiteId)
                                .body())
                        .get("availability")
                        .asString())
                .isEqualTo("DISCONTINUED");

        // ---------- 封禁 → 410；路由判定照常返回 BLOCKED；不带 v 的款页落到停产变体 ----------
        ok("POST", "/api/admin/v1/product-library/products/" + blackId + "/block", Map.of("reason", "recall"));
        HttpResponse<String> gone = buyer("/api/buyer/v1/product-families/" + family + "?v=" + blackId);
        assertThat(gone.statusCode()).as(gone.body()).isEqualTo(410);
        assertThat(json.readTree(gone.body()).get("code").asString()).isEqualTo("PRODUCT_GONE");
        assertThat(json.readTree(buyer("/api/buyer/v1/product-families/" + family + "/route?v=" + blackId)
                                .body())
                        .get("status")
                        .asString())
                .isEqualTo("BLOCKED");
        JsonNode familyPage =
                json.readTree(buyer("/api/buyer/v1/product-families/" + family).body());
        assertThat(familyPage.get("productId").asString()).isEqualTo(whiteId);
        assertThat(familyPage.get("siblings")).hasSize(1);
    }

    static Map<String, Object> fan(String family, String color, String valueId, String name) {
        Map<String, Object> p = new HashMap<>();
        p.put("requestId", "detail-fan-" + name);
        p.put("familyId", family);
        p.put("type", "GOODS");
        p.put("modelNumber", "DTF-" + name.toUpperCase());
        p.put("title", "Detailco Tower Fan " + name);
        p.put("variantAttrs", List.of(Map.of("attrId", color, "valueId", valueId)));
        p.put("attrs", List.of());
        p.put("weightLb", 12);
        p.put("mainImage", "http://localhost:9100/shop-media/product/fan-" + name + ".jpg");
        p.put("detailHtml", "<p>Quiet</p><script>alert(1)</script>");
        p.put("bulletPoints", List.of("Quiet", "Oscillating"));
        return p;
    }

    HttpResponse<String> buyer(String path) throws Exception {
        return anonymous.send(HttpRequest.newBuilder(uri(path)).GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    JsonNode offerOf(String family, String productId) throws Exception {
        HttpResponse<String> r =
                buyer("/api/buyer/v1/product-families/" + family + (productId == null ? "" : "?v=" + productId));
        assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
        return json.readTree(r.body()).get("offers").get(0);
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
        if (http.send(
                                HttpRequest.newBuilder(uri("/api/admin/v1/session"))
                                        .GET()
                                        .build(),
                                HttpResponse.BodyHandlers.ofString())
                        .statusCode()
                == 200) {
            return;
        }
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
