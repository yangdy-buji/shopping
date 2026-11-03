package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.sun.net.httpserver.HttpServer;
import com.yuanyuan.common.storage.ObjectStorage;
import com.yuanyuan.common.storage.S3ObjectStorage;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.InetAddress;
import java.net.InetSocketAddress;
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
import java.util.concurrent.ConcurrentHashMap;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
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
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 发品协议接入真实商品数据的全链路（不用任何替身；MySQL + Redis + MinIO 容器，图片由本测试的本地 HTTP 服务提供）：
 *
 * <ol>
 *   <li>运营建类目 / 属性 / 模板 / 品牌 → 签发 API Key（含 listing:publish）</li>
 *   <li>经 /open 提交两变体的 Listing Markdown（产品库未命中）：第 1 版校验打回 → 第 2 版进入审核，生成一个 NEW_PRODUCT 产品提交
 *       与两个 DRAFT offer，图片转存到对象存储、Description 渲染为净化后的 HTML → 运营驳回 → 第 3 版沿用同一批 offer 改挂到新的产品提交</li>
 *   <li>运营审核通过产品提交 → 每个 offer 绑定到各自的变体、listing_submission_offer.product_id 回填、提交变为 APPROVED</li>
 *   <li>真实设价与入库 → publish_intent 自动上架 → 提交变为 PUBLISHED</li>
 *   <li>命中产品库（GTIN）+ 品牌已授权 → 快速通道直接 APPROVED，内容差异生成 EDIT_SUGGESTION；未授权品牌 → 运营在提交记录中通过后
 *       offer 内容审核随之通过</li>
 * </ol>
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.flyway.enabled=true",
            "management.server.port=0",
            // 图片来自本机 HTTP 服务（127.0.0.1）；生产保持关闭
            "shop.listing.images.allow-private-hosts=true"
        })
@ActiveProfiles({"web", "test"})
class ListingCatalogIntegrationTest {

    static final GenericContainer<?> MINIO = new GenericContainer<>("alpine/minio:RELEASE.2025-10-15T17-29-55Z")
            .withCommand("server", "/home/minio/data")
            .withEnv("MINIO_ROOT_USER", "minio-test")
            .withEnv("MINIO_ROOT_PASSWORD", "minio-test-secret")
            .withExposedPorts(9000)
            .waitingFor(Wait.forHttp("/minio/health/live").forPort(9000));

    static HttpServer images;
    static final Map<String, byte[]> IMAGE_BODIES = new ConcurrentHashMap<>();

    static {
        MINIO.start();
    }

    @DynamicPropertySource
    static void storage(DynamicPropertyRegistry r) {
        String endpoint = "http://" + MINIO.getHost() + ":" + MINIO.getMappedPort(9000);
        r.add("shop.storage.s3.endpoint", () -> endpoint);
        r.add("shop.storage.s3.public-endpoint", () -> endpoint);
        r.add("shop.storage.s3.access-key", () -> "minio-test");
        r.add("shop.storage.s3.secret-key", () -> "minio-test-secret");
        r.add("shop.storage.s3.bucket", () -> "listing-test");
        r.add("shop.storage.s3.auto-create-bucket", () -> "true");
    }

    @BeforeAll
    static void startImages() throws Exception {
        images = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        images.createContext("/", ex -> {
            byte[] b = IMAGE_BODIES.get(ex.getRequestURI().getPath());
            if (b == null) {
                ex.sendResponseHeaders(404, -1);
            } else {
                ex.getResponseHeaders().add("Content-Type", "image/png");
                ex.sendResponseHeaders(200, b.length);
                try (OutputStream out = ex.getResponseBody()) {
                    out.write(b);
                }
            }
            ex.close();
        });
        images.start();
        IMAGE_BODIES.put("/k1/black-front.png", png(Color.BLACK));
        IMAGE_BODIES.put("/k1/white-front.png", png(Color.LIGHT_GRAY));
        IMAGE_BODIES.put("/z1/blue.png", png(Color.BLUE));
        IMAGE_BODIES.put("/q1/red.png", png(Color.RED));
    }

    @AfterAll
    static void stopImages() {
        images.stop(0);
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
            return new GenericContainer<>("redis:7.4-alpine").withExposedPorts(6379);
        }
    }

    @LocalServerPort
    int port;

    @Autowired
    JdbcClient jdbc;

    final JsonMapper json = JsonMapper.builder().build();
    final CookieManager cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
    final HttpClient http = HttpClient.newBuilder().cookieHandler(cookies).build();
    final HttpClient anon = HttpClient.newHttpClient();

    @Autowired
    ObjectStorage storage;

    /**
     * 售后凭证私有化（迭代 4 #121，自查 U-04）：匿名只能读商品图片前缀；aftersale/ 只能经短时签名 GET。
     * 模拟已部署环境的旧策略（整桶公开读）：再次 ensureBucket（部署新版本时启动执行）即收紧，旧对象一并变为私有。
     */
    @Test
    void evidenceObjectsArePrivateAndReadableOnlyThroughShortLivedSignedUrls() throws Exception {
        S3ObjectStorage s3 = (S3ObjectStorage) storage;
        await().atMost(Duration.ofSeconds(30)).until(s3::ensureBucket);
        String evidence = "aftersale/2026/11/42-" + UUID.randomUUID() + ".jpg";
        String product = "product/policy-test/" + UUID.randomUUID() + ".png";
        storage.put(evidence, "image/jpeg", new byte[] {1, 2, 3});
        storage.put(product, "image/png", new byte[] {4, 5, 6});
        String base = "http://" + MINIO.getHost() + ":" + MINIO.getMappedPort(9000) + "/listing-test/";
        assertThat(anonGet(base + product)).isEqualTo(200);
        assertThat(anonGet(base + evidence)).isEqualTo(403);
        ObjectStorage.PresignedGet signed = storage.presignGet(evidence, Duration.ofHours(1));
        assertThat(signed.url()).contains("X-Amz-Expires=600"); // 超过 10 分钟按上限截断
        assertThat(anonGet(signed.url())).isEqualTo(200);

        // 旧环境：整桶公开读 → 启动时幂等改写策略
        try (S3Client admin = S3Client.builder()
                .region(Region.US_EAST_1)
                .endpointOverride(URI.create("http://" + MINIO.getHost() + ":" + MINIO.getMappedPort(9000)))
                .credentialsProvider(
                        StaticCredentialsProvider.create(AwsBasicCredentials.create("minio-test", "minio-test-secret")))
                .forcePathStyle(true)
                .httpClient(UrlConnectionHttpClient.create())
                .build()) {
            admin.putBucketPolicy(
                    b -> b.bucket("listing-test")
                            .policy(
                                    "{\"Version\":\"2012-10-17\",\"Statement\":[{\"Effect\":\"Allow\",\"Principal\":{\"AWS\":[\"*\"]},"
                                            + "\"Action\":[\"s3:GetObject\"],\"Resource\":[\"arn:aws:s3:::listing-test/*\"]}]}"));
        }
        assertThat(anonGet(base + evidence)).isEqualTo(200);
        assertThat(s3.ensureBucket()).isTrue();
        assertThat(anonGet(base + evidence)).isEqualTo(403);
        assertThat(anonGet(base + product)).isEqualTo(200);
    }

    int anonGet(String url) throws Exception {
        return anon.send(HttpRequest.newBuilder(URI.create(url)).build(), HttpResponse.BodyHandlers.discarding())
                .statusCode();
    }

    static final String BLACK_GTIN = "00812345678901";
    static final String WHITE_GTIN = "00812345678918";

    @Test
    void listingBecomesProductsOffersAndGoesLive() throws Exception {
        login();
        Catalog c = setUpCatalog();
        String key = ok(
                        "POST",
                        "/api/admin/v1/system/open-api-keys",
                        Map.of(
                                "name",
                                "Claude agent",
                                "scopes",
                                List.of("listing:read", "listing:write", "listing:publish")))
                .get("plaintextKey")
                .asString();
        String etag = body(open("GET", "/open/listing/v1/spec?categoryId=" + c.leaf, null, null))
                .get("etag")
                .asString();

        // ---------- 第 1 版：GTIN 校验位错误 → VALIDATION_FAILED，不生成任何商品数据 ----------
        String bad = keyboard(c.leaf, etag, 1, "00812345678919", true);
        JsonNode v1 = body(submit(key, bad));
        assertThat(v1.get("status").asString()).as(v1.toString()).isEqualTo("VALIDATION_FAILED");
        assertThat(count("SELECT COUNT(*) FROM offer")).isZero();

        // ---------- 第 2 版：进入审核 → 一个 NEW_PRODUCT 产品提交 + 两个 DRAFT offer ----------
        JsonNode v2 = body(submit(key, keyboard(c.leaf, etag, 2, WHITE_GTIN, true)));
        assertThat(v2.get("status").asString()).as(v2.toString()).isEqualTo("IN_REVIEW");
        String no2 = v2.get("submissionNo").asString();
        assertThat(v2.get("offers")).hasSize(2);
        for (JsonNode o : v2.get("offers")) {
            assertThat(o.get("matchResult").asString()).isEqualTo("NEW_PRODUCT");
            assertThat(o.get("offerStatus").asString()).isEqualTo("DRAFT");
        }
        Map<String, String> offerBySku = new HashMap<>();
        v2.get("offers")
                .forEach(o -> offerBySku.put(
                        o.get("sellerSku").asString(), o.get("offerId").asString()));
        long ps2 = productSubmissionOf(no2);
        assertThat(jdbc.sql(
                                "SELECT submission_type, status, listing_submission_no FROM product_submission WHERE id = ?")
                        .param(ps2)
                        .query((rs, i) -> rs.getString(1) + "/" + rs.getString(2) + "/" + rs.getString(3))
                        .single())
                .isEqualTo("NEW_PRODUCT/PENDING/" + no2);
        assertThat(jdbc.sql("SELECT created_via, publish_intent, submission_id, content_review_status, handling_days"
                                + " FROM offer WHERE id = ?")
                        .param(Long.parseLong(offerBySku.get("ACME-K1-BLK")))
                        .query((rs, i) -> rs.getString(1) + "/" + rs.getInt(2) + "/" + rs.getLong(3) + "/"
                                + rs.getString(4) + "/" + rs.getInt(5))
                        .single())
                .isEqualTo("OPEN_API/1/" + ps2 + "/PENDING/1");
        // 退货政策取类目默认
        assertThat(jdbc.sql("SELECT return_policy FROM offer WHERE id = ?")
                        .param(Long.parseLong(offerBySku.get("ACME-K1-WHT")))
                        .query(String.class)
                        .single())
                .contains("\"returnDays\": 30");
        // 产品提交草稿：图片已转存到对象存储，Description 渲染为净化后的 HTML，Specifications 并入规格表
        String payload = jdbc.sql("SELECT payload FROM product_submission WHERE id = ?")
                .param(ps2)
                .query(String.class)
                .single();
        String mediaBase =
                "http://" + MINIO.getHost() + ":" + MINIO.getMappedPort(9000) + "/listing-test/product/listing/";
        assertThat(payload)
                .contains(mediaBase)
                .doesNotContain("127.0.0.1:" + images.getAddress().getPort())
                .contains("<p>The Acme K1 is a full-size wireless mechanical keyboard")
                .contains("<strong>Tactile switches</strong>")
                .doesNotContain("<script")
                .contains("<th>Cable</th>");
        JsonNode stored = json.readTree(payload);
        String blackImage = stored.get("variants").get(0).get("mainImage").asString();
        HttpResponse<byte[]> fetched = anon.send(
                HttpRequest.newBuilder(URI.create(blackImage)).build(), HttpResponse.BodyHandlers.ofByteArray());
        assertThat(fetched.statusCode()).isEqualTo(200);
        assertThat(fetched.body()).isEqualTo(IMAGE_BODIES.get("/k1/black-front.png"));
        assertThat(stored.get("variantSellerSkus").get(1).asString()).isEqualTo("ACME-K1-WHT");

        // ---------- 运营驳回（按字段标注）→ 产品提交随之驳回 ----------
        ok(
                "POST",
                "/api/admin/v1/listing/submissions/" + no2 + "/reject",
                Map.of(
                        "issues",
                        List.of(Map.of(
                                "code",
                                "REVIEW_CONTENT_MISMATCH",
                                "severity",
                                "ERROR",
                                "location",
                                Map.of("kind", "SECTION", "section", "Key Features"),
                                "message",
                                "Battery life is not in the source."))));
        assertThat(productSubmissionStatus(ps2)).isEqualTo("REJECTED");

        // ---------- 第 3 版：沿用同一批 offer，改挂到新的产品提交 ----------
        JsonNode v3 = body(submit(key, keyboard(c.leaf, etag, 3, WHITE_GTIN, true)));
        assertThat(v3.get("status").asString()).as(v3.toString()).isEqualTo("IN_REVIEW");
        String no3 = v3.get("submissionNo").asString();
        long ps3 = productSubmissionOf(no3);
        assertThat(ps3).isNotEqualTo(ps2);
        v3.get("offers")
                .forEach(o -> assertThat(o.get("offerId").asString())
                        .isEqualTo(offerBySku.get(o.get("sellerSku").asString())));
        assertThat(count("SELECT COUNT(*) FROM offer WHERE submission_id = " + ps3))
                .isEqualTo(2);
        // 有产品提交的发品不能在提交记录里直接通过
        assertThat(send("POST", "/api/admin/v1/listing/submissions/" + no3 + "/approve", null)
                        .statusCode())
                .isEqualTo(409);

        // ---------- 运营审核通过产品提交 → 每个 offer 绑定到各自的变体，回填 product_id，提交 APPROVED ----------
        JsonNode reviewed =
                ok("POST", "/api/admin/v1/product-reviews/submissions/" + ps3 + "/review", Map.of("approve", true));
        assertThat(reviewed.get("boundOfferIds")).hasSize(2);
        Map<String, String> gtinBySku = new HashMap<>();
        jdbc.sql(
                        "SELECT o.seller_sku, p.gtin FROM offer o JOIN product p ON p.id = o.product_id WHERE o.submission_id = ?")
                .param(ps3)
                .query((rs, i) -> gtinBySku.put(rs.getString(1), rs.getString(2)))
                .list();
        assertThat(gtinBySku).containsEntry("ACME-K1-BLK", BLACK_GTIN).containsEntry("ACME-K1-WHT", WHITE_GTIN);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM listing_submission_offer lso JOIN offer o ON o.id = lso.offer_id"
                                + " WHERE lso.submission_no = ? AND lso.product_id = o.product_id")
                        .param(no3)
                        .query(Integer.class)
                        .single())
                .isEqualTo(2);
        assertThat(count(
                        "SELECT COUNT(*) FROM listing_submission_offer WHERE product_id IS NOT NULL AND submission_no = '"
                                + no2 + "'"))
                .isZero();
        // 变体各自的主图与图文
        String blackProduct = productOf(offerBySku.get("ACME-K1-BLK"));
        assertThat(jdbc.sql("SELECT main_image FROM product WHERE id = ?")
                        .param(Long.parseLong(blackProduct))
                        .query(String.class)
                        .single())
                .isEqualTo(blackImage);
        assertThat(jdbc.sql("SELECT content FROM product_detail WHERE product_id = ?")
                        .param(Long.parseLong(blackProduct))
                        .query(String.class)
                        .single())
                .contains("<p>The Acme K1");
        await().atMost(Duration.ofSeconds(15)).until(() -> "APPROVED".equals(status(key, no3)));

        // ---------- 真实设价与入库 → publish_intent 自动上架 → PUBLISHED ----------
        for (String offerId : offerBySku.values()) {
            JsonNode priced = ok("POST", "/api/admin/v1/prices/changes", PriceChange.of(offerId, "89.00"));
            assertThat(priced.get("items").get(0).get("status").asString()).isEqualTo("APPLIED");
            await().atMost(Duration.ofSeconds(15)).until(() -> stockRow(offerId) != null);
        }
        String warehouse =
                stockRow(offerBySku.get("ACME-K1-BLK")).get("warehouseId").asString();
        List<Map<String, Object>> lines = new ArrayList<>();
        offerBySku.values().forEach(id -> lines.add(Map.of("offerId", id, "quantity", "10", "unitCost", "40.00")));
        String adj = ok(
                        "POST",
                        "/api/admin/v1/inventory/adjustments",
                        Map.of(
                                "requestId",
                                UUID.randomUUID().toString(),
                                "warehouseId",
                                warehouse,
                                "type",
                                "INBOUND",
                                "supplierName",
                                "Acme Supply",
                                "lines",
                                lines))
                .get("adjustmentNo")
                .asString();
        ok("POST", "/api/admin/v1/inventory/adjustments/" + adj + "/confirm", null);
        for (String offerId : offerBySku.values()) {
            await().atMost(Duration.ofSeconds(15)).until(() -> "ON_SHELF".equals(offerStatus(offerId)));
        }
        await().atMost(Duration.ofSeconds(15)).until(() -> "PUBLISHED".equals(status(key, no3)));

        // ---------- 命中产品库（GTIN）+ 品牌已授权：快速通道，内容差异 → EDIT_SUGGESTION ----------
        String zGtin = gtin("0081234567893");
        String zProduct = libraryProduct(c, c.zeta, "Zeta Z1 Keyboard", zGtin, "Z1");
        String auth = ok(
                        "POST",
                        "/api/admin/v1/offers/brand-authorizations",
                        Map.of(
                                "brandId",
                                c.zeta,
                                "authType",
                                "BRAND_OWNER",
                                "evidence",
                                List.of("s3://evidence/z.pdf")))
                .get("id")
                .asString();
        ok("POST", "/api/admin/v1/product-reviews/brand-authorizations/" + auth + "/review", Map.of("approve", true));
        String zDoc = single(c.leaf, etag, "ZETA-Z1", 1, "Zeta", "Z1", "ZETA-Z1-BLU", zGtin, "/z1/blue.png", false);
        JsonNode fast = body(submit(key, zDoc));
        assertThat(fast.get("status").asString()).as(fast.toString()).isEqualTo("APPROVED");
        JsonNode fastOffer = fast.get("offers").get(0);
        assertThat(fastOffer.get("matchResult").asString()).isEqualTo("MATCHED");
        assertThat(fastOffer.get("productId").asString()).isEqualTo(zProduct);
        assertThat(productSubmissionOfNullable(fast.get("submissionNo").asString()))
                .isNull();
        Long editId = jdbc.sql("SELECT edit_suggestion_id FROM listing_submission_offer WHERE submission_no = ?")
                .param(fast.get("submissionNo").asString())
                .query(Long.class)
                .single();
        assertThat(editId).isNotNull();
        String edit = jdbc.sql("SELECT CONCAT(submission_type, '/', status, '/', target_product_id, '|', payload)"
                        + " FROM product_submission WHERE id = ?")
                .param(editId)
                .query(String.class)
                .single();
        assertThat(edit).startsWith("EDIT_SUGGESTION/PENDING/" + zProduct + "|").contains("\"title\"");
        assertThat(jdbc.sql("SELECT content_review_status FROM offer WHERE id = ?")
                        .param(Long.parseLong(fastOffer.get("offerId").asString()))
                        .query(String.class)
                        .single())
                .isEqualTo("APPROVED");

        // ---------- 命中产品库但品牌未授权：IN_REVIEW → 运营在提交记录中通过 → offer 内容审核随之通过 ----------
        String qGtin = gtin("0081234567894");
        String qProduct = libraryProduct(c, c.quill, "Acme Q1 Keyboard", qGtin, "Q1");
        String qDoc = single(c.leaf, etag, "QUILL-Q1", 1, "Quill", "Q1", "QUILL-Q1-RED", qGtin, "/q1/red.png", false)
                .replace(
                        "Acme K1 Wireless Mechanical Keyboard, Tactile Switches, Bluetooth and USB-C",
                        "Acme Q1 Keyboard");
        JsonNode slow = body(submit(key, qDoc));
        assertThat(slow.get("status").asString()).as(slow.toString()).isEqualTo("IN_REVIEW");
        String slowOffer = slow.get("offers").get(0).get("offerId").asString();
        assertThat(slow.get("offers").get(0).get("productId").asString()).isEqualTo(qProduct);
        assertThat(contentReview(slowOffer)).isEqualTo("PENDING");
        ok(
                "POST",
                "/api/admin/v1/listing/submissions/" + slow.get("submissionNo").asString() + "/approve",
                null);
        assertThat(contentReview(slowOffer)).isEqualTo("APPROVED");

        uploadedImagesAreCheckedAndRehosted(c, key, etag);
        couponIssueListUploadIsPrivateAndReadBack();
    }

    /**
     * 上传文件发券（变更 iteration-4 #385）：管理后台签发名单 CSV 预签名 PUT → 浏览器直传 MinIO（私有，匿名 403）→ 服务端可读回；
     * 超过 1 MB 拒绝签发；发券时带 fileKey（模板不存在 404，名单解析与发放见 promotion 单测）。
     */
    void couponIssueListUploadIsPrivateAndReadBack() throws Exception {
        byte[] csv = "buyer_id\n101\n102\n".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        JsonNode t = ok("POST", "/api/admin/v1/promotion/issues/uploads", Map.of("contentLength", csv.length));
        String fileKey = t.get("fileKey").asString();
        assertThat(fileKey).startsWith("promotion/issue-list/").endsWith(".csv");
        HttpResponse<String> put = anon.send(
                HttpRequest.newBuilder(URI.create(t.get("uploadUrl").asString()))
                        .header("Content-Type", "text/csv")
                        .PUT(HttpRequest.BodyPublishers.ofByteArray(csv))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(put.statusCode()).as(put.body()).isEqualTo(200);
        String base = "http://" + MINIO.getHost() + ":" + MINIO.getMappedPort(9000) + "/listing-test/";
        assertThat(anonGet(base + fileKey)).isEqualTo(403);
        assertThat(storage.get(fileKey, 1024 * 1024))
                .hasValueSatisfying(b -> assertThat(b).isEqualTo(csv));
        assertThat(storage.get(fileKey, 3)).isEmpty();
        assertThat(storage.get("promotion/issue-list/none.csv", 1024)).isEmpty();
        assertThat(send("POST", "/api/admin/v1/promotion/issues/uploads", Map.of("contentLength", 2 * 1024 * 1024))
                        .statusCode())
                .isEqualTo(400);
        assertThat(send(
                                "POST",
                                "/api/admin/v1/promotion/issues",
                                Map.of("batchNo", "FILE-1", "templateId", "999999", "fileKey", fileKey))
                        .statusCode())
                .isEqualTo(404);
    }

    /**
     * 一期收尾切片 O（变更 iteration-4 #384）：POST /open/listing/v1/uploads 签发预签名 PUT → 直传 MinIO（私有前缀，匿名读 403）→
     * 文档用 uploadId 引用：不存在的 uploadId 校验失败；有效的通过校验，提交后转存到公开前缀，产品提交草稿的主图是平台地址且内容一致。
     */
    void uploadedImagesAreCheckedAndRehosted(Catalog c, String key, String etag) throws Exception {
        byte[] bytes = png(Color.ORANGE);
        HttpResponse<String> issued = anon.send(
                HttpRequest.newBuilder(uri("/open/listing/v1/uploads"))
                        .header("Authorization", "Bearer " + key)
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(
                                "{\"contentType\":\"image/png\",\"contentLength\":" + bytes.length + "}"))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(issued.statusCode()).as(issued.body()).isEqualTo(201);
        JsonNode ticket = body(issued);
        String uploadId = ticket.get("uploadId").asString();
        assertThat(uploadId).matches("upl_[0-9a-f]{32}");
        assertThat(ticket.get("headers").get("Content-Type").asString()).isEqualTo("image/png");
        HttpResponse<String> put = anon.send(
                HttpRequest.newBuilder(URI.create(ticket.get("uploadUrl").asString()))
                        .header("Content-Type", "image/png")
                        .PUT(HttpRequest.BodyPublishers.ofByteArray(bytes))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(put.statusCode()).as(put.body()).isEqualTo(200);
        String base = "http://" + MINIO.getHost() + ":" + MINIO.getMappedPort(9000) + "/listing-test/";
        assertThat(anonGet(base + "listing-upload/1/" + uploadId)).isEqualTo(403);
        // 不支持的类型
        assertThat(anon.send(
                                HttpRequest.newBuilder(uri("/open/listing/v1/uploads"))
                                        .header("Authorization", "Bearer " + key)
                                        .header("Content-Type", "application/json")
                                        .POST(HttpRequest.BodyPublishers.ofString(
                                                "{\"contentType\":\"image/gif\",\"contentLength\":10}"))
                                        .build(),
                                HttpResponse.BodyHandlers.ofString())
                        .statusCode())
                .isEqualTo(400);

        String uGtin = gtin("0081234567895");
        String withUrl = single(c.leaf, etag, "ACME-U1", 1, "Acme", "U1", "ACME-U1-BLU", uGtin, "/u1/none.png", false);
        String urlLine = "  - url: " + imageUrl("/u1/none.png");
        assertThat(withUrl).contains(urlLine);
        String missing = withUrl.replace(urlLine, "  - uploadId: upl_" + "0".repeat(32));
        JsonNode invalid = body(open("POST", "/open/listing/v1/validate", key, missing));
        assertThat(invalid.toString()).contains("IMAGE_FETCH_FAILED").contains("images[0].uploadId");

        JsonNode up = body(submit(key, withUrl.replace(urlLine, "  - uploadId: " + uploadId)));
        assertThat(up.get("status").asString()).as(up.toString()).isEqualTo("IN_REVIEW");
        String payload = jdbc.sql("SELECT payload FROM product_submission WHERE id = ?")
                .param(productSubmissionOf(up.get("submissionNo").asString()))
                .query(String.class)
                .single();
        String main =
                json.readTree(payload).get("variants").get(0).get("mainImage").asString();
        assertThat(main).startsWith(base + "product/listing/").endsWith(".png");
        HttpResponse<byte[]> fetched =
                anon.send(HttpRequest.newBuilder(URI.create(main)).build(), HttpResponse.BodyHandlers.ofByteArray());
        assertThat(fetched.statusCode()).isEqualTo(200);
        assertThat(fetched.body()).isEqualTo(bytes);
    }

    // ---------------------------------------------------------------- 准备数据

    record Catalog(
            String leaf,
            String acme,
            String zeta,
            String quill,
            Map<String, String> colorValues,
            String colorAttr,
            Map<String, String> attrIds,
            Map<String, String> valueIds) {}

    Catalog setUpCatalog() throws Exception {
        String color = attribute("color", "Color", "VARIANT", "SINGLE", List.of("Black", "White", "Blue", "Red"));
        String connectivity =
                attribute("connectivity", "Connectivity", "NORMAL", "MULTI", List.of("Bluetooth", "USB-C", "2.4 GHz"));
        String switchType = attribute("switch_type", "Switch Type", "KEY", "SINGLE", List.of("Tactile", "Linear"));
        String layout = attribute("layout", "Layout", "NORMAL", "SINGLE", List.of("Full-size", "TKL"));
        String root = ok("POST", "/api/admin/v1/catalog/categories", Map.of("name", "Electronics"))
                .get("id")
                .asString();
        Map<String, Object> leafReq = new HashMap<>();
        leafReq.put("parentId", root);
        leafReq.put("name", "Keyboards");
        leafReq.put("complianceFlags", List.of("BATTERIES"));
        leafReq.put(
                "defaultReturnPolicy",
                Map.of(
                        "returnable",
                        true,
                        "returnDays",
                        30,
                        "buyerPaysReturnShipping",
                        false,
                        "policyVersion",
                        "2026-11"));
        String leaf = ok("POST", "/api/admin/v1/catalog/categories", leafReq)
                .get("id")
                .asString();
        ok(
                "PUT",
                "/api/admin/v1/catalog/categories/" + leaf + "/template",
                Map.of(
                        "items",
                        List.of(
                                Map.of("attributeId", color, "required", false, "searchable", true, "sort", 1),
                                Map.of("attributeId", connectivity, "required", true, "searchable", true, "sort", 2),
                                Map.of("attributeId", switchType, "required", true, "searchable", true, "sort", 3),
                                Map.of("attributeId", layout, "required", false, "searchable", false, "sort", 4))));
        String acme = brand("Acme");
        String zeta = brand("Zeta");
        String quill = brand("Quill");
        Map<String, String> values = new HashMap<>();
        Map<String, String> attrIds = new HashMap<>();
        Map<String, String> valueIds = new HashMap<>();
        for (JsonNode a : ok("GET", "/api/admin/v1/catalog/attributes", null)) {
            String code = a.get("code").asString();
            attrIds.put(code, a.get("attributeId").asString());
            a.get("values")
                    .forEach(v -> valueIds.put(
                            code + ":" + v.get("value").asString(),
                            v.get("valueId").asString()));
            if (a.get("attributeId").asString().equals(color)) {
                a.get("values")
                        .forEach(v -> values.put(
                                v.get("value").asString(), v.get("valueId").asString()));
            }
        }
        return new Catalog(leaf, acme, zeta, quill, values, color, attrIds, valueIds);
    }

    String attribute(String code, String name, String type, String inputType, List<String> values) throws Exception {
        return ok(
                        "POST",
                        "/api/admin/v1/catalog/attributes",
                        Map.of("code", code, "name", name, "type", type, "inputType", inputType, "values", values))
                .get("id")
                .asString();
    }

    String brand(String name) throws Exception {
        return ok("POST", "/api/admin/v1/catalog/brands", Map.of("name", name))
                .get("id")
                .asString();
    }

    /** 产品库中已有的产品（运营建品，ACTIVE）：颜色 Blue，标题与发品文档不同（用于触发修改建议）。 */
    String libraryProduct(Catalog c, String brandId, String title, String gtin, String model) throws Exception {
        String family = ok(
                        "POST",
                        "/api/admin/v1/product-library/families",
                        Map.of(
                                "categoryId",
                                c.leaf,
                                "brandId",
                                brandId,
                                "name",
                                title,
                                "variantAttrIds",
                                List.of(c.colorAttr)))
                .get("id")
                .asString();
        Map<String, Object> p = new HashMap<>();
        p.put("requestId", "lib-" + gtin);
        p.put("familyId", family);
        p.put("type", "GOODS");
        p.put("gtin", gtin);
        p.put("modelNumber", model);
        p.put("title", title);
        p.put("variantAttrs", List.of(Map.of("attrId", c.colorAttr, "valueId", c.colorValues.get("Blue"))));
        p.put(
                "attrs",
                List.of(
                        Map.of(
                                "attrId",
                                c.attrIds.get("connectivity"),
                                "valueIds",
                                List.of(c.valueIds.get("connectivity:Bluetooth"))),
                        Map.of(
                                "attrId",
                                c.attrIds.get("switch_type"),
                                "valueIds",
                                List.of(c.valueIds.get("switch_type:Linear")))));
        p.put("weightLb", 1.5);
        return ok("POST", "/api/admin/v1/product-library/products", p)
                .get("productId")
                .asString();
    }

    // ---------------------------------------------------------------- 文档

    String imageUrl(String path) {
        return "http://127.0.0.1:" + images.getAddress().getPort() + path;
    }

    /** 两变体键盘（黑 / 白），publish: true。 */
    String keyboard(String leaf, String etag, int revision, String whiteGtin, boolean publish) {
        return """
                ---
                specVersion: listing-md/v1
                categorySpecEtag: "%s"
                externalRef: ACME-K1
                revision: %d
                categoryId: %s
                brand: Acme
                modelNumber: K1-2026
                variants:
                  - sellerSku: ACME-K1-BLK
                    gtin: "%s"
                    variantAttrs: { color: Black }
                    weightLb: 1.16
                    packageDimsIn: [17.5, 6.2, 2.1]
                    handlingDays: 1
                  - sellerSku: ACME-K1-WHT
                    gtin: "%s"
                    variantAttrs: { color: White }
                    weightLb: 1.18
                    packageDimsIn: [17.5, 6.2, 2.1]
                attributes:
                  connectivity: [Bluetooth, USB-C]
                  switch_type: Tactile
                  layout: Full-size
                images:
                  - url: %s
                    role: MAIN
                    variantSkus: [ACME-K1-BLK]
                    altText: Acme K1 keyboard in black, front view
                    source: MANUFACTURER
                  - url: %s
                    role: MAIN
                    variantSkus: [ACME-K1-WHT]
                    altText: Acme K1 keyboard in white, front view
                    source: MANUFACTURER
                compliance:
                  prop65: { required: false }
                  batteries: { type: LITHIUM_ION, contained: true, wattHours: 7.4 }
                  hazmat: NONE
                  children: { isChildrenProduct: false }
                offer:
                  itemCondition: NEW
                  fulfillmentType: PHYSICAL
                  deliveryModes: [PLATFORM]
                publish: %s
                ---
                %s
                """.formatted(
                        etag,
                        revision,
                        leaf,
                        BLACK_GTIN,
                        whiteGtin,
                        imageUrl("/k1/black-front.png"),
                        imageUrl("/k1/white-front.png"),
                        publish,
                        BODY);
    }

    /** 单变体（颜色 Blue）。 */
    String single(
            String leaf,
            String etag,
            String ref,
            int revision,
            String brand,
            String model,
            String sku,
            String gtin,
            String image,
            boolean publish) {
        return """
                ---
                specVersion: listing-md/v1
                categorySpecEtag: "%s"
                externalRef: %s
                revision: %d
                categoryId: %s
                brand: %s
                modelNumber: %s
                variants:
                  - sellerSku: %s
                    gtin: "%s"
                    variantAttrs: { color: Blue }
                    weightLb: 1.5
                    packageDimsIn: [17.5, 6.2, 2.1]
                attributes:
                  connectivity: [Bluetooth]
                  switch_type: Linear
                images:
                  - url: %s
                    role: MAIN
                    altText: Keyboard front view
                    source: BRAND_PROVIDED
                compliance:
                  prop65: { required: false }
                  batteries: { type: LITHIUM_ION, contained: true, wattHours: 7.4 }
                  hazmat: NONE
                  children: { isChildrenProduct: false }
                offer:
                  itemCondition: NEW
                  fulfillmentType: PHYSICAL
                  deliveryModes: [PLATFORM]
                publish: %s
                ---
                %s
                """.formatted(etag, ref, revision, leaf, brand, model, sku, gtin, imageUrl(image), publish, BODY);
    }

    static final String BODY = """
            ## Title
            Acme K1 Wireless Mechanical Keyboard, Tactile Switches, Bluetooth and USB-C

            ## Key Features
            - Connects to up to 3 devices over Bluetooth or USB-C
            - Full-size layout with dedicated media keys
            - Rechargeable battery, charges over USB-C

            ## Description
            The Acme K1 is a full-size wireless mechanical keyboard for home and office.

            **Tactile switches** give clear feedback on every key press.

            ## Specifications
            | Name | Value |
            | --- | --- |
            | Battery | Built-in rechargeable lithium-ion |
            | Cable | USB-C to USB-A, 5 ft |

            ## In the Box
            - Keyboard
            - USB-C cable

            ## Sources
            - https://acme.example.com/products/k1 (variants, attributes, specifications)
            - Package label photo (gtin, batteries)
            """;

    static byte[] png(Color center) throws Exception {
        BufferedImage img = new BufferedImage(1200, 1200, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, 1200, 1200);
        g.setColor(center);
        g.fillRect(300, 300, 600, 600);
        g.dispose();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, "png", out);
        return out.toByteArray();
    }

    /** 13 位前缀补 GS1 校验位。 */
    static String gtin(String first13) {
        int sum = 0;
        for (int i = 0; i < 13; i++) {
            int d = first13.charAt(i) - '0';
            sum += (13 - i) % 2 == 1 ? d * 3 : d;
        }
        return first13 + (10 - sum % 10) % 10;
    }

    // ---------------------------------------------------------------- 查询

    long productSubmissionOf(String no) {
        Long id = productSubmissionOfNullable(no);
        assertThat(id).isNotNull();
        return id;
    }

    Long productSubmissionOfNullable(String no) {
        return jdbc.sql("SELECT product_submission_id FROM listing_submission WHERE submission_no = ?")
                .param(no)
                .query(Long.class)
                .optional()
                .orElse(null);
    }

    String productSubmissionStatus(long id) {
        return jdbc.sql("SELECT status FROM product_submission WHERE id = ?")
                .param(id)
                .query(String.class)
                .single();
    }

    String productOf(String offerId) {
        return String.valueOf(jdbc.sql("SELECT product_id FROM offer WHERE id = ?")
                .param(Long.parseLong(offerId))
                .query(Long.class)
                .single());
    }

    String contentReview(String offerId) {
        return jdbc.sql("SELECT content_review_status FROM offer WHERE id = ?")
                .param(Long.parseLong(offerId))
                .query(String.class)
                .single();
    }

    int count(String sql) {
        return jdbc.sql(sql).query(Integer.class).single();
    }

    String status(String key, String no) throws Exception {
        return body(open("GET", "/open/listing/v1/submissions/" + no, key, null))
                .get("status")
                .asString();
    }

    String offerStatus(String offerId) throws Exception {
        return ok("GET", "/api/admin/v1/offers/" + offerId, null).get("status").asString();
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

    static final class PriceChange {
        static Map<String, Object> of(String offerId, String amount) {
            return ProductChainIntegrationTest.change(offerId, amount);
        }
    }

    // ---------------------------------------------------------------- HTTP

    JsonNode body(HttpResponse<String> r) {
        return json.readTree(r.body());
    }

    HttpResponse<String> submit(String key, String md) throws Exception {
        HttpResponse<String> r = open("POST", "/open/listing/v1/submissions", key, md);
        assertThat(r.statusCode()).as(r.body()).isEqualTo(201);
        return r;
    }

    HttpResponse<String> open(String method, String path, String key, String markdown) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(uri(path))
                .method(
                        method,
                        markdown == null
                                ? HttpRequest.BodyPublishers.noBody()
                                : HttpRequest.BodyPublishers.ofString(markdown));
        if (key != null) {
            b.header("Authorization", "Bearer " + key);
        }
        if (markdown != null) {
            b.header("Content-Type", "text/markdown");
        }
        return anon.send(b.build(), HttpResponse.BodyHandlers.ofString());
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
