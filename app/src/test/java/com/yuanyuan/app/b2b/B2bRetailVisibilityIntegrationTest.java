package com.yuanyuan.app.b2b;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.yuanyuan.SharedContainers;
import com.yuanyuan.SharedMySql;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.product.api.CatalogAdminApi;
import com.yuanyuan.product.api.CreatedVia;
import com.yuanyuan.product.api.DataSource;
import com.yuanyuan.product.api.EntityTagApi;
import com.yuanyuan.product.api.ItemCondition;
import com.yuanyuan.product.api.OfferSellerApi;
import com.yuanyuan.product.api.ProductType;
import com.yuanyuan.product.api.ReturnPolicy;
import com.yuanyuan.product.api.SaleMode;
import com.yuanyuan.search.application.ProductIndexer;
import com.yuanyuan.search.application.SitemapService;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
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
 * B2B 步 1 T3 步骤 5（b2b-#4）：打了 plat.b2b 且款下没有任何 offer 的产品，零售侧看不到（商品页 404、搜索 0 条、不进 sitemap）；
 * 没有标签的、或建了 offer 的照旧。搜索用 MySQL 降级路径与索引文档构建核对，不动共享的 OpenSearch 索引。
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.flyway.enabled=true", "management.server.port=0"})
@ActiveProfiles({"web", "test"})
class B2bRetailVisibilityIntegrationTest {

    static final long OP = 7201L;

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

    @Autowired
    JdbcClient jdbc;

    @Autowired
    CatalogAdminApi catalog;

    @Autowired
    EntityTagApi tags;

    @Autowired
    OfferSellerApi offers;

    @Autowired
    ProductIndexer indexer;

    @Autowired
    SitemapService sitemap;

    final HttpClient http = HttpClient.newHttpClient();
    final JsonMapper json = JsonMapper.builder().build();

    @Test
    void b2bOnlyProductIsNotVisibleInRetail() throws Exception {
        String word = "zq" + UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        Ref plain = product("Plain " + word);
        Ref b2b = product("Trade " + word);
        tags.tag(new EntityTagApi.TagCommand(
                EntityTagApi.PRODUCT, b2b.productId(), "plat.b2b", "", "SYSTEM", "b2b-listing", null, OP));

        // 商品页与路由判定：404；带变体参数也一样
        for (String path : List.of("", "?v=" + b2b.productId(), "/route", "/route?v=" + b2b.productId())) {
            HttpResponse<String> r = get("/api/buyer/v1/product-families/" + b2b.familyId() + path);
            assertThat(r.statusCode()).as(path + " → " + r.body()).isEqualTo(404);
            assertThat(json.readTree(r.body()).toString()).contains("PRODUCT_FAMILY_NOT_FOUND");
        }
        // 没打标签、没有 offer 的零售产品照旧可以打开
        assertThat(get("/api/buyer/v1/product-families/" + plain.familyId()).statusCode())
                .isEqualTo(200);

        // 搜索：降级 SQL 0 条，索引文档不生成
        JsonNode found =
                json.readTree(get("/api/buyer/v1/catalog/search?q=" + word).body());
        assertThat(found.get("total").asLong()).as(found.toString()).isZero();
        assertThat(indexer.build(List.of(b2b.productId()))).isEmpty();

        // sitemap：事件处理完与全量校正之后都没有；停产也不进
        awaitSitemapConsumed(b2b.productId());
        sitemap.reconcile();
        assertThat(sitemapRows(b2b.familyId())).isZero();

        // 建了 offer（哪怕只是草稿）就回到零售的规则
        offers.saveOffer(
                1L,
                new OfferSellerApi.SaveOfferCommand(
                        UUID.randomUUID().toString(),
                        null,
                        null,
                        b2b.productId(),
                        null,
                        "SKU-" + word,
                        ItemCondition.NEW,
                        SaleMode.IN_STOCK,
                        FulfillmentType.PHYSICAL,
                        Map.of(),
                        null,
                        null,
                        null,
                        null,
                        new ReturnPolicy(true, 30, false, "2026-11"),
                        false,
                        null,
                        CreatedVia.FORM,
                        false,
                        false));
        assertThat(get("/api/buyer/v1/product-families/" + b2b.familyId()).statusCode())
                .isEqualTo(200);
    }

    @Test
    void retiredB2bOnlyProductStaysHidden() throws Exception {
        Ref b2b = product("Retired trade item");
        tags.tag(new EntityTagApi.TagCommand(
                EntityTagApi.PRODUCT, b2b.productId(), "plat.b2b", "", "SYSTEM", "b2b-listing", null, OP));
        catalog.retireProduct(b2b.productId(), "no longer made", OP);
        assertThat(get("/api/buyer/v1/product-families/" + b2b.familyId()).statusCode())
                .isEqualTo(404);
        awaitSitemapConsumed(b2b.productId());
        sitemap.reconcile();
        assertThat(sitemapRows(b2b.familyId())).isZero();
    }

    record Ref(long familyId, long productId) {}

    Ref product(String title) {
        String uid = UUID.randomUUID().toString().substring(0, 8);
        long root = category(0, "Retail Root " + uid);
        long leaf = category(root, "Retail Leaf " + uid);
        long family = catalog.saveFamily(
                new CatalogAdminApi.SaveFamilyCommand(null, null, leaf, null, title, null, List.of(), List.of(), OP));
        long id = catalog.saveProduct(new CatalogAdminApi.SaveProductCommand(
                        UUID.randomUUID().toString(),
                        null,
                        null,
                        family,
                        ProductType.GOODS,
                        null,
                        null,
                        null,
                        title,
                        List.of(),
                        List.of(),
                        null,
                        List.of(),
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        DataSource.PLATFORM,
                        List.of(),
                        List.of(),
                        null,
                        OP))
                .productId();
        return new Ref(family, id);
    }

    long category(long parent, String name) {
        return catalog.saveCategory(new CatalogAdminApi.SaveCategoryCommand(
                null, parent, name, 1, null, null, null, List.of(), null, null));
    }

    /** 该产品的全部 ProductChanged 都被 sitemap 监听器处理完（登记里没有未完成的）。 */
    void awaitSitemapConsumed(long productId) {
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            assertThat(publications(productId, "")).isPositive();
            assertThat(publications(productId, " AND COMPLETION_DATE IS NULL")).isZero();
        });
    }

    long publications(long productId, String extra) {
        return jdbc.sql("SELECT COUNT(*) FROM EVENT_PUBLICATION WHERE LISTENER_ID LIKE '%SitemapListener%'"
                        + " AND SERIALIZED_EVENT LIKE ?" + extra)
                .param("%\"productId\":" + productId + "%")
                .query(Long.class)
                .single();
    }

    long sitemapRows(long familyId) {
        return jdbc.sql("SELECT COUNT(*) FROM sitemap_entry WHERE family_id = ?")
                .param(familyId)
                .query(Long.class)
                .single();
    }

    HttpResponse<String> get(String path) throws Exception {
        return http.send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }
}
