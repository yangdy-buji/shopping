package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.events.product.OfferChangeType;
import com.yuanyuan.events.product.OfferChanged;
import com.yuanyuan.events.product.ProductSubmissionReviewed;
import com.yuanyuan.product.application.listing.ListingImageInspector;
import com.yuanyuan.product.application.listing.ListingImageStore;
import com.yuanyuan.product.domain.listing.ValidationLookups.ImageCheck;
import java.io.InputStream;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 发品协议切片端到端（真实 HTTP，MySQL + Redis 容器；类目与转换端口为本类注册的 @Primary 替身（{@link ListingPortDoubles}），图片检查为本类替身）：
 * 管理后台签发 API Key → 公开规范与类目 → 无 Key / 错 Key / 缺 scope 被拒 → 提交被打回（问题定位到字段与行）→ 幂等与 revision 冲突 →
 * 修正后进入审核且转换端口被调用 → 查询 → 运营按字段驳回 → 吊销后被拒 → 技能包公开下载且校验和一致。
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.flyway.enabled=true", "management.server.port=0"})
@ActiveProfiles({"web", "test"})
class ListingProtocolIntegrationTest {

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

        /** 自带端口替身（@Primary），切片 2 的真实实现合并后仍以替身数据运行。 */
        @Bean
        @Primary
        ListingPortDoubles.InMemoryListingCatalog testListingCatalog() {
            return new ListingPortDoubles.InMemoryListingCatalog();
        }

        @Bean
        @Primary
        ListingPortDoubles.RecordingListingConverter testListingConverter() {
            return new ListingPortDoubles.RecordingListingConverter();
        }

        /** 不访问外网：URL 含 small 的图片过小，其余合格。 */
        @Bean
        @Primary
        ListingImageInspector fakeImageInspector() {
            return new ListingImageInspector() {
                @Override
                public ImageCheck inspectUrl(String url) {
                    return url.contains("small") ? ImageCheck.ok(600, 600, 1.0) : ImageCheck.ok(1600, 1600, 1.0);
                }

                @Override
                public ImageCheck inspectUpload(long sellerId, String uploadId) {
                    return ImageCheck.failed("not found");
                }
            };
        }

        /** 不访问外网与对象存储：转存地址为固定前缀（真实转存见 ListingCatalogIntegrationTest）。 */
        @Bean
        @Primary
        ListingImageStore fakeImageStore() {
            return url -> java.util.Optional.of("https://media.example.test/" + Integer.toHexString(url.hashCode()));
        }
    }

    @LocalServerPort
    int port;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    ListingPortDoubles.RecordingListingConverter converter;

    @Autowired
    TransactionTemplate tx;

    @Autowired
    ApplicationEventPublisher events;

    final JsonMapper json = JsonMapper.builder().build();
    final HttpClient anon = HttpClient.newHttpClient();

    URI uri(String path) {
        return URI.create("http://localhost:" + port + path);
    }

    JsonNode body(HttpResponse<String> r) {
        return json.readTree(r.body());
    }

    HttpResponse<String> open(
            String method, String path, String key, String contentType, String body, Map<String, String> headers)
            throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(uri(path))
                .method(
                        method,
                        body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        if (key != null) {
            b.header("Authorization", "Bearer " + key);
        }
        if (contentType != null) {
            b.header("Content-Type", contentType);
        }
        headers.forEach(b::header);
        return anon.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    HttpResponse<String> submit(String key, String md) throws Exception {
        return open("POST", "/open/listing/v1/submissions", key, "text/markdown", md, Map.of());
    }

    /** 员工浏览器：Cookie + XSRF。 */
    class Admin {
        final CookieManager cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        final HttpClient http = HttpClient.newBuilder().cookieHandler(cookies).build();

        HttpResponse<String> get(String path) throws Exception {
            return http.send(HttpRequest.newBuilder(uri(path)).GET().build(), HttpResponse.BodyHandlers.ofString());
        }

        HttpResponse<String> post(String path, String body) throws Exception {
            if (xsrf() == null) {
                get("/api/admin/v1/session");
            }
            return http.send(
                    HttpRequest.newBuilder(uri(path))
                            .header("Content-Type", "application/json")
                            .header("X-XSRF-TOKEN", xsrf())
                            .POST(
                                    body == null
                                            ? HttpRequest.BodyPublishers.noBody()
                                            : HttpRequest.BodyPublishers.ofString(body))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
        }

        String xsrf() {
            return cookies.getCookieStore().getCookies().stream()
                    .filter(c -> c.getName().equals("XSRF-TOKEN"))
                    .map(java.net.HttpCookie::getValue)
                    .findFirst()
                    .orElse(null);
        }
    }

    Admin loginAdmin() throws Exception {
        Admin a = new Admin();
        JsonNode first = body(a.post(
                "/api/admin/v1/auth/login",
                "{\"email\":\"admin@example.test\",\"password\":\"Test-Admin-Password-1\"}"));
        HttpResponse<String> enrolled = a.post(
                "/api/admin/v1/auth/mfa/enroll",
                "{\"enrollToken\":\"" + first.get("enrollToken").asString() + "\",\"totp\":\""
                        + AccountFlowIntegrationTest.totp(
                                first.get("totpSecret").asString(), 0) + "\"}");
        assertThat(enrolled.statusCode()).as(enrolled.body()).isEqualTo(200);
        return a;
    }

    static String golden() throws Exception {
        try (InputStream in = ListingProtocolIntegrationTest.class.getResourceAsStream("/listing/golden-keyboard.md")) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void agentSubmitsGetsRejectedFixesAndPassesWithApiKey() throws Exception {
        Admin admin = loginAdmin();

        // 签发 API Key（明文只返回一次；库里只存哈希）
        HttpResponse<String> created = admin.post(
                "/api/admin/v1/system/open-api-keys",
                "{\"name\":\"Claude agent\",\"scopes\":[\"listing:read\",\"listing:write\"]}");
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
        String key = body(created).get("plaintextKey").asString();
        String keyId = body(created).get("keyId").asString();
        assertThat(key)
                .startsWith("yy_live_")
                .startsWith(body(created).get("prefix").asString());
        JsonNode reader = body(admin.post(
                "/api/admin/v1/system/open-api-keys", "{\"name\":\"Reader\",\"scopes\":[\"listing:read\"]}"));
        String readOnlyKey = reader.get("plaintextKey").asString();
        String readOnlyKeyId = reader.get("keyId").asString();
        assertThat(jdbc.sql("SELECT key_hash FROM open_api_key WHERE id = ?")
                        .param(Long.parseLong(keyId))
                        .query(String.class)
                        .single())
                .hasSize(64)
                .doesNotContain(key.substring(17));
        assertThat(body(admin.get("/api/admin/v1/system/open-api-keys"))).hasSize(2);
        assertThat(admin.post("/api/admin/v1/system/open-api-keys", "{\"name\":\"Bad\",\"scopes\":[\"orders:write\"]}")
                        .statusCode())
                .isEqualTo(400);

        // 公开：类目搜索与规范（ETag / 304）
        HttpResponse<String> cats =
                open("GET", "/open/listing/v1/categories?query=keyboard", null, null, null, Map.of());
        assertThat(cats.statusCode()).isEqualTo(200);
        assertThat(body(cats).get(0).get("categoryId").asString()).isEqualTo("1203");
        HttpResponse<String> spec = open("GET", "/open/listing/v1/spec?categoryId=1203", null, null, null, Map.of());
        assertThat(spec.statusCode()).as(spec.body()).isEqualTo(200);
        String etag = body(spec).get("etag").asString();
        assertThat(spec.headers().firstValue("ETag")).contains("\"" + etag + "\"");
        assertThat(spec.headers().firstValue("Cache-Control").orElse("")).contains("max-age=600");
        assertThat(body(spec).get("templateMarkdown").asString()).contains("switch_type:");
        // frontmatterSchema 是对象（不必二次解析）；旧的字符串字段保留（已弃用），内容相同
        JsonNode schemaObject = body(spec).get("frontmatterSchema");
        assertThat(schemaObject.isObject()).isTrue();
        assertThat(schemaObject.at("/properties/categoryId/const").asString()).isEqualTo("1203");
        assertThat(body(spec).get("frontmatterJsonSchema").asString()).contains("\"const\":\"1203\"");
        assertThat(open(
                                "GET",
                                "/open/listing/v1/spec?categoryId=1203",
                                null,
                                null,
                                null,
                                Map.of("If-None-Match", "\"" + etag + "\""))
                        .statusCode())
                .isEqualTo(304);
        assertThat(open("GET", "/open/listing/v1/spec?categoryId=424242", null, null, null, Map.of())
                        .statusCode())
                .isEqualTo(404);

        String good = golden().replace("c1203-0000", etag);
        String bad = good.replace("00812345678918", "00812345678919").replaceAll("(?s)## Sources\n.*", "");

        // 无 Key / 错 Key / 缺 scope
        HttpResponse<String> noKey = open("POST", "/open/listing/v1/validate", null, "text/markdown", good, Map.of());
        assertThat(noKey.statusCode()).isEqualTo(401);
        assertThat(body(noKey).get("code").asString()).isEqualTo("OPEN_UNAUTHENTICATED");
        assertThat(open(
                                "POST",
                                "/open/listing/v1/validate",
                                key.substring(0, key.length() - 2) + "xx",
                                "text/markdown",
                                good,
                                Map.of())
                        .statusCode())
                .isEqualTo(401);
        HttpResponse<String> readOnly = submit(readOnlyKey, good);
        assertThat(readOnly.statusCode()).isEqualTo(403);
        assertThat(body(readOnly).get("code").asString()).isEqualTo("OPEN_SCOPE_MISSING");

        // 第 1 版被打回：问题定位到字段路径与行号；记录保留，不调用转换
        HttpResponse<String> r1 = submit(key, bad);
        assertThat(r1.statusCode()).as(r1.body()).isEqualTo(201);
        JsonNode v1 = body(r1);
        assertThat(v1.get("status").asString()).isEqualTo("VALIDATION_FAILED");
        String no1 = v1.get("submissionNo").asString();
        JsonNode gtinIssue = find(v1.get("issues"), "GTIN_CHECKSUM_INVALID");
        assertThat(gtinIssue.get("location").get("kind").asString()).isEqualTo("FRONTMATTER");
        assertThat(gtinIssue.get("location").get("path").asString()).isEqualTo("variants[1].gtin");
        assertThat(gtinIssue.get("location").get("line").asInt()).isEqualTo(17);
        assertThat(find(v1.get("issues"), "SECTION_MISSING")
                        .get("location")
                        .get("section")
                        .asString())
                .isEqualTo("Sources");
        assertThat(converter.requests).isEmpty();
        // 重试同一 revision 返回首次结果；跳号与同号不同内容为版本冲突
        assertThat(body(submit(key, bad)).get("submissionNo").asString()).isEqualTo(no1);
        HttpResponse<String> skipped = submit(key, good.replace("revision: 1", "revision: 3"));
        assertThat(skipped.statusCode()).isEqualTo(409);
        assertThat(body(skipped).get("code").asString()).isEqualTo("LISTING_REVISION_CONFLICT");
        assertThat(body(skipped).get("details").get("expectedRevision").asInt()).isEqualTo(2);
        assertThat(submit(key, good).statusCode()).isEqualTo(409); // revision 1 已用于不同内容

        // dryRun 与 submit 同口径：已提交的同一 revision + 同内容只给 WARNING（等同重试）；同 revision 不同内容才是 ERROR
        JsonNode dryRetry = body(open("POST", "/open/listing/v1/validate", key, "text/markdown", bad, Map.of()));
        JsonNode retryIssue = find(dryRetry.get("issues"), "REVISION_CONFLICT");
        assertThat(retryIssue.get("severity").asString()).isEqualTo("WARNING");
        assertThat(retryIssue.get("message").asString())
                .contains("already submitted")
                .contains(no1);
        JsonNode dryChanged = body(open("POST", "/open/listing/v1/validate", key, "text/markdown", good, Map.of()));
        JsonNode changedIssue = find(dryChanged.get("issues"), "REVISION_CONFLICT");
        assertThat(changedIssue.get("severity").asString()).isEqualTo("ERROR");
        assertThat(changedIssue.get("message").asString()).contains("expected revision 2");
        assertThat(dryChanged.get("passed").asBoolean()).isFalse();

        // dryRun 中 revision 不连续以 Issue 返回（定位到 revision 字段）；submit 的 409 details 带同一 Issue
        JsonNode dryConflict = body(open(
                "POST",
                "/open/listing/v1/validate",
                key,
                "text/markdown",
                good.replace("revision: 1", "revision: 9"),
                Map.of()));
        assertThat(dryConflict.get("passed").asBoolean()).isFalse();
        JsonNode revIssue = find(dryConflict.get("issues"), "REVISION_CONFLICT");
        assertThat(revIssue.get("location").get("path").asString()).isEqualTo("revision");
        assertThat(revIssue.get("location").get("line").asInt()).isEqualTo(5);
        assertThat(revIssue.get("expected").asString()).isEqualTo("2");
        assertThat(find(body(skipped).get("details").get("issues"), "REVISION_CONFLICT")
                        .get("location")
                        .get("path")
                        .asString())
                .isEqualTo("revision");

        // dryRun：修正后的第 2 版通过校验（不落记录）
        String fixed = good.replace("revision: 1", "revision: 2");
        HttpResponse<String> dry = open("POST", "/open/listing/v1/validate", key, "text/markdown", fixed, Map.of());
        assertThat(dry.statusCode()).as(dry.body()).isEqualTo(200);
        assertThat(body(dry).get("passed").asBoolean()).as(dry.body()).isTrue();
        HttpResponse<String> dryJson = open(
                "POST",
                "/open/listing/v1/validate",
                key,
                "application/json",
                json.writeValueAsString(Map.of("markdown", fixed.replace("black-front", "small-front"))),
                Map.of());
        assertThat(find(body(dryJson).get("issues"), "IMAGE_TOO_SMALL")
                        .get("location")
                        .get("path")
                        .asString())
                .isEqualTo("images[0].url");

        // 第 2 版通过同步校验 → IN_REVIEW，转换端口被调用（带 Idempotency-Key，重放返回首次结果）
        Map<String, String> idem = Map.of("Idempotency-Key", "test-key-0001");
        HttpResponse<String> r2 = open("POST", "/open/listing/v1/submissions", key, "text/markdown", fixed, idem);
        assertThat(r2.statusCode()).as(r2.body()).isEqualTo(201);
        JsonNode v2 = body(r2);
        assertThat(v2.get("status").asString()).isEqualTo("IN_REVIEW");
        assertThat(v2.get("revision").asInt()).isEqualTo(2);
        assertThat(v2.get("offers")).hasSize(2);
        assertThat(v2.get("offers").get(0).get("offerId").isString()).isTrue();
        assertThat(v2.get("offers").get(0).get("offerStatus").asString()).isEqualTo("DRAFT");
        String no2 = v2.get("submissionNo").asString();
        assertThat(converter.requests).hasSize(1);
        assertThat(converter.requests.getFirst().submissionNo()).isEqualTo(no2);
        assertThat(converter.requests.getFirst().brandId()).isEqualTo(7L);
        assertThat(converter.requests.getFirst().document().variants().get(1).gtin())
                .isEqualTo("00812345678918");
        assertThat(converter.requests.getFirst().publishIntent()).isFalse();
        HttpResponse<String> replay = open("POST", "/open/listing/v1/submissions", key, "text/markdown", fixed, idem);
        assertThat(body(replay).get("submissionNo").asString()).isEqualTo(no2);
        assertThat(open("POST", "/open/listing/v1/submissions", key, "text/markdown", fixed + "\n", idem)
                        .statusCode())
                .isEqualTo(422);
        assertThat(converter.requests).hasSize(1);

        // 查询
        HttpResponse<String> got =
                open("GET", "/open/listing/v1/submissions/" + no2, readOnlyKey, null, null, Map.of());
        assertThat(got.statusCode()).isEqualTo(200);
        assertThat(body(got).get("status").asString()).isEqualTo("IN_REVIEW");
        JsonNode list =
                body(open("GET", "/open/listing/v1/submissions?externalRef=ACME-K1", key, null, null, Map.of()));
        assertThat(list.get("total").asLong()).isEqualTo(2);
        assertThat(open("GET", "/open/listing/v1/submissions/LS0000", key, null, null, Map.of())
                        .statusCode())
                .isEqualTo(404);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM listing_submission_offer WHERE submission_no = ?")
                        .param(no2)
                        .query(Integer.class)
                        .single())
                .isEqualTo(2);

        // 管理后台：提交记录列表与详情（原文）、表单复用的校验接口、按字段驳回
        JsonNode adminList = body(admin.get("/api/admin/v1/listing/submissions?externalRef=ACME-K1"));
        assertThat(adminList.get("total").asLong()).isEqualTo(2);
        JsonNode detail = body(admin.get("/api/admin/v1/listing/submissions/" + no1));
        assertThat(detail.get("markdown").asString()).isEqualTo(bad);
        assertThat(detail.get("submission").get("clientType").asString()).isEqualTo("API");
        HttpResponse<String> formValidate =
                admin.post("/api/admin/v1/listing/validate", json.writeValueAsString(Map.of("markdown", bad)));
        assertThat(formValidate.statusCode()).as(formValidate.body()).isEqualTo(200);
        assertThat(body(formValidate).get("passed").asBoolean()).isFalse();
        assertThat(admin.post(
                                "/api/admin/v1/listing/submissions/" + no2 + "/reject",
                                "{\"issues\":[{\"code\":\"REVIEW_OTHER\",\"severity\":\"ERROR\",\"location\":{\"kind\":\"FRONTMATTER\"},\"message\":\"x\"}]}")
                        .statusCode())
                .isEqualTo(400);
        HttpResponse<String> rejected = admin.post(
                "/api/admin/v1/listing/submissions/" + no2 + "/reject",
                "{\"issues\":[{\"code\":\"REVIEW_CONTENT_MISMATCH\",\"severity\":\"ERROR\",\"location\":{\"kind\":\"SECTION\",\"section\":\"Key Features\",\"line\":51},"
                        + "\"message\":\"Battery claims don't match the source.\"}]}");
        assertThat(rejected.statusCode()).as(rejected.body()).isEqualTo(200);
        assertThat(body(rejected).get("status").asString()).isEqualTo("REJECTED");
        assertThat(converter.rejected).containsExactly(no2);
        JsonNode afterReject = body(open("GET", "/open/listing/v1/submissions/" + no2, key, null, null, Map.of()));
        assertThat(find(afterReject.get("issues"), "REVIEW_CONTENT_MISMATCH")
                        .get("location")
                        .get("section")
                        .asString())
                .isEqualTo("Key Features");

        // 第 3 版再次提交、撤回
        JsonNode v3 = body(submit(key, good.replace("revision: 1", "revision: 3")));
        assertThat(v3.get("status").asString()).isEqualTo("IN_REVIEW");
        JsonNode withdrawn = body(open(
                "POST",
                "/open/listing/v1/submissions/" + v3.get("submissionNo").asString() + "/withdraw",
                key,
                null,
                null,
                Map.of()));
        assertThat(withdrawn.get("status").asString()).isEqualTo("WITHDRAWN");
        assertThat(converter.withdrawn).contains(v3.get("submissionNo").asString());

        // 第 4 版：有产品提交的不能在提交记录里直接通过；产品审核通过（ProductSubmissionReviewed）→ APPROVED，offer 上架 → PUBLISHED
        JsonNode v4 = body(submit(key, good.replace("revision: 1", "revision: 4")));
        String no4 = v4.get("submissionNo").asString();
        assertThat(admin.post("/api/admin/v1/listing/submissions/" + no4 + "/approve", null)
                        .statusCode())
                .isEqualTo(409);
        long productSubmissionId = jdbc.sql(
                        "SELECT product_submission_id FROM listing_submission WHERE submission_no = ?")
                .param(no4)
                .query(Long.class)
                .single();
        tx.executeWithoutResult(st -> events.publishEvent(new ProductSubmissionReviewed(
                DomainEvent.newEventId(),
                String.valueOf(productSubmissionId),
                Instant.now(),
                productSubmissionId,
                1L,
                true,
                null,
                null)));
        await().atMost(Duration.ofSeconds(10)).until(() -> "APPROVED".equals(status(key, no4)));
        long offerId = Long.parseLong(v4.get("offers").get(0).get("offerId").asString());
        tx.executeWithoutResult(st -> events.publishEvent(new OfferChanged(
                DomainEvent.newEventId(),
                String.valueOf(offerId),
                Instant.now(),
                offerId,
                501L,
                1L,
                OfferChangeType.ON_SHELF,
                "GOODS",
                FulfillmentType.PHYSICAL,
                false,
                Set.of(),
                3)));
        await().atMost(Duration.ofSeconds(10)).until(() -> "PUBLISHED".equals(status(key, no4)));

        // 轮换（重叠期 0：旧 Key 立即失效，新 Key 同 scope 可用）
        HttpResponse<String> rotated =
                admin.post("/api/admin/v1/system/open-api-keys/" + readOnlyKeyId + "/rotate", "{\"overlapHours\":0}");
        assertThat(rotated.statusCode()).as(rotated.body()).isEqualTo(200);
        String newReader = body(rotated).get("plaintextKey").asString();
        assertThat(open("GET", "/open/listing/v1/submissions/" + no2, readOnlyKey, null, null, Map.of())
                        .statusCode())
                .isEqualTo(401);
        assertThat(open("GET", "/open/listing/v1/submissions/" + no2, newReader, null, null, Map.of())
                        .statusCode())
                .isEqualTo(200);
        assertThat(admin.post("/api/admin/v1/system/open-api-keys/" + readOnlyKeyId + "/rotate", null)
                        .statusCode())
                .isEqualTo(409);

        // 吊销后立即被拒；审计
        assertThat(admin.post("/api/admin/v1/system/open-api-keys/" + keyId + "/revoke", null)
                        .statusCode())
                .isEqualTo(204);
        assertThat(open("GET", "/open/listing/v1/submissions/" + no2, key, null, null, Map.of())
                        .statusCode())
                .isEqualTo(401);
        assertThat(jdbc.sql(
                                "SELECT COUNT(*) FROM operation_log WHERE action IN ('open:key:create', 'open:key:revoke', 'open:key:rotate')")
                        .query(Integer.class)
                        .single())
                .isEqualTo(4);
    }

    @Test
    void skillPackIsPublicAndChecksummed() throws Exception {
        HttpResponse<String> skill = open("GET", "/skills/listing/v1/SKILL.md", null, null, null, Map.of());
        assertThat(skill.statusCode()).isEqualTo(200);
        assertThat(skill.body())
                .contains("name: listing-publisher")
                .contains("http://localhost:" + port + "/open/listing/v1/spec");
        assertThat(skill.body()).doesNotContain("<platform-domain>");
        HttpResponse<byte[]> zip = anon.send(
                HttpRequest.newBuilder(uri("/skills/listing/1.1.0/listing-skill.zip"))
                        .build(),
                HttpResponse.BodyHandlers.ofByteArray());
        assertThat(zip.statusCode()).isEqualTo(200);
        assertThat(zip.headers().firstValue("Content-Type").orElse("")).contains("application/zip");
        String sha = HexFormat.of()
                .formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(zip.body()));
        assertThat(open("GET", "/skills/listing/v1/listing-skill.zip.sha256", null, null, null, Map.of())
                        .body())
                .startsWith(sha);
        assertThat(body(open("GET", "/.well-known/agent-skills.json", null, null, null, Map.of()))
                        .get("skills")
                        .get(0)
                        .get("sha256")
                        .asString())
                .isEqualTo(sha);
        assertThat(open("GET", "/skills/listing/latest/reference/issue-codes.md", null, null, null, Map.of())
                        .body())
                .contains("GTIN_CHECKSUM_INVALID");
        assertThat(open("GET", "/llms.txt", null, null, null, Map.of()).body()).contains("/skills/listing/v1/SKILL.md");
        // 经可信网关（测试客户端在回环，属于可信代理网段）：基址仍按 X-Forwarded-Host / Proto 推导，带浏览器看到的端口
        // （staging 9000；迭代 4 #120 TrustedProxyFilter 不改变 scheme / host 推导）
        assertThat(open(
                                "GET",
                                "/llms.txt",
                                null,
                                null,
                                null,
                                Map.of(
                                        "X-Forwarded-For", "172.18.0.1",
                                        "X-Forwarded-Host", "localhost:9000",
                                        "X-Forwarded-Proto", "http"))
                        .body())
                .contains("http://localhost:9000/skills/listing/v1/SKILL.md");
        assertThat(open("GET", "/skills/listing/9.9.9/SKILL.md", null, null, null, Map.of())
                        .statusCode())
                .isEqualTo(404);
    }

    String status(String key, String no) throws Exception {
        return body(open("GET", "/open/listing/v1/submissions/" + no, key, null, null, Map.of()))
                .get("status")
                .asString();
    }

    static JsonNode find(JsonNode issues, String code) {
        for (JsonNode i : issues) {
            if (i.get("code").asString().equals(code)) {
                return i;
            }
        }
        throw new AssertionError("no " + code + " in " + issues);
    }
}
