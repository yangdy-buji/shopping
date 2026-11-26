package com.yuanyuan.app.b2b;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.SharedContainers;
import com.yuanyuan.SharedMySql;
import com.yuanyuan.product.api.CatalogAdminApi;
import com.yuanyuan.product.api.DataSource;
import com.yuanyuan.product.api.ProductType;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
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
 * B2B 步 1 T4：后台接口（真实 HTTP + 权限 + 审计 + 入口幂等）。
 * 业务员（预置角色 32，只有 b2b:listing）、主管（33，另有 b2b:kb、b2b:publish）、客服（4，没有任何 b2b 权限）。
 * 发布走 HTTP 本身就是对“外层事务里先读会拿到旧快照”的回归：审计包装在事务里第一件事就是调用发布。
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.flyway.enabled=true",
            "management.server.port=0",
            // 站点发布（T5）：配好但不可达——web 角色只判断可用，不做外部 IO
            "shop.b2b.site-storage.endpoint=http://127.0.0.1:1",
            "shop.b2b.site-storage.prefix=it/",
            "shop.b2b.site-storage.access-key=test-ak",
            "shop.b2b.site-storage.secret-key=test-sk",
            "shop.b2b.site-url=http://127.0.0.1:1",
            "shop.channel.site-deploy.hooks.voyageseek=http://127.0.0.1:1/deploy_hooks/http-test-secret"
        })
@ActiveProfiles({"web", "test"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class B2bAdminHttpIntegrationTest {

    static final String B2B = "/api/admin/v1/b2b";
    static final String ROLE_SALES = "32";
    static final String ROLE_LEAD = "33";
    static final String ROLE_CS = "4";
    static final String COVER = "product/2026/11/cover.webp";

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
    JsonMapper json;

    @Autowired
    CatalogAdminApi catalog;

    @Autowired
    org.springframework.context.MessageSource messages;

    @Autowired
    com.yuanyuan.config.application.DbFeatureFlags flags;

    Browser admin;
    Browser sales;
    Browser lead;
    Browser cs;
    long leaf;

    @BeforeAll
    void setUp() throws Exception {
        admin = new Browser();
        enroll(admin, "admin@example.test", "Test-Admin-Password-1");
        sales = signIn(created(ROLE_SALES, "sales"));
        lead = signIn(created(ROLE_LEAD, "lead"));
        cs = signIn(created(ROLE_CS, "cs"));
        String tag = uid();
        long root = catalog.saveCategory(new CatalogAdminApi.SaveCategoryCommand(
                null, 0, "B2B Http Root " + tag, 1, null, null, null, List.of(), null, null));
        leaf = catalog.saveCategory(new CatalogAdminApi.SaveCategoryCommand(
                null, root, "B2B Http Leaf " + tag, 1, null, null, null, List.of(), null, null));
    }

    // ---------------------------------------------------------------- 权限

    @Test
    void accountsWithoutThePermissionsGet403() throws Exception {
        for (String path : List.of("/categories", "/listings", "/listings/1", "/listings/1/check", "/kb", "/kb/1")) {
            assertThat(cs.get(B2B + path).statusCode()).as(path).isEqualTo(403);
        }
        assertThat(cs.send("POST", B2B + "/categories", "{}").statusCode()).isEqualTo(403);
        assertThat(cs.send("POST", B2B + "/listings/1/publish", "{\"version\":0}")
                        .statusCode())
                .isEqualTo(403);
        assertThat(cs.send("POST", B2B + "/media/uploads", upload()).statusCode())
                .isEqualTo(403);
        // 业务员（只有 b2b:listing）能读知识库，不能写
        assertThat(sales.get(B2B + "/kb").statusCode()).isEqualTo(200);
        assertThat(sales.send("POST", B2B + "/kb", kb("k-" + uid(), "T", "标题")).statusCode())
                .isEqualTo(403);
        assertThat(sales.send("POST", B2B + "/kb/1/publish", "").statusCode()).isEqualTo(403);
        assertThat(sales.send("POST", B2B + "/kb/1/enabled", "{\"enabled\":false}")
                        .statusCode())
                .isEqualTo(403);
        // 主管（b2b:kb 无 b2b:listing 的情形由业务员 / 主管组合覆盖）
        assertThat(lead.get(B2B + "/kb").statusCode()).isEqualTo(200);
    }

    @Test
    void mediaUploadDoesNotNeedProductOfferPermission() throws Exception {
        // 产品库原接口要 product:offer，业务员 403；这里按 b2b:listing 放行
        assertThat(sales.send("POST", "/api/admin/v1/product-library/media/uploads", upload())
                        .statusCode())
                .isEqualTo(403);
        HttpResponse<String> r = sales.send("POST", B2B + "/media/uploads", upload());
        JsonNode t = body(r);
        assertThat(t.get("objectKey").asString()).isNotBlank();
        assertThat(t.get("putUrl").asString()).isNotBlank();
        assertThat(sales.send("POST", B2B + "/media/uploads", "{\"fileName\":\"\",\"contentType\":\"\"}")
                        .statusCode())
                .isEqualTo(400);
    }

    // ---------------------------------------------------------------- 站点发布

    @Test
    void sitePublishRequestRollbackStatusAndRuns() throws Exception {
        // 业务员没有 b2b:publish
        for (String path : List.of("/publish/status", "/publish/runs")) {
            assertThat(sales.get(B2B + path).statusCode()).as(path).isEqualTo(403);
        }
        assertThat(sales.send("POST", B2B + "/publish", "").statusCode()).isEqualTo(403);
        assertThat(sales.send("POST", B2B + "/publish/rollback", "{\"catalogVersion\":\"x\"}")
                        .statusCode())
                .isEqualTo(403);
        // 开关默认关
        JsonNode off = body(lead.get(B2B + "/publish/status"));
        assertThat(off.get("enabled").asBoolean()).isFalse();
        assertThat(off.get("configured").asBoolean()).isTrue();
        assertError(lead.send("POST", B2B + "/publish", ""), 503, "B2B_PUBLISH_DISABLED");
        assertThat(audits("b2b:site-publish")).isZero();
        jdbc.sql("UPDATE feature_flag SET enabled = 1 WHERE flag_key = 'b2b.site-publish'")
                .update();
        flags.invalidate();

        String key = UUID.randomUUID().toString();
        String runId = body(lead.send("POST", B2B + "/publish", "", "Idempotency-Key", key))
                .get("runId")
                .asString();
        assertThat(body(lead.send("POST", B2B + "/publish", "", "Idempotency-Key", key))
                        .get("runId")
                        .asString())
                .isEqualTo(runId);
        assertThat(audits("b2b:site-publish")).isEqualTo(1);
        assertError(lead.send("POST", B2B + "/publish", ""), 409, "B2B_PUBLISH_RUNNING");
        assertError(
                lead.send("POST", B2B + "/publish/rollback", "{\"catalogVersion\":\"20260101T000000Z-00000000\"}"),
                409,
                "B2B_PUBLISH_RUNNING");
        assertThat(lead.send("POST", B2B + "/publish/rollback", "{\"catalogVersion\":\" \"}")
                        .statusCode())
                .isEqualTo(400);

        assertThat(lead.send("POST", B2B + "/publish/rollback", "{\"catalogVersion\":\"latest\"}")
                        .statusCode())
                .isEqualTo(400);

        // 没有 worker：把它当作已上线，再回滚
        String version = "20261124T000000Z-0a1b2c3d";
        jdbc.sql("UPDATE b2b_publish_run SET status = 'LIVE', snapshot_version = ?, live_at = UTC_TIMESTAMP(3)"
                        + " WHERE id = ?")
                .params(version, Long.parseLong(runId))
                .update();
        assertError(
                lead.send("POST", B2B + "/publish/rollback", "{\"catalogVersion\":\"20260101T000000Z-00000000\"}"),
                404,
                "B2B_NOT_FOUND");
        String rollback = body(lead.send("POST", B2B + "/publish/rollback", "{\"catalogVersion\":\"" + version + "\"}"))
                .get("runId")
                .asString();
        assertThat(audits("b2b:site-rollback")).isEqualTo(1);
        JsonNode runs = body(lead.get(B2B + "/publish/runs"));
        assertThat(runs.get("total").asInt()).isEqualTo(2);
        JsonNode newest = runs.get("items").get(0);
        assertThat(newest.get("id").asString()).isEqualTo(rollback);
        assertThat(newest.get("trigger").asString()).isEqualTo("ROLLBACK");
        assertThat(newest.get("status").asString()).isEqualTo("BUILDING");
        assertThat(newest.get("catalogVersion").asString()).isEqualTo(version);
        assertThat(newest.get("triggerBy").asString()).isNotBlank();
        HttpResponse<String> status = lead.get(B2B + "/publish/status");
        assertThat(body(status).get("liveVersion").asString()).isEqualTo(version);
        assertThat(body(status).get("current").get("id").asString()).isEqualTo(rollback);
        assertThat(body(status).get("rolledBack").asBoolean()).isFalse();
        assertThat(status.body()).doesNotContain("http-test-secret").doesNotContain("test-sk");
    }

    /** 站点跳转（b2b-#42）：b2b:publish；增删查、校验原因、幂等与审计。 */
    @Test
    void siteRedirectsNeedPublishPermissionAndAreAudited() throws Exception {
        assertThat(sales.get(B2B + "/redirects").statusCode()).isEqualTo(403);
        assertThat(sales.send("POST", B2B + "/redirects", "{\"fromPath\":\"/a\",\"toPath\":\"/b\"}")
                        .statusCode())
                .isEqualTo(403);
        assertThat(sales.send("DELETE", B2B + "/redirects/1", "").statusCode()).isEqualTo(403);
        long creates = audits("b2b:redirect-create");
        String from = "/http-" + uid();
        String req = "{\"fromPath\":\"" + from + "\",\"toPath\":\"/product-catalog#gifts\"}";
        String key = UUID.randomUUID().toString();
        JsonNode r = body(lead.send("POST", B2B + "/redirects", req, "Idempotency-Key", key));
        assertThat(r.get("fromPath").asString()).isEqualTo(from);
        assertThat(r.get("kind").asString()).isEqualTo("MANUAL");
        assertThat(body(lead.send("POST", B2B + "/redirects", req, "Idempotency-Key", key))
                        .get("id")
                        .asString())
                .isEqualTo(r.get("id").asString());
        assertThat(audits("b2b:redirect-create")).isEqualTo(creates + 1);
        assertError(lead.send("POST", B2B + "/redirects", req), 409, "B2B_REDIRECT_TAKEN");
        assertError(
                lead.send(
                        "POST", B2B + "/redirects", "{\"fromPath\":\"/x-" + uid() + "\",\"toPath\":\"" + from + "\"}"),
                422,
                "B2B_REDIRECT_LOOP");
        assertError(
                lead.send("POST", B2B + "/redirects", "{\"fromPath\":\"x\",\"toPath\":\"/b\"}"),
                400,
                "B2B_REDIRECT_INVALID");
        assertThat(lead.send("POST", B2B + "/redirects", "{\"fromPath\":\" \",\"toPath\":\"/b\"}")
                        .statusCode())
                .isEqualTo(400);
        boolean listed = false;
        for (JsonNode n : body(lead.get(B2B + "/redirects"))) {
            listed |= n.get("fromPath").asString().equals(from);
        }
        assertThat(listed).isTrue();
        String id = r.get("id").asString();
        assertThat(lead.send("DELETE", B2B + "/redirects/" + id, "").statusCode())
                .isEqualTo(200);
        assertThat(audits("b2b:redirect-delete")).isPositive();
        assertError(lead.send("DELETE", B2B + "/redirects/" + id, ""), 404, "B2B_NOT_FOUND");
    }

    // ---------------------------------------------------------------- 类目

    @Test
    void categoryLifecycleWritesAuditAndReplaysIdempotently() throws Exception {
        long saves = audits("b2b:category-save");
        long enabledAudits = audits("b2b:category-enabled");
        String key = UUID.randomUUID().toString();
        String req = json.writeValueAsString(category("c-" + uid(), "Pins", "徽章"));
        JsonNode c = body(sales.send("POST", B2B + "/categories", req, "Idempotency-Key", key));
        String id = c.get("id").asString();
        assertThat(c.get("version").asInt()).isZero();
        assertThat(c.get("enabled").asBoolean()).isTrue();
        assertThat(c.get("name").get("zh").asString()).isEqualTo("徽章");
        // 同 Key 重放：同一个结果，不重复建、不重复记审计
        JsonNode again = body(sales.send("POST", B2B + "/categories", req, "Idempotency-Key", key));
        assertThat(again.get("id").asString()).isEqualTo(id);
        assertThat(audits("b2b:category-save")).isEqualTo(saves + 1);
        // 同 Key 不同请求体：422
        assertThat(sales.send(
                                "POST",
                                B2B + "/categories",
                                json.writeValueAsString(category("c-" + uid(), "Other", "其他")),
                                "Idempotency-Key",
                                key)
                        .statusCode())
                .isEqualTo(422);

        Map<String, Object> edit = category(c.get("slug").asString(), "Pins 2", "徽章二");
        edit.put("version", 0);
        JsonNode updated = body(sales.send("PUT", B2B + "/categories/" + id, json.writeValueAsString(edit)));
        assertThat(updated.get("version").asInt()).isEqualTo(1);
        assertThat(updated.get("name").get("en").asString()).isEqualTo("Pins 2");
        assertThat(audits("b2b:category-save")).isEqualTo(saves + 2);
        // 过期版本冲突
        assertError(sales.send("PUT", B2B + "/categories/" + id, json.writeValueAsString(edit)), 409, "B2B_CONFLICT");

        JsonNode off = body(sales.send(
                "POST",
                B2B + "/categories/" + id + "/enabled",
                "{\"enabled\":false,\"version\":" + updated.get("version") + "}"));
        assertThat(off.get("enabled").asBoolean()).isFalse();
        assertThat(audits("b2b:category-enabled")).isEqualTo(enabledAudits + 1);

        boolean listed = false;
        for (JsonNode n : body(sales.get(B2B + "/categories"))) {
            listed |= n.get("id").asString().equals(id);
        }
        assertThat(listed).isTrue();

        assertError(
                sales.send("PUT", B2B + "/categories/999999999", json.writeValueAsString(edit)), 404, "B2B_NOT_FOUND");
        assertError(
                sales.send("POST", B2B + "/categories/999999999/enabled", "{\"enabled\":false,\"version\":0}"),
                404,
                "B2B_NOT_FOUND");
        assertThat(sales.send("PUT", B2B + "/categories/abc", json.writeValueAsString(edit))
                        .statusCode())
                .isEqualTo(404);

        // 长度：名称 ≤80、简介 ≤300
        assertThat(sales.send(
                                "POST",
                                B2B + "/categories",
                                json.writeValueAsString(category("c-" + uid(), "N".repeat(81), "徽章")))
                        .statusCode())
                .isEqualTo(400);
        Map<String, Object> longIntro = category("c-" + uid(), "Pins", "徽章");
        longIntro.put("intro", bi("I".repeat(301), "简"));
        assertThat(sales.send("POST", B2B + "/categories", json.writeValueAsString(longIntro))
                        .statusCode())
                .isEqualTo(400);
    }

    // ---------------------------------------------------------------- 展示内容

    @Test
    void listingFlowPublishUnpublishWithLocalizedReasons() throws Exception {
        String catId = newCategory();
        long[] p = newProduct();
        long saves = audits("b2b:listing-save");
        long publishes = audits("b2b:listing-publish");
        long unpublishes = audits("b2b:listing-unpublish");

        // 只有英文标题、没图：草稿可存，不能发布
        Map<String, Object> draft =
                listing(p, catId, "R-" + uid(), "l-" + uid(), content("Only English", ""), List.of());
        String key = UUID.randomUUID().toString();
        JsonNode created =
                body(sales.send("POST", B2B + "/listings", json.writeValueAsString(draft), "Idempotency-Key", key));
        String id = created.get("id").asString();
        assertThat(created.get("status").asString()).isEqualTo("DRAFT");
        assertThat(created.get("productIds").get(0).asString()).isEqualTo(String.valueOf(p[1]));
        assertThat(body(sales.send("POST", B2B + "/listings", json.writeValueAsString(draft), "Idempotency-Key", key))
                        .get("id")
                        .asString())
                .isEqualTo(id);
        assertThat(audits("b2b:listing-save")).isEqualTo(saves + 1);

        JsonNode check = body(sales.get(B2B + "/listings/" + id + "/check", "Accept-Language", "zh-CN"));
        assertThat(check.get("ok").asBoolean()).isFalse();
        String titleKey = check.get("reasons").get(0).get("key").asString();
        assertThat(check.get("reasons").get(0).get("text").asString())
                .isEqualTo(messages.getMessage(titleKey, null, java.util.Locale.SIMPLIFIED_CHINESE))
                .contains("标题");
        assertThat(body(sales.get(B2B + "/listings/" + id + "/check", "Accept-Language", "en-US"))
                        .get("reasons")
                        .get(0)
                        .get("text")
                        .asString())
                .isEqualTo(messages.getMessage(titleKey, null, java.util.Locale.US));

        HttpResponse<String> rejected =
                sales.send("POST", B2B + "/listings/" + id + "/publish", "{\"version\":0}", "Accept-Language", "zh-CN");
        assertError(rejected, 422, "B2B_LISTING_NOT_PUBLISHABLE");
        JsonNode reasons = json.readTree(rejected.body()).get("details").get("reasons");
        assertThat(reasons.get(0).get("key").asString()).isEqualTo(titleKey);
        assertThat(reasons.get(0).get("text").asString()).contains("标题");
        assertThat(audits("b2b:listing-publish")).isEqualTo(publishes);

        // 补全内容与图片后发布（HTTP 上走 同事务审计 + 先锁后读，不能因外层事务旧快照冲突）
        Map<String, Object> full = listing(
                p, catId, (String) draft.get("refNo"), (String) draft.get("slug"), content("Pins", "徽章"), images(2));
        full.put("version", 0);
        JsonNode saved = body(sales.send("PUT", B2B + "/listings/" + id, json.writeValueAsString(full)));
        assertThat(saved.get("version").asInt()).isEqualTo(1);
        assertThat(body(sales.get(B2B + "/listings/" + id + "/check")).get("ok").asBoolean())
                .isTrue();

        String pubKey = UUID.randomUUID().toString();
        JsonNode published = body(
                sales.send("POST", B2B + "/listings/" + id + "/publish", "{\"version\":1}", "Idempotency-Key", pubKey));
        assertThat(published.get("status").asString()).isEqualTo("PUBLISHED");
        assertThat(published.get("firstPublishedAt").isNull()).isFalse();
        assertThat(audits("b2b:listing-publish")).isEqualTo(publishes + 1);
        JsonNode replay = body(
                sales.send("POST", B2B + "/listings/" + id + "/publish", "{\"version\":1}", "Idempotency-Key", pubKey));
        assertThat(replay.get("status").asString()).isEqualTo("PUBLISHED");
        assertThat(audits("b2b:listing-publish")).isEqualTo(publishes + 1);

        // 下架：原因必填
        int v = published.get("version").asInt();
        assertThat(sales.send("POST", B2B + "/listings/" + id + "/unpublish", "{\"version\":" + v + ",\"reason\":\"\"}")
                        .statusCode())
                .isEqualTo(400);
        JsonNode off = body(sales.send(
                "POST", B2B + "/listings/" + id + "/unpublish", "{\"version\":" + v + ",\"reason\":\"SEASON_END\"}"));
        assertThat(off.get("status").asString()).isEqualTo("UNPUBLISHED");
        assertThat(off.get("unpublishReason").asString()).isEqualTo("SEASON_END");
        assertThat(audits("b2b:listing-unpublish")).isEqualTo(unpublishes + 1);

        // 列表、详情、未知 id
        JsonNode page = body(sales.get(B2B + "/listings?categoryId=" + catId + "&status=UNPUBLISHED&keyword=Pins"));
        assertThat(page.get("total").asLong()).isEqualTo(1);
        assertThat(page.get("items").get(0).get("id").asString()).isEqualTo(id);
        assertError(sales.get(B2B + "/listings/999999999"), 404, "B2B_NOT_FOUND");
        assertError(sales.get(B2B + "/listings/999999999/check"), 404, "B2B_NOT_FOUND");
        assertError(sales.send("POST", B2B + "/listings/999999999/publish", "{\"version\":0}"), 404, "B2B_NOT_FOUND");
    }

    @Test
    void readDtosCarryDisplayUrlsForImagesAndCoversButRequestsIgnoreThem() throws Exception {
        // 类目封面：读侧带 coverUrl（公开地址 + key），请求体里的 coverUrl 被忽略
        Map<String, Object> cat = category("u-" + uid(), "Urls", "地址");
        cat.put("coverUrl", "https://evil.example/x.png");
        JsonNode c = body(sales.send("POST", B2B + "/categories", json.writeValueAsString(cat)));
        assertThat(c.get("coverUrl").asString()).endsWith(COVER).doesNotContain("evil.example");
        String catId = c.get("id").asString();
        assertThat(body(sales.get(B2B + "/categories")).findValues("coverUrl")).isNotEmpty();

        long[] p = newProduct();
        List<Map<String, Object>> media = new ArrayList<>(images(2));
        media.set(
                0,
                Map.of(
                        "objectKey",
                        "product/2026/11/1.jpg",
                        "alt",
                        bi("Pin 1", "徽章 1"),
                        "url",
                        "https://evil.example/y.jpg"));
        Map<String, Object> draft = listing(p, catId, "U-" + uid(), "u-" + uid(), content("Urls", "地址"), media);
        JsonNode l = body(sales.send("POST", B2B + "/listings", json.writeValueAsString(draft)));
        assertThat(l.get("media").get(0).get("url").asString())
                .endsWith("product/2026/11/1.jpg")
                .doesNotContain("evil.example");
        assertThat(l.get("media").get(1).get("url").asString()).endsWith("product/2026/11/2.jpg");
        String id = l.get("id").asString();
        assertThat(body(sales.get(B2B + "/listings/" + id))
                        .get("media")
                        .get(0)
                        .get("url")
                        .asString())
                .endsWith("product/2026/11/1.jpg");
        JsonNode page = body(sales.get(B2B + "/listings?categoryId=" + catId));
        assertThat(page.get("items").get(0).get("media").get(0).get("url").asString())
                .endsWith("product/2026/11/1.jpg");
    }

    @Test
    void listingInputLimitsAreRejectedWith400() throws Exception {
        String catId = newCategory();
        long[] p = newProduct();
        for (String title : List.of("T".repeat(121), "T".repeat(201))) {
            assertBad(listing(p, catId, "R-" + uid(), "l-" + uid(), content(title, "徽章"), images(1)));
        }
        Map<String, Object> shortText = content("Pins", "徽章");
        shortText.put("shortText", bi("S".repeat(241), "短"));
        assertBad(listing(p, catId, "R-" + uid(), "l-" + uid(), shortText, images(1)));
        Map<String, Object> desc = content("Pins", "徽章");
        desc.put("description", bi("D".repeat(4001), "述"));
        assertBad(listing(p, catId, "R-" + uid(), "l-" + uid(), desc, images(1)));
        Map<String, Object> manyItems = content("Pins", "徽章");
        manyItems.put("highlights", Map.of("en", java.util.Collections.nCopies(13, "h"), "zh", List.of()));
        assertBad(listing(p, catId, "R-" + uid(), "l-" + uid(), manyItems, images(1)));
        Map<String, Object> longItem = content("Pins", "徽章");
        longItem.put("packaging", Map.of("en", List.of("p".repeat(161)), "zh", List.of()));
        assertBad(listing(p, catId, "R-" + uid(), "l-" + uid(), longItem, images(1)));
        Map<String, Object> specs = content("Pins", "徽章");
        specs.put("specs", java.util.Collections.nCopies(31, Map.of("name", bi("a", "甲"), "value", bi("b", "乙"))));
        assertBad(listing(p, catId, "R-" + uid(), "l-" + uid(), specs, images(1)));
        assertBad(listing(p, catId, "R-" + uid(), "l-" + uid(), content("Pins", "徽章"), images(9)));
        List<Map<String, Object>> longAlt = new ArrayList<>(images(1));
        longAlt.set(0, Map.of("objectKey", "product/2026/11/1.jpg", "alt", bi("a".repeat(256), "图")));
        assertBad(listing(p, catId, "R-" + uid(), "l-" + uid(), content("Pins", "徽章"), longAlt));
        // with-product：产品标题 ≤255
        Map<String, Object> wp = new LinkedHashMap<>();
        wp.put("requestId", UUID.randomUUID().toString());
        wp.put("backendCategoryId", String.valueOf(leaf));
        wp.put("productTitleEn", "P".repeat(256));
        wp.put("listing", listing(null, catId, "R-" + uid(), "l-" + uid(), content("Pins", "徽章"), images(1)));
        assertThat(sales.send("POST", B2B + "/listings/with-product", json.writeValueAsString(wp))
                        .statusCode())
                .isEqualTo(400);
    }

    @Test
    void createWithProductIsIdempotentAndAudited() throws Exception {
        String catId = newCategory();
        long creates = audits("b2b:listing-create");
        Map<String, Object> wp = new LinkedHashMap<>();
        wp.put("requestId", UUID.randomUUID().toString());
        wp.put("backendCategoryId", String.valueOf(leaf));
        wp.put("productTitleEn", "Brand new pin");
        wp.put("listing", listing(null, catId, "R-" + uid(), "l-" + uid(), content("Brand new", "全新"), images(1)));
        JsonNode first = body(sales.send("POST", B2B + "/listings/with-product", json.writeValueAsString(wp)));
        assertThat(first.get("productIds")).hasSize(1);
        assertThat(first.get("status").asString()).isEqualTo("DRAFT");
        assertThat(audits("b2b:listing-create")).isEqualTo(creates + 1);
        // 不带 Idempotency-Key 的重试：按 requestId 幂等，返回同一个展示内容
        JsonNode second = body(sales.send("POST", B2B + "/listings/with-product", json.writeValueAsString(wp)));
        assertThat(second.get("id").asString()).isEqualTo(first.get("id").asString());
    }

    /** 站点旧跳转占用的链接名与没绑定的叶子类目：409 / 422 一类的业务错误带错误码与本地化文案，不是 500。 */
    @Test
    void reservedSlugAndUnboundLeafAreBusinessErrors() throws Exception {
        String catId = newCategory();
        long[] p = newProduct();
        HttpResponse<String> reserved = sales.send(
                "POST",
                B2B + "/listings",
                json.writeValueAsString(
                        listing(p, catId, "R-" + uid(), "ceramic-mug", content("Pins", "徽章"), images(1))));
        assertThat(reserved.statusCode()).as(reserved.body()).isEqualTo(409);
        assertThat(reserved.body()).contains("B2B_SLUG_RESERVED");
        String bare = body(sales.send(
                        "POST", B2B + "/categories", json.writeValueAsString(category("c-" + uid(), "Bare", "空"))))
                .get("id")
                .asString();
        Map<String, Object> wp = new LinkedHashMap<>();
        wp.put("requestId", UUID.randomUUID().toString());
        wp.put("backendCategoryId", String.valueOf(leaf));
        wp.put("productTitleEn", "Unbound");
        wp.put("listing", listing(null, bare, "R-" + uid(), "l-" + uid(), content("Pins", "徽章"), images(1)));
        HttpResponse<String> unbound = sales.send("POST", B2B + "/listings/with-product", json.writeValueAsString(wp));
        assertThat(unbound.statusCode()).as(unbound.body()).isEqualTo(422);
        assertThat(unbound.body()).contains("B2B_CATEGORY_NOT_BOUND");
    }

    // ---------------------------------------------------------------- 知识库

    @Test
    void kbLifecycle() throws Exception {
        long saves = audits("b2b:kb-save");
        long publishes = audits("b2b:kb-publish");
        long enabled = audits("b2b:kb-enabled");
        String key = UUID.randomUUID().toString();
        String code = "k-" + uid();
        JsonNode a = body(lead.send("POST", B2B + "/kb", kb(code, "Our story", "我们的故事"), "Idempotency-Key", key));
        String id = a.get("id").asString();
        assertThat(a.get("latest").get("status").asString()).isEqualTo("DRAFT");
        assertThat(a.get("published").isNull()).isTrue();
        assertThat(body(lead.send("POST", B2B + "/kb", kb(code, "Our story", "我们的故事"), "Idempotency-Key", key))
                        .get("id")
                        .asString())
                .isEqualTo(id);
        assertThat(audits("b2b:kb-save")).isEqualTo(saves + 1);

        JsonNode edited = body(lead.send("PUT", B2B + "/kb/" + id, kb(code, "Our story 2", "我们的故事二")));
        assertThat(edited.get("latest").get("title").get("en").asString()).isEqualTo("Our story 2");
        JsonNode published = body(lead.send("POST", B2B + "/kb/" + id + "/publish", ""));
        assertThat(published.get("published").get("title").get("zh").asString()).isEqualTo("我们的故事二");
        assertThat(audits("b2b:kb-publish")).isEqualTo(publishes + 1);
        JsonNode off = body(lead.send("POST", B2B + "/kb/" + id + "/enabled", "{\"enabled\":false}"));
        assertThat(off.get("enabled").asBoolean()).isFalse();
        assertThat(audits("b2b:kb-enabled")).isEqualTo(enabled + 1);

        assertThat(body(sales.get(B2B + "/kb/" + id)).get("code").asString()).isEqualTo(code);
        assertThat(body(sales.get(B2B + "/kb?category=COMPANY")).size()).isGreaterThanOrEqualTo(1);
        assertError(lead.get(B2B + "/kb/999999999"), 404, "B2B_NOT_FOUND");
        assertError(lead.send("POST", B2B + "/kb/999999999/publish", ""), 404, "B2B_NOT_FOUND");

        // 长度：标题 ≤200、正文 ≤8000；发布时缺中文不能发布
        assertThat(lead.send("POST", B2B + "/kb", kb("k-" + uid(), "T".repeat(201), "标题"))
                        .statusCode())
                .isEqualTo(400);
        Map<String, Object> longBody = kbMap("k-" + uid(), "T", "标题");
        longBody.put("body", bi("B".repeat(8001), "正文"));
        assertThat(lead.send("POST", B2B + "/kb", json.writeValueAsString(longBody))
                        .statusCode())
                .isEqualTo(400);
        JsonNode half = body(lead.send("POST", B2B + "/kb", kb("k-" + uid(), "Only English", "")));
        HttpResponse<String> notReady = lead.send(
                "POST", B2B + "/kb/" + half.get("id").asString() + "/publish", "", "Accept-Language", "zh-CN");
        assertError(notReady, 422, "B2B_LISTING_NOT_PUBLISHABLE");
        JsonNode kbReasons = json.readTree(notReady.body()).get("details").get("reasons");
        assertThat(kbReasons).hasSize(1);
        assertThat(kbReasons.get(0).get("text").asString())
                .isEqualTo(messages.getMessage(
                        kbReasons.get(0).get("key").asString(), null, java.util.Locale.SIMPLIFIED_CHINESE))
                .contains("标题");
        assertThat(lead.send("POST", B2B + "/kb", kb("k".repeat(65), "T", "标题")).statusCode())
                .isEqualTo(400);
        assertThat(lead.send("POST", B2B + "/kb/" + id + "/enabled", "{}").statusCode())
                .isEqualTo(400);
    }

    @Test
    void malformedAndIncompleteRequestsAreRejectedWith400() throws Exception {
        String catId = newCategory();
        long[] p = newProduct();
        assertThat(sales.send("POST", B2B + "/categories", "{not json").statusCode())
                .isEqualTo(400);
        assertThat(sales.send("POST", B2B + "/listings", "[").statusCode()).isEqualTo(400);
        // 缺 enabled / version 不能悄悄当成 false / 0
        assertThat(sales.send("POST", B2B + "/categories/1/enabled", "{\"enabled\":false}")
                        .statusCode())
                .isEqualTo(400);
        assertThat(sales.send("POST", B2B + "/categories/1/enabled", "{\"version\":0}")
                        .statusCode())
                .isEqualTo(400);
        assertThat(sales.send("POST", B2B + "/listings/1/publish", "{}").statusCode())
                .isEqualTo(400);
        assertThat(sales.send("POST", B2B + "/listings/1/unpublish", "{\"reason\":\"x\"}")
                        .statusCode())
                .isEqualTo(400);
        // 类目 slug 最长 64（库表 64）
        assertThat(sales.send(
                                "POST",
                                B2B + "/categories",
                                json.writeValueAsString(category("c".repeat(65), "Pins", "徽章")))
                        .statusCode())
                .isEqualTo(400);
        // 列表元素不能为 null、数量有上限、id 长度有上限
        Map<String, Object> nullElement =
                listing(p, catId, "R-" + uid(), "l-" + uid(), content("Pins", "徽章"), images(1));
        List<String> withNull = new ArrayList<>();
        withNull.add(null);
        nullElement.put("productIds", withNull);
        assertBad(nullElement);
        Map<String, Object> tooMany = listing(p, catId, "R-" + uid(), "l-" + uid(), content("Pins", "徽章"), images(1));
        tooMany.put("productIds", java.util.Collections.nCopies(51, "1"));
        assertBad(tooMany);
        Map<String, Object> longId = listing(p, catId, "R-" + uid(), "l-" + uid(), content("Pins", "徽章"), images(1));
        longId.put("categoryId", "1".repeat(21));
        assertBad(longId);
        Map<String, Object> nullText = content("Pins", "徽章");
        List<String> hl = new ArrayList<>();
        hl.add(null);
        nullText.put("highlights", Map.of("en", hl, "zh", List.of()));
        assertBad(listing(p, catId, "R-" + uid(), "l-" + uid(), nullText, images(1)));
        Map<String, Object> nullSpec = content("Pins", "徽章");
        List<Object> specs = new ArrayList<>();
        specs.add(null);
        nullSpec.put("specs", specs);
        assertBad(listing(p, catId, "R-" + uid(), "l-" + uid(), nullSpec, images(1)));
        Map<String, Object> wp = new LinkedHashMap<>();
        wp.put("requestId", "r".repeat(61));
        wp.put("backendCategoryId", String.valueOf(leaf));
        wp.put("productTitleEn", "P");
        wp.put("listing", listing(null, catId, "R-" + uid(), "l-" + uid(), content("Pins", "徽章"), images(1)));
        assertThat(sales.send("POST", B2B + "/listings/with-product", json.writeValueAsString(wp))
                        .statusCode())
                .isEqualTo(400);
        assertThat(sales.get(B2B + "/listings?keyword=" + "k".repeat(101)).statusCode())
                .isEqualTo(400);
    }

    // ---------------------------------------------------------------- 初始导入（T6）

    @Test
    void importNeedsPublishPermissionIgnoresSourceFieldsAndIsIdempotent() throws Exception {
        String u = uid();
        Map<String, Object> product = new LinkedHashMap<>();
        product.put("id", "p" + u);
        product.put("page", "product-http-" + u + ".html");
        product.put("image", "img");
        product.put("ref", "H" + u);
        product.put("titleEn", "Http import " + u);
        product.put("titleZh", "接口导入 " + u);
        product.put("shortEn", "Short");
        product.put("shortZh", "简介");
        product.put("descEn", "Description");
        product.put("descZh", "描述");
        product.put("specsEn", List.of(List.of("Material", "Iron")));
        product.put("specsZh", List.of(List.of("材质", "铁")));
        String sha = "a".repeat(63) + "1";
        product.put("images", List.of(Map.of("sha256", sha, "key", "product/b2b-import/http-" + u + ".webp")));
        // 来源与价格字段：即使出现在输入里也不读取
        product.put("price", "9.99");
        product.put("sourceUrl", "https://detail.1688.com/offer/1.html");
        product.put("supplier", "Acme Supplier Co.");
        Map<String, Object> cat = new LinkedHashMap<>();
        cat.put("id", "http-" + u);
        cat.put("sort", 1);
        cat.put("labelEn", "Http category " + u);
        cat.put("labelZh", "接口类目");
        cat.put("introEn", "Intro");
        cat.put("introZh", "简介");
        cat.put("items", List.of("p" + u));
        Map<String, Object> req = new LinkedHashMap<>();
        req.put("categories", List.of(cat));
        req.put("products", List.of(product));
        String payload = json.writeValueAsString(req);

        // 业务员只有 b2b:listing，导入要 b2b:publish
        assertThat(sales.send("POST", B2B + "/import", payload).statusCode()).isEqualTo(403);
        assertThat(sales.send("POST", B2B + "/import/images", "{\"sha256s\":[]}")
                        .statusCode())
                .isEqualTo(403);
        assertThat(cs.send("POST", B2B + "/import?dryRun=true", payload).statusCode())
                .isEqualTo(403);

        long importAuditsBefore = audits("b2b:import");
        JsonNode dry = body(lead.send("POST", B2B + "/import?dryRun=true", payload));
        assertThat(dry.get("created").asInt()).isEqualTo(1);
        assertThat(dry.get("categories").get("created").asInt()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM b2b_listing WHERE ref_no = ?")
                        .param("H" + u)
                        .query(Long.class)
                        .single())
                .isZero();
        assertThat(audits("b2b:import")).isEqualTo(importAuditsBefore);

        String key = UUID.randomUUID().toString();
        JsonNode first = body(lead.send("POST", B2B + "/import", payload, "Idempotency-Key", key));
        assertThat(first.get("created").asInt()).isEqualTo(1);
        assertThat(first.get("updated").asInt()).isZero();
        assertThat(first.get("todos").toString()).contains("backendCategory");
        assertThat(audits("b2b:import")).isEqualTo(importAuditsBefore + 1);
        // 同一个 Key 重放：返回首次结果，不再执行、不再记审计
        JsonNode replay = body(lead.send("POST", B2B + "/import", payload, "Idempotency-Key", key));
        assertThat(replay).isEqualTo(first);
        assertThat(audits("b2b:import")).isEqualTo(importAuditsBefore + 1);
        // 同一个 Key 换了覆盖参数 = 另一个请求
        assertThat(lead.send("POST", B2B + "/import?overwriteManual=true", payload, "Idempotency-Key", key)
                        .statusCode())
                .isEqualTo(422);
        // 没带 Key 重跑：内容没变
        JsonNode again = body(lead.send("POST", B2B + "/import", payload));
        assertThat(again.get("unchanged").asInt()).isEqualTo(1);
        assertThat(again.get("created").asInt()).isZero();

        String stored = jdbc.sql("SELECT content FROM b2b_listing WHERE ref_no = ?")
                .param("H" + u)
                .query(String.class)
                .single();
        assertThat(stored).doesNotContain("1688", "Acme", "9.99");
        assertThat(jdbc.sql("SELECT status FROM b2b_listing WHERE ref_no = ?")
                        .param("H" + u)
                        .query(String.class)
                        .single())
                .isEqualTo("DRAFT");
        assertThat(body(lead.send("POST", B2B + "/import/images", "{\"sha256s\":[\"" + sha + "\"]}"))
                        .get("keys")
                        .get(sha)
                        .asString())
                .isEqualTo("product/b2b-import/http-" + u + ".webp");
    }

    @Test
    void importPerProductLimitsAreTodosAndOnlyAntiDosCeilingsAre400() throws Exception {
        // 单个商品的问题（缺 id / page / ref、标题过长）进待补清单，整批照常 200
        List<Map<String, Object>> products = new ArrayList<>();
        products.add(Map.of("id", "p", "page", "product-x.html", "ref", "r", "titleEn", "x".repeat(501)));
        products.add(Map.of("titleEn", "No id page or ref"));
        JsonNode r = body(lead.send(
                "POST",
                B2B + "/import?dryRun=true",
                json.writeValueAsString(Map.of(
                        "categories",
                        List.of(Map.of(
                                "id", "limits-" + uid(),
                                "sort", 1,
                                "labelEn", "Limits",
                                "labelZh", "限制",
                                "introEn", "Intro",
                                "introZh", "简介",
                                "items", List.of("p"))),
                        "products",
                        products))));
        assertThat(r.get("created").asInt()).isZero();
        JsonNode todos = r.get("todos");
        List<String> codes = new ArrayList<>();
        todos.forEach(t -> codes.add(t.get("code").asString()));
        assertThat(codes).contains("TITLE_INVALID", "ID_MISSING");
        todos.forEach(t -> assertThat(t.get("note").asString())
                .isNotBlank()
                .isNotEqualTo(t.get("code").asString()));
        // 只有宽松的防滥用上限才是 400
        List<Map<String, Object>> many = new ArrayList<>();
        for (int i = 0; i < 1001; i++) {
            many.add(Map.of("id", "p" + i));
        }
        assertError(
                lead.send(
                        "POST",
                        B2B + "/import?dryRun=true",
                        json.writeValueAsString(Map.of("categories", List.of(), "products", many))),
                400,
                "COMMON_INVALID_ARGUMENT");
        assertError(
                lead.send("POST", B2B + "/import/images", "{\"sha256s\":[\"not-a-hash\"]}"),
                400,
                "COMMON_INVALID_ARGUMENT");
    }

    // ---------------------------------------------------------------- helpers

    void assertBad(Map<String, Object> listing) throws Exception {
        HttpResponse<String> r = sales.send("POST", B2B + "/listings", json.writeValueAsString(listing));
        assertThat(r.statusCode()).as(r.body()).isEqualTo(400);
        assertThat(r.body()).contains("COMMON_INVALID_ARGUMENT");
    }

    String upload() {
        return "{\"fileName\":\"a.jpg\",\"contentType\":\"image/jpeg\",\"sizeBytes\":1024}";
    }

    Map<String, Object> category(String slug, String en, String zh) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("slug", slug);
        m.put("name", bi(en, zh));
        m.put("intro", bi(en + ".", zh + "。"));
        m.put("coverKey", COVER);
        m.put("coverAlt", bi(en, zh));
        m.put("sort", 1);
        m.put("categoryIds", List.of());
        return m;
    }

    String newCategory() throws Exception {
        Map<String, Object> c = category("c-" + uid(), "Pins", "徽章");
        c.put("categoryIds", List.of(String.valueOf(leaf)));
        return body(sales.send("POST", B2B + "/categories", json.writeValueAsString(c)))
                .get("id")
                .asString();
    }

    /** [familyId, productId]。 */
    long[] newProduct() {
        long family = catalog.saveFamily(new CatalogAdminApi.SaveFamilyCommand(
                null, null, leaf, null, "Family " + uid(), null, List.of(), List.of(), 7201L));
        long product = catalog.saveProduct(new CatalogAdminApi.SaveProductCommand(
                        UUID.randomUUID().toString(),
                        null,
                        null,
                        family,
                        ProductType.GOODS,
                        null,
                        null,
                        null,
                        "Product " + uid(),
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
                        7201L))
                .productId();
        return new long[] {family, product};
    }

    Map<String, Object> listing(
            long[] p,
            String categoryId,
            String ref,
            String slug,
            Map<String, Object> content,
            List<Map<String, Object>> media) {
        Map<String, Object> m = new LinkedHashMap<>();
        if (p != null) {
            m.put("familyId", String.valueOf(p[0]));
            m.put("productIds", List.of(String.valueOf(p[1])));
        }
        m.put("refNo", ref);
        m.put("slug", slug);
        m.put("categoryId", categoryId);
        m.put("sort", 1);
        m.put("content", content);
        m.put("media", media);
        return m;
    }

    Map<String, Object> content(String titleEn, String titleZh) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("title", bi(titleEn, titleZh));
        m.put("shortText", bi("Playful pins.", "俏皮徽章。"));
        m.put("description", bi("Hard enamel pins.", "硬珐琅胸针。"));
        m.put("specs", List.of(Map.of("name", bi("Material", "材质"), "value", bi("Iron", "铁"))));
        return m;
    }

    List<Map<String, Object>> images(int n) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (int i = 1; i <= n; i++) {
            out.add(Map.of("objectKey", "product/2026/11/" + i + ".jpg", "alt", bi("Pin " + i, "徽章 " + i)));
        }
        return out;
    }

    String kb(String code, String titleEn, String titleZh) throws Exception {
        return json.writeValueAsString(kbMap(code, titleEn, titleZh));
    }

    Map<String, Object> kbMap(String code, String titleEn, String titleZh) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("code", code);
        m.put("category", "COMPANY");
        m.put("sort", 1);
        m.put("title", bi(titleEn, titleZh));
        m.put("body", bi("Body text", "正文"));
        return m;
    }

    static Map<String, String> bi(String en, String zh) {
        return Map.of("en", en, "zh", zh);
    }

    static String uid() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 8);
    }

    long audits(String action) {
        return jdbc.sql("SELECT COUNT(*) FROM operation_log WHERE action = ?")
                .param(action)
                .query(Long.class)
                .single();
    }

    static String totp(String secret) throws Exception {
        java.lang.reflect.Method m =
                Class.forName("com.yuanyuan.user.domain.Totp").getMethod("code", String.class, long.class);
        return (String) m.invoke(null, secret, java.time.Instant.now().getEpochSecond() / 30);
    }

    void enroll(Browser b, String email, String password) throws Exception {
        JsonNode first = body(b.send(
                "POST",
                "/api/admin/v1/auth/login",
                json.writeValueAsString(Map.of("email", email, "password", password))));
        assertOk(b.send(
                "POST",
                "/api/admin/v1/auth/mfa/enroll",
                "{\"enrollToken\":\"" + first.get("enrollToken").asString() + "\",\"totp\":\""
                        + totp(first.get("totpSecret").asString()) + "\"}"));
    }

    JsonNode created(String role, String name) throws Exception {
        String email = name + "." + UUID.randomUUID().toString().substring(0, 8) + "@example.test";
        JsonNode r = body(admin.send(
                "POST",
                "/api/admin/v1/system/accounts",
                json.writeValueAsString(Map.of("loginEmail", email, "name", name, "roleIds", List.of(role)))));
        ((tools.jackson.databind.node.ObjectNode) r).put("loginEmail", email);
        return r;
    }

    Browser signIn(JsonNode created) throws Exception {
        Browser b = new Browser();
        String initial = created.get("initialPassword").asString();
        enroll(b, created.get("loginEmail").asString(), initial);
        if (body(b.get("/api/admin/v1/session")).path("mustChangePassword").asBoolean()) {
            assertOk(b.send(
                    "POST",
                    "/api/admin/v1/auth/password",
                    json.writeValueAsString(
                            Map.of("currentPassword", initial, "newPassword", "Staff-" + UUID.randomUUID()))));
        }
        return b;
    }

    JsonNode body(HttpResponse<String> r) {
        assertThat(r.statusCode()).as(r.body()).isBetween(200, 299);
        return json.readTree(r.body());
    }

    void assertOk(HttpResponse<String> r) {
        assertThat(r.statusCode()).as(r.body()).isBetween(200, 299);
    }

    void assertError(HttpResponse<String> r, int status, String code) {
        assertThat(r.statusCode()).as(r.body()).isEqualTo(status);
        assertThat(r.body()).contains(code);
    }

    class Browser {
        final CookieManager cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        final HttpClient http = HttpClient.newBuilder()
                .cookieHandler(cookies)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();

        HttpResponse<String> get(String path, String... headers) throws Exception {
            HttpRequest.Builder b = HttpRequest.newBuilder(uri(path)).GET();
            for (int i = 0; i < headers.length; i += 2) {
                b.header(headers[i], headers[i + 1]);
            }
            return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
        }

        HttpResponse<String> send(String method, String path, String body, String... headers) throws Exception {
            if (xsrf() == null) {
                get("/api/buyer/v1/auth/providers");
            }
            HttpRequest.Builder b = HttpRequest.newBuilder(uri(path))
                    .header("Content-Type", "application/json")
                    .header("X-XSRF-TOKEN", xsrf())
                    .method(method, HttpRequest.BodyPublishers.ofString(body));
            for (int i = 0; i < headers.length; i += 2) {
                b.header(headers[i], headers[i + 1]);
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
}
