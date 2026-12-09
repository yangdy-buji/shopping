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
import com.yuanyuan.product.domain.listing.ListingCatalog;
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
import org.springframework.transaction.support.TransactionTemplate;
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
            return SharedMySql.database();
        }

        @Bean
        DataRedisConnectionDetails redis() {
            return SharedContainers.redis();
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
                3,
                null)));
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

    @Autowired
    ListingPortDoubles.InMemoryListingCatalog listingCatalog;

    /**
     * 变更 iteration-5 #793：类目没有默认退货政策时，validate 与 submit 都按同一判定给 FIELD_REQUIRED offer.returnPolicy（提交为
     * VALIDATION_FAILED 记录，不再是裸 400）；写错位置的字段（serviceOptions 写进 offer）在 validate 与 submit 的响应里都是 WARNING。
     */
    @Test
    void returnPolicyWithoutCategoryDefaultAndUnknownFieldsAreProtocolIssues() throws Exception {
        String key = apiKeys.create(1, 1, "Return policy agent", Set.of("listing:read", "listing:write"), null)
                .plaintextKey();
        ListingCatalog.Category k = ListingPortDoubles.InMemoryListingCatalog.KEYBOARDS;
        ListingCatalog.Category noDefault = new ListingCatalog.Category(
                1204,
                "Keyboards (no default)",
                k.path(),
                true,
                true,
                null,
                k.complianceFlags(),
                false,
                k.attributes(),
                false);
        listingCatalog.categories.put(1204L, noDefault);
        JsonNode spec = body(open("GET", "/open/listing/v1/spec?categoryId=1204", null, null, null, Map.of()));
        String md = golden().replace("c1203-0000", spec.get("etag").asString())
                .replace("categoryId: 1203", "categoryId: 1204")
                .replace("externalRef: ACME-K1", "externalRef: NODEF-K1")
                .replace("ACME-K1-BLK", "NODEF-K1-BLK")
                .replace("ACME-K1-WHT", "NODEF-K1-WHT")
                .replace("00812345678901", "00812345679014")
                .replace("00812345678918", "00812345679021");

        JsonNode dry = body(open("POST", "/open/listing/v1/validate", key, "text/markdown", md, Map.of()));
        assertThat(dry.get("passed").asBoolean()).as(dry.toString()).isFalse();
        JsonNode required = find(dry.get("issues"), "FIELD_REQUIRED");
        assertThat(required.get("severity").asString()).isEqualTo("ERROR");
        assertThat(required.get("location").get("path").asString()).isEqualTo("offer.returnPolicy");

        HttpResponse<String> failed = submit(key, md);
        assertThat(failed.statusCode()).as(failed.body()).isEqualTo(201);
        assertThat(body(failed).get("status").asString()).isEqualTo("VALIDATION_FAILED");
        assertThat(find(body(failed).get("issues"), "FIELD_REQUIRED")
                        .get("location")
                        .get("path")
                        .asString())
                .isEqualTo("offer.returnPolicy");

        String fixed = md.replace("revision: 1", "revision: 2")
                .replace(
                        "  deliveryModes: [PLATFORM]\n",
                        "  deliveryModes: [PLATFORM]\n  returnPolicy: { returnable: true, returnDays: 30 }\n"
                                + "  serviceOptions: [{ serviceOfferId: \"88\", mode: OPTIONAL }]\n");
        JsonNode dryFixed = body(open("POST", "/open/listing/v1/validate", key, "text/markdown", fixed, Map.of()));
        assertThat(dryFixed.get("passed").asBoolean()).as(dryFixed.toString()).isTrue();
        JsonNode unknown = find(dryFixed.get("issues"), "FIELD_TYPE");
        assertThat(unknown.get("severity").asString()).isEqualTo("WARNING");
        assertThat(unknown.get("location").get("path").asString()).isEqualTo("offer.serviceOptions");
        HttpResponse<String> ok = submit(key, fixed);
        assertThat(ok.statusCode()).as(ok.body()).isEqualTo(201);
        assertThat(body(ok).get("status").asString()).isEqualTo("IN_REVIEW");
        assertThat(find(body(ok).get("issues"), "FIELD_TYPE")
                        .get("location")
                        .get("path")
                        .asString())
                .isEqualTo("offer.serviceOptions");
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
                HttpRequest.newBuilder(uri("/skills/listing/1.7.0/listing-skill.zip"))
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

    // ---------------------------------------------------------------- MCP（变更 iteration-5 #60–#62）

    @Autowired
    com.yuanyuan.user.api.OpenApiKeyApi apiKeys;

    @Autowired
    org.springframework.data.redis.core.StringRedisTemplate redis;

    HttpResponse<String> mcp(String key, String body, Map<String, String> headers) throws Exception {
        Map<String, String> h = new java.util.HashMap<>(headers);
        h.putIfAbsent("Accept", "application/json, text/event-stream");
        return open("POST", "/mcp", key, "application/json", body, h);
    }

    JsonNode mcpCall(String key, int id, String tool, Map<String, Object> args) throws Exception {
        HttpResponse<String> r = mcp(
                key,
                json.writeValueAsString(Map.of(
                        "jsonrpc",
                        "2.0",
                        "id",
                        id,
                        "method",
                        "tools/call",
                        "params",
                        Map.of("name", tool, "arguments", args))),
                Map.of("MCP-Protocol-Version", "2025-06-18"));
        assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
        JsonNode b = body(r);
        assertThat(b.get("jsonrpc").asString()).isEqualTo("2.0");
        assertThat(b.get("id").asInt()).isEqualTo(id);
        return b;
    }

    /**
     * 请求体上限（全局 review，变更 iteration-5 #855）：略超 256 KB 的文档仍由发品协议返回 LISTING_DOCUMENT_TOO_LARGE；
     * 超过传输层上限（缺省 1 MiB）的请求体不读进内存，声明了长度与分块传输都直接 413。
     */
    @Test
    void oversizedBodiesAreRejectedBeforeTheyAreRead() throws Exception {
        String key = apiKeys.create(1, 1, "Size agent", Set.of("listing:write"), null)
                .plaintextKey();
        String doc = "x".repeat(256 * 1024 + 1);
        HttpResponse<String> business = open("POST", "/open/listing/v1/validate", key, "text/markdown", doc, Map.of());
        assertThat(body(business).get("code").asString()).as(business.body()).isEqualTo("LISTING_DOCUMENT_TOO_LARGE");

        String huge = "x".repeat(1024 * 1024 + 1);
        HttpResponse<String> declared = open("POST", "/open/listing/v1/validate", key, "text/markdown", huge, Map.of());
        assertThat(declared.statusCode()).isEqualTo(413);
        assertThat(body(declared).get("code").asString()).isEqualTo("COMMON_INVALID_ARGUMENT");

        HttpResponse<String> chunked = anon.send(
                HttpRequest.newBuilder(uri("/open/listing/v1/validate"))
                        .header("Authorization", "Bearer " + key)
                        .header("Content-Type", "text/markdown")
                        .POST(HttpRequest.BodyPublishers.fromPublisher(HttpRequest.BodyPublishers.ofString(huge)))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(chunked.statusCode()).isEqualTo(413);
    }

    /**
     * MCP 协议级：无 Key 401 + 质询头、initialize 版本协商、通知 202、GET 405、tools/list 带 inputSchema、类目与规范、
     * 只读 Key 写工具返回 isError（OPEN_SCOPE_MISSING）、validate → submit（clientType = MCP 落库）→ status → list → withdraw、
     * 上传参数、限频以工具错误返回、未知方法 / 工具 / 参数缺失为 JSON-RPC 错误、跨站 Origin 403、不支持的协议版本 400。
     */
    @Test
    void mcpServerExposesTheSameProtocolWithPerToolScopes() throws Exception {
        String key = apiKeys.create(1, 1, "MCP agent", Set.of("listing:read", "listing:write"), null)
                .plaintextKey();
        String readOnly =
                apiKeys.create(1, 1, "MCP reader", Set.of("listing:read"), null).plaintextKey();
        String init =
                "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"protocolVersion\":\"2025-06-18\","
                        + "\"capabilities\":{},\"clientInfo\":{\"name\":\"test\",\"version\":\"1\"}}}";

        // 鉴权与传输
        HttpResponse<String> anonymous = mcp(null, init, Map.of());
        assertThat(anonymous.statusCode()).isEqualTo(401);
        assertThat(anonymous.headers().firstValue("WWW-Authenticate").orElse(""))
                .startsWith("Bearer");
        assertThat(body(anonymous).get("code").asString()).isEqualTo("OPEN_UNAUTHENTICATED");
        HttpResponse<String> initialized = mcp(key, init, Map.of());
        assertThat(initialized.statusCode()).as(initialized.body()).isEqualTo(200);
        assertThat(initialized.headers().firstValue("Mcp-Session-Id")).isEmpty();
        JsonNode initResult = body(initialized).get("result");
        assertThat(initResult.get("protocolVersion").asString()).isEqualTo("2025-06-18");
        assertThat(initResult.at("/capabilities/tools").isObject()).isTrue();
        assertThat(initResult.at("/serverInfo/version").asString()).isEqualTo("1.7.0");
        assertThat(body(mcp(key, init.replace("2025-06-18", "1999-01-01"), Map.of()))
                        .at("/result/protocolVersion")
                        .asString())
                .isEqualTo("2025-11-25");
        assertThat(mcp(key, "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}", Map.of())
                        .statusCode())
                .isEqualTo(202);
        assertThat(open("GET", "/mcp", key, null, null, Map.of("Accept", "text/event-stream"))
                        .statusCode())
                .isEqualTo(405);
        assertThat(mcp(key, init, Map.of("MCP-Protocol-Version", "1999-01-01")).statusCode())
                .isEqualTo(400);
        assertThat(mcp(key, init, Map.of("Origin", "https://evil.example")).statusCode())
                .isEqualTo(403);
        assertThat(body(mcp(key, "{not json", Map.of())).at("/error/code").asInt())
                .isEqualTo(-32700);
        assertThat(body(mcp(key, "{\"jsonrpc\":\"2.0\",\"id\":9,\"method\":\"resources/list\"}", Map.of()))
                        .at("/error/code")
                        .asInt())
                .isEqualTo(-32601);
        assertThat(body(mcp(key, "{\"jsonrpc\":\"2.0\",\"id\":\"p\",\"method\":\"ping\"}", Map.of()))
                        .get("result")
                        .isObject())
                .isTrue();

        // tools/list：设计列出的 7 个工具 + withdraw_listing，每个带 inputSchema
        JsonNode list = body(mcp(key, "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}", Map.of()))
                .at("/result/tools");
        java.util.List<String> names = new java.util.ArrayList<>();
        list.forEach(t -> {
            names.add(t.get("name").asString());
            assertThat(t.at("/inputSchema/type").asString()).isEqualTo("object");
        });
        assertThat(names)
                .containsExactlyInAnyOrder(
                        "search_categories",
                        "get_listing_spec",
                        "validate_listing",
                        "submit_listing",
                        "get_listing_status",
                        "list_listing_submissions",
                        "withdraw_listing",
                        "upload_listing_image");

        // 类目与规范（只读 Key 也可用）
        JsonNode cats = mcpCall(readOnly, 3, "search_categories", Map.of("query", "keyboard"));
        assertThat(cats.at("/result/isError").asBoolean()).isFalse();
        assertThat(cats.at("/result/structuredContent/categories/0/categoryId").asString())
                .isEqualTo("1203");
        assertThat(cats.at("/result/content/0/type").asString()).isEqualTo("text");
        JsonNode spec = mcpCall(readOnly, 4, "get_listing_spec", Map.of("categoryId", "1203"));
        String etag = spec.at("/result/structuredContent/etag").asString();
        assertThat(spec.at("/result/structuredContent/templateMarkdown").asString())
                .contains("switch_type:");
        assertThat(mcpCall(readOnly, 5, "get_listing_spec", Map.of("categoryId", "1203", "ifNoneMatch", etag))
                        .at("/result/structuredContent/notModified")
                        .asBoolean())
                .isTrue();
        assertThat(mcpCall(key, 6, "get_listing_spec", Map.of())
                        .at("/error/code")
                        .asInt())
                .isEqualTo(-32602);
        assertThat(mcpCall(key, 7, "no_such_tool", Map.of()).at("/error/code").asInt())
                .isEqualTo(-32602);

        String doc = golden().replace("c1203-0000", etag)
                .replace("externalRef: ACME-K1", "externalRef: MCP-K1")
                .replace("ACME-K1-", "MCP-K1-");
        try {
            // 只读 Key 调写工具：工具结果 isError，带 requiredScopes
            JsonNode denied = mcpCall(readOnly, 8, "submit_listing", Map.of("markdown", doc));
            assertThat(denied.at("/result/isError").asBoolean()).isTrue();
            assertThat(denied.at("/result/structuredContent/code").asString()).isEqualTo("OPEN_SCOPE_MISSING");
            assertThat(denied.at("/result/structuredContent/details/requiredScopes/0")
                            .asString())
                    .isEqualTo("listing:write");

            // validate → submit → status → list（与开放接口同一校验器；client_type = MCP）
            JsonNode badDry = mcpCall(
                    key, 10, "validate_listing", Map.of("markdown", doc.replace("00812345678918", "00812345678919")));
            assertThat(badDry.at("/result/structuredContent/passed").asBoolean())
                    .isFalse();
            assertThat(find(badDry.at("/result/structuredContent/issues"), "GTIN_CHECKSUM_INVALID")
                            .at("/location/path")
                            .asString())
                    .isEqualTo("variants[1].gtin");
            JsonNode goodDry = mcpCall(key, 11, "validate_listing", Map.of("markdown", doc));
            assertThat(goodDry.at("/result/structuredContent/passed").asBoolean())
                    .as(goodDry.toString())
                    .isTrue();
            JsonNode submitted =
                    mcpCall(key, 12, "submit_listing", Map.of("markdown", doc, "idempotencyKey", "mcp-test-key-0001"));
            assertThat(submitted.at("/result/isError").asBoolean())
                    .as(submitted.toString())
                    .isFalse();
            String no = submitted.at("/result/structuredContent/submissionNo").asString();
            assertThat(submitted.at("/result/structuredContent/status").asString())
                    .isEqualTo("IN_REVIEW");
            assertThat(jdbc.sql("SELECT client_type FROM listing_submission WHERE submission_no = ?")
                            .param(no)
                            .query(String.class)
                            .single())
                    .isEqualTo("MCP");
            assertThat(mcpCall(
                                    key,
                                    13,
                                    "submit_listing",
                                    Map.of("markdown", doc, "idempotencyKey", "mcp-test-key-0001"))
                            .at("/result/structuredContent/submissionNo")
                            .asString())
                    .isEqualTo(no);
            assertThat(mcpCall(readOnly, 14, "get_listing_status", Map.of("submissionNo", no))
                            .at("/result/structuredContent/status")
                            .asString())
                    .isEqualTo("IN_REVIEW");
            JsonNode page = mcpCall(readOnly, 15, "list_listing_submissions", Map.of("externalRef", "MCP-K1"));
            assertThat(page.at("/result/structuredContent/total").asLong()).isEqualTo(1);
            JsonNode conflict =
                    mcpCall(key, 16, "submit_listing", Map.of("markdown", doc.replace("revision: 1", "revision: 3")));
            assertThat(conflict.at("/result/isError").asBoolean()).isTrue();
            assertThat(conflict.at("/result/structuredContent/code").asString()).isEqualTo("LISTING_REVISION_CONFLICT");
            assertThat(conflict.at("/result/structuredContent/details/expectedRevision")
                            .asInt())
                    .isEqualTo(2);
            assertThat(mcpCall(key, 17, "get_listing_status", Map.of("submissionNo", "LS0000"))
                            .at("/result/isError")
                            .asBoolean())
                    .isTrue();
            assertThat(mcpCall(key, 18, "withdraw_listing", Map.of("submissionNo", no))
                            .at("/result/structuredContent/status")
                            .asString())
                    .isEqualTo("WITHDRAWN");
        } finally {
            converter.requests.clear();
        }

        // 图片上传：不支持的格式为业务错误（工具结果），参数类型非法为 -32602
        assertThat(mcpCall(key, 20, "upload_listing_image", Map.of("contentType", "image/gif", "contentLength", 1000))
                        .at("/result/isError")
                        .asBoolean())
                .isTrue();
        assertThat(mcpCall(key, 21, "upload_listing_image", Map.of("contentType", "image/png", "contentLength", "abc"))
                        .at("/error/code")
                        .asInt())
                .isEqualTo(-32602);

        // 限频：validate 档位超限以工具错误返回（retryAfterSeconds）
        long minute = Instant.now().getEpochSecond() / 60;
        for (long m = minute; m <= minute + 1; m++) {
            redis.opsForValue().set("open:rl:validate:1:m" + m, "100000", Duration.ofMinutes(3));
        }
        try {
            JsonNode limited = mcpCall(key, 23, "validate_listing", Map.of("markdown", doc));
            assertThat(limited.at("/result/isError").asBoolean()).isTrue();
            assertThat(limited.at("/result/structuredContent/code").asString()).isEqualTo("OPEN_RATE_LIMITED");
            assertThat(limited.at("/result/structuredContent/details/retryAfterSeconds")
                            .asInt())
                    .isPositive();
        } finally {
            for (long m = minute; m <= minute + 1; m++) {
                redis.delete("open:rl:validate:1:m" + m);
            }
        }

        // 发现文件：MCP 可用
        JsonNode discovery = body(open("GET", "/.well-known/agent-skills.json", null, null, null, Map.of()));
        assertThat(discovery.at("/mcp/available").asBoolean()).isTrue();
        assertThat(discovery.at("/mcp/url").asString()).endsWith("/mcp");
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
