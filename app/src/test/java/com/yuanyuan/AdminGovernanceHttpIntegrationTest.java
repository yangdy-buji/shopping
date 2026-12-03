package com.yuanyuan;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.common.model.FulfillmentType;
import com.yuanyuan.config.api.BizIdentityApi;
import com.yuanyuan.config.api.ShipNodeType;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestMethodOrder;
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
 * 功能收尾 E（变更 iteration-5 #411）：切片 C 的后台接口走真实 HTTP + @RequirePermission + 审计：队列与时限、合规规则库与巡检处置、标签退役与批量打标。
 * 业务判定本身在 {@code TagsRulesSlaIntegrationTest}（直接调 api）；这里只看接口层：权限、参数校验、错误码、审计。
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.flyway.enabled=true", "management.server.port=0"})
@ActiveProfiles({"web", "test"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class AdminGovernanceHttpIntegrationTest {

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

    /** 预置角色：自营运营有规则库、巡检、标签，没有队列设置；客服相反。 */
    static final String ROLE_OPS = "2";

    static final String ROLE_CS = "4";
    static final String CS = "/api/admin/v1/cs/settings";
    static final String LISTING = "/api/admin/v1/listing";
    static final String TAGS = "/api/admin/v1/tags";

    @LocalServerPort
    int port;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    JsonMapper json;

    @Autowired
    BizIdentityApi bizIdentities;

    Browser admin;
    Browser ops;
    Browser cs;
    String csId;

    @BeforeAll
    void login() throws Exception {
        admin = new Browser();
        enroll(admin, "admin@example.test", "Test-Admin-Password-1");
        ops = staff(ROLE_OPS, "ops");
        JsonNode created = created(ROLE_CS, "cs");
        csId = created.get("accountId").asString();
        cs = signIn(created);
    }

    void enroll(Browser b, String email, String password) throws Exception {
        JsonNode first = body(b.send(
                "POST",
                "/api/admin/v1/auth/login",
                json.writeValueAsString(Map.of("email", email, "password", password))));
        HttpResponse<String> enrolled = b.send(
                "POST",
                "/api/admin/v1/auth/mfa/enroll",
                "{\"enrollToken\":\"" + first.get("enrollToken").asString() + "\",\"totp\":\""
                        + AccountFlowIntegrationTest.totp(
                                first.get("totpSecret").asString(), 0) + "\"}");
        assertOk(enrolled);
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

    Browser staff(String role, String name) throws Exception {
        return signIn(created(role, name));
    }

    long audits(String action) {
        return jdbc.sql("SELECT COUNT(*) FROM operation_log WHERE action = ?")
                .param(action)
                .query(Long.class)
                .single();
    }

    // ---------------------------------------------------------------- 队列与时限

    @Test
    @Order(1)
    void csSettingsOverQueuesPoliciesAndMembers() throws Exception {
        JsonNode overview = body(admin.get(CS));
        JsonNode queue = overview.get("queues").get(0);
        String code = queue.get("code").asString();
        assertThat(overview.get("policies")).isNotEmpty();
        // 坐席选项：有 cs:case 的账号
        assertThat(overview.get("staff").toString()).contains(csId);

        String save = json.writeValueAsString(Map.of(
                "name",
                queue.get("name").asString(),
                "caseTypes",
                List.of("OTHER"),
                "assignMode",
                "LEAST_LOAD",
                "businessHours",
                Map.of("timezone", "America/New_York"),
                "enabled",
                true));
        assertOk(admin.send("PUT", CS + "/queues/" + code, save));
        assertThat(audits("cs:settings:queue")).isEqualTo(1);
        JsonNode saved = find(body(admin.get(CS)).get("queues"), "code", code);
        assertThat(saved.get("assignMode").asString()).isEqualTo("LEAST_LOAD");

        assertError(
                admin.send("PUT", CS + "/queues/" + code, save.replace("LEAST_LOAD", "RANDOM")),
                400,
                "COMMON_INVALID_ARGUMENT");
        assertThat(admin.send(
                                "PUT",
                                CS + "/queues/" + code,
                                "{\"name\":\"\",\"assignMode\":\"MANUAL\",\"enabled\":true}")
                        .statusCode())
                .isEqualTo(400);

        String policy = json.writeValueAsString(Map.of(
                "queueCode",
                code,
                "priority",
                "P2",
                "channel",
                "EMAIL",
                "firstResponseMinutes",
                45,
                "resolveMinutes",
                600,
                "businessHoursOnly",
                true,
                "escalation",
                List.of(Map.of("level", 1, "notifyRole", "CS_LEAD"))));
        assertOk(admin.send("POST", CS + "/policies", policy));
        assertThat(body(admin.get(CS)).get("policies").toString()).contains("\"firstResponseMinutes\":45");
        assertThat(audits("cs:settings:policy")).isEqualTo(1);
        // 非法优先级、非正时限：参数错误，不是 500
        assertError(
                admin.send("POST", CS + "/policies", policy.replace("\"P2\"", "\"P9\"")),
                400,
                "COMMON_INVALID_ARGUMENT");
        assertError(admin.send("POST", CS + "/policies", policy.replace(":45", ":0")), 400, "COMMON_INVALID_ARGUMENT");

        // 成员：整体替换，员工须存在，id 须是数字
        JsonNode members = body(admin.send(
                "PUT", CS + "/queues/" + code + "/members", "{\"staffIds\":[\"" + csId + "\",\"" + csId + "\"]}"));
        assertThat(members).hasSize(1);
        assertThat(members.get(0).get("staffId").asString()).isEqualTo(csId);
        assertThat(members.get(0).get("openCases").asLong()).isZero();
        assertThat(body(admin.get(CS + "/queues/" + code + "/members"))).hasSize(1);
        assertThat(admin.send("PUT", CS + "/queues/" + code + "/members", "{\"staffIds\":[\"999999999\"]}")
                        .statusCode())
                .isEqualTo(404);
        assertError(
                admin.send("PUT", CS + "/queues/" + code + "/members", "{\"staffIds\":[\"abc\"]}"),
                400,
                "COMMON_INVALID_ARGUMENT");
        // 失败的替换不影响现有成员
        assertThat(body(admin.get(CS + "/queues/" + code + "/members"))).hasSize(1);
        assertThat(body(admin.send("PUT", CS + "/queues/" + code + "/members", "{}")))
                .isEmpty();

        // 权限：运营没有队列设置（读写都拒）；未登录 401
        assertThat(ops.get(CS).statusCode()).isEqualTo(403);
        assertThat(ops.send("PUT", CS + "/queues/" + code, save).statusCode()).isEqualTo(403);
        assertThat(ops.send("POST", CS + "/policies", policy).statusCode()).isEqualTo(403);
        assertThat(ops.send("PUT", CS + "/queues/" + code + "/members", "{}").statusCode())
                .isEqualTo(403);
        assertThat(new Browser().get(CS).statusCode()).isEqualTo(401);
    }

    // ---------------------------------------------------------------- 规则库

    /** 变更 iteration-5 #491–#493：在线状态与技能的真实接口、权限、审计；高峰档参数让新工单时限放宽。 */
    @Test
    @Order(2)
    void presenceSkillsAndPeakOverHttp() throws Exception {
        String base = "/api/admin/v1/cs/presence";
        assertThat(body(admin.send("POST", base + "/heartbeat", "{}"))
                        .get("status")
                        .asString())
                .isEqualTo("ONLINE");
        assertThat(body(admin.send("PUT", base, "{\"status\":\"AWAY\"}"))
                        .get("status")
                        .asString())
                .isEqualTo("AWAY");
        assertThat(body(admin.send("POST", base + "/heartbeat", "{}"))
                        .get("status")
                        .asString())
                .as("心跳不改回手动状态")
                .isEqualTo("AWAY");
        assertError(admin.send("PUT", base, "{\"status\":\"SLEEPING\"}"), 400, "COMMON_INVALID_ARGUMENT");
        assertThat(admin.send("PUT", base, "{}").statusCode()).isEqualTo(400);
        assertThat(ops.send("POST", base + "/heartbeat", "{}").statusCode())
                .as("没有 cs:case")
                .isEqualTo(403);
        assertOk(admin.send("PUT", base, "{\"status\":\"ONLINE\"}"));

        JsonNode queue = body(admin.get(CS)).get("queues").get(0);
        String code = queue.get("code").asString();
        assertOk(admin.send("PUT", CS + "/queues/" + code + "/members", "{\"staffIds\":[\"" + csId + "\"]}"));
        String skills = CS + "/queues/" + code + "/members/" + csId + "/skills";
        assertOk(admin.send("PUT", skills, "{\"skills\":[\"COMPLAINT\"]}"));
        assertThat(audits("cs:settings:skills")).isEqualTo(1);
        JsonNode member = body(admin.get(CS + "/queues/" + code + "/members")).get(0);
        assertThat(member.get("skills").toString()).contains("COMPLAINT");
        assertThat(member.has("online")).isTrue();
        assertError(admin.send("PUT", skills, "{\"skills\":[\"NOPE\"]}"), 400, "COMMON_INVALID_ARGUMENT");
        assertThat(ops.send("PUT", skills, "{\"skills\":[]}").statusCode()).isEqualTo(403);
        assertOk(admin.send("PUT", skills, "{\"skills\":[]}"));
    }

    @Test
    @Order(2)
    void ruleSetLifecycleOverHttpNeedsASecondPerson() throws Exception {
        JsonNode list = body(ops.get(LISTING + "/rule-sets"));
        JsonNode published = list.get(0);
        assertThat(published.get("status").asString()).isEqualTo("PUBLISHED");
        String content = published.get("content").toString();

        // 不给内容：复制已发布版本
        JsonNode draft = body(ops.send("POST", LISTING + "/rule-sets", "{\"note\":\"copy\"}"));
        assertThat(draft.get("status").asString()).isEqualTo("DRAFT");
        assertThat(draft.get("content").toString()).isEqualTo(content);
        assertThat(audits("listing:rules:create")).isEqualTo(1);
        // 非法正则
        String bad =
                "{\"content\":{\"rules\":[{\"code\":\"x\",\"kind\":\"PROHIBITED\",\"matchType\":\"REGEX\",\"pattern\":\"(\"}]}}";
        assertError(ops.send("POST", LISTING + "/rule-sets", bad), 400, "PRODUCT_RULESET_INVALID");

        // 改草稿：版本不对冲突
        String id = draft.get("id").asString();
        JsonNode content2 = json.readTree(content);
        ((tools.jackson.databind.node.ArrayNode) content2.get("rules"))
                .add(
                        json.readTree(
                                "{\"code\":\"ops.http\",\"kind\":\"PROHIBITED\",\"matchType\":\"WORD\",\"pattern\":\"httpword\"}"));
        String update = "{\"content\":" + content2 + ",\"note\":\"edit\",\"expectedVersion\":@@V@@}";
        assertThat(ops.send(
                                "PUT",
                                LISTING + "/rule-sets/" + id,
                                update.replace(
                                        "@@V@@",
                                        String.valueOf(draft.get("version").asInt() + 5)))
                        .statusCode())
                .isEqualTo(409);
        JsonNode edited = body(ops.send(
                "PUT",
                LISTING + "/rule-sets/" + id,
                update.replace("@@V@@", String.valueOf(draft.get("version").asInt()))));
        assertThat(edited.get("content").toString()).contains("httpword");

        JsonNode submitted = body(ops.send(
                "POST",
                LISTING + "/rule-sets/" + id + "/submit",
                "{\"expectedVersion\":" + edited.get("version").asInt() + "}"));
        assertThat(submitted.get("status").asString()).isEqualTo("PENDING_REVIEW");
        String action = "{\"expectedVersion\":" + submitted.get("version").asInt() + ",\"note\":\"ok\"}";
        // 提交人不能复核；客服没有权限
        assertError(
                ops.send("POST", LISTING + "/rule-sets/" + id + "/approve", action),
                409,
                "PRODUCT_RULESET_SAME_REVIEWER");
        assertThat(cs.send("POST", LISTING + "/rule-sets/" + id + "/approve", action)
                        .statusCode())
                .isEqualTo(403);
        assertThat(cs.get(LISTING + "/rule-sets").statusCode()).isEqualTo(403);

        JsonNode approved = body(admin.send("POST", LISTING + "/rule-sets/" + id + "/approve", action));
        assertThat(approved.get("status").asString()).isEqualTo("PUBLISHED");
        assertThat(approved.get("reviewedBy").isNull()).isFalse();
        assertThat(audits("listing:rules:approve")).isEqualTo(1);

        // 驳回路径
        JsonNode second = body(ops.send("POST", LISTING + "/rule-sets", "{}"));
        JsonNode pending = body(ops.send(
                "POST",
                LISTING + "/rule-sets/" + second.get("id").asString() + "/submit",
                "{\"expectedVersion\":" + second.get("version").asInt() + "}"));
        JsonNode rejected = body(admin.send(
                "POST",
                LISTING + "/rule-sets/" + second.get("id").asString() + "/reject",
                "{\"expectedVersion\":" + pending.get("version").asInt() + ",\"note\":\"not now\"}"));
        assertThat(rejected.get("status").asString()).isEqualTo("REJECTED");
    }

    long seedOffer(int n, String title) {
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        long category = 7700L;
        long family = 77000L;
        if (jdbc.sql("SELECT COUNT(*) FROM category WHERE id = ?")
                        .param(category)
                        .query(Long.class)
                        .single()
                == 0) {
            jdbc.sql(
                            "INSERT INTO category (id, parent_id, level, path, name, is_leaf, sort, status, deleted, version, created_at, updated_at)"
                                    + " VALUES (?, 0, 1, '/7700/', 'Gov', 1, 0, 'ACTIVE', 0, 0, ?, ?)")
                    .params(category, now, now)
                    .update();
            jdbc.sql(
                            "INSERT INTO product_family (id, category_id, name, slug, variant_attr_ids, status, version, created_at, updated_at)"
                                    + " VALUES (?, ?, 'F', 'f-gov', '[]', 'ACTIVE', 0, ?, ?)")
                    .params(family, category, now, now)
                    .update();
        }
        long product = 78000L + n;
        long offer = 79000L + n;
        jdbc.sql(
                        "INSERT INTO product (id, family_id, category_id, product_type, title, variant_key, slug, status, data_source, version, created_at, updated_at)"
                                + " VALUES (?, ?, ?, 'GOODS', ?, ?, ?, 'ACTIVE', 'PLATFORM', 0, ?, ?)")
                .params(product, family, category, title, "v" + n, "gov-" + n, now, now)
                .update();
        jdbc.sql(
                        "INSERT INTO offer (id, seller_id, shop_id, product_id, family_id, seller_sku, item_condition, sale_mode,"
                                + " fulfillment_type, return_policy, status, content_review_status, created_via, version, created_at, updated_at)"
                                + " VALUES (?, 1, 1, ?, ?, ?, 'NEW', 'IN_STOCK', 'PHYSICAL', '{}', 'ON_SHELF', 'APPROVED', 'FORM', 0, ?, ?)")
                .params(offer, product, family, "GOV-" + n, now, now)
                .update();
        return offer;
    }

    String offerColumn(long offer, String column) {
        return jdbc.sql("SELECT " + column + " FROM offer WHERE id = ?")
                .param(offer)
                .query(String.class)
                .single();
    }

    @Test
    @Order(3)
    void inspectionScanAndHandlingOverHttp() throws Exception {
        long delist = seedOffer(1, "The best cable one");
        long reject = seedOffer(2, "The best cable two");
        long white = seedOffer(3, "The best cable three");
        assertThat(cs.send("POST", LISTING + "/inspection-cases/scan", "{}").statusCode())
                .isEqualTo(403);
        assertThat(cs.get(LISTING + "/inspection-cases").statusCode()).isEqualTo(403);
        JsonNode scan = body(ops.send("POST", LISTING + "/inspection-cases/scan", "{}"));
        assertThat(scan.get("opened").asInt()).isEqualTo(3);
        assertThat(audits("listing:inspection:scan")).isEqualTo(1);

        JsonNode page = body(ops.get(LISTING + "/inspection-cases?status=OPEN&page=1&size=20"));
        assertThat(page.get("total").asLong()).isEqualTo(3);
        Map<String, JsonNode> byOffer = new java.util.HashMap<>();
        page.get("items").forEach(c -> byOffer.put(c.get("offerId").asString(), c));

        JsonNode a = byOffer.get(String.valueOf(delist));
        assertThat(a.get("hits").toString()).contains("PROHIBITED");
        // 版本不对
        assertThat(ops.send(
                                "POST",
                                LISTING + "/inspection-cases/" + a.get("id").asString() + "/delist",
                                "{\"expectedVersion\":" + (a.get("version").asInt() + 5) + ",\"note\":\"x\"}")
                        .statusCode())
                .isEqualTo(409);
        assertOk(ops.send(
                "POST",
                LISTING + "/inspection-cases/" + a.get("id").asString() + "/delist",
                "{\"expectedVersion\":" + a.get("version").asInt() + ",\"note\":\"policy\"}"));
        assertThat(offerColumn(delist, "status")).isEqualTo("OFF_SHELF");
        assertThat(audits("listing:inspection:delist")).isEqualTo(1);

        JsonNode b = byOffer.get(String.valueOf(reject));
        assertOk(ops.send(
                "POST",
                LISTING + "/inspection-cases/" + b.get("id").asString() + "/reject",
                "{\"expectedVersion\":" + b.get("version").asInt() + ",\"note\":\"fix it\"}"));
        assertThat(offerColumn(reject, "content_review_status")).isEqualTo("REJECTED");

        JsonNode c = byOffer.get(String.valueOf(white));
        assertOk(ops.send(
                "POST",
                LISTING + "/inspection-cases/" + c.get("id").asString() + "/whitelist",
                "{\"expectedVersion\":" + c.get("version").asInt() + ",\"note\":\"slogan\"}"));
        assertThat(offerColumn(white, "status")).isEqualTo("ON_SHELF");
        // 白名单之后不再开案；已处置的不重复开
        assertThat(body(ops.send("POST", LISTING + "/inspection-cases/scan", "{}"))
                        .get("opened")
                        .asInt())
                .isZero();
        assertThat(body(ops.get(LISTING + "/inspection-cases?status=OPEN"))
                        .get("total")
                        .asLong())
                .isZero();
    }

    // ---------------------------------------------------------------- 标签

    JsonNode defineTag(String code) throws Exception {
        return body(ops.send(
                "POST",
                TAGS + "/definitions",
                json.writeValueAsString(Map.of(
                        "code",
                        code,
                        "kind",
                        "TAG",
                        "valueType",
                        "BOOL",
                        "targets",
                        List.of("OFFER", "PRODUCT", "ORDER"),
                        "writableBy",
                        List.of("OPS")))));
    }

    JsonNode definition(String code) throws Exception {
        return find(body(ops.get(TAGS + "/definitions")), "code", code);
    }

    @Test
    @Order(4)
    void retireIsRefusedWhileInstancesRemainAndBatchReportsPerEntity() throws Exception {
        long offer1 = seedOffer(11, "Plain cable a");
        long offer2 = seedOffer(12, "Plain cable b");
        String code = "plat.gov_mark";
        JsonNode d = defineTag(code);
        assertThat(cs.get(TAGS + "/definitions").statusCode()).isEqualTo(403);
        JsonNode active = body(ops.send(
                "POST",
                TAGS + "/definitions/" + code + "/activate",
                "{\"expectedVersion\":" + d.get("version").asInt() + "}"));
        assertThat(active.get("status").asString()).isEqualTo("ACTIVE");

        // 批量：单个失败不影响其他，重复执行无副作用
        String batch = "{\"batchNo\":\"B-1\",\"entityType\":\"OFFER\",\"entityIds\":[\"" + offer1 + "\",\"" + offer2
                + "\",\"999999999\"],\"code\":\"" + code + "\"}";
        assertThat(cs.send("POST", TAGS + "/batch", batch).statusCode()).isEqualTo(403);
        JsonNode r = body(ops.send("POST", TAGS + "/batch", batch));
        assertThat(r.get("succeeded").asInt()).isEqualTo(2);
        assertThat(r.get("failed").asInt()).isEqualTo(1);
        assertThat(r.get("failures").get(0).get("entityId").asString()).isEqualTo("999999999");
        assertThat(audits("ext:tag:batch")).isEqualTo(1);
        JsonNode again = body(ops.send("POST", TAGS + "/batch", batch));
        assertThat(again.get("succeeded").asInt()).isEqualTo(2);
        JsonNode instances = body(ops.get(TAGS + "/instances?code=" + code));
        assertThat(instances.get("total").asLong()).isEqualTo(2);
        assertError(
                ops.send("POST", TAGS + "/batch", batch.replace("\"999999999\"", "\"abc\"")),
                400,
                "COMMON_INVALID_ARGUMENT");

        // 退役：先废弃；还有商品实例不让退
        JsonNode deprecated = body(ops.send(
                "POST",
                TAGS + "/definitions/" + code + "/deprecate",
                "{\"expectedVersion\":" + active.get("version").asInt() + "}"));
        String retire = "{\"expectedVersion\":" + deprecated.get("version").asInt() + "}";
        assertError(
                ops.send("POST", TAGS + "/definitions/" + code + "/retire", retire), 409, "CONFIG_EXT_ILLEGAL_STATE");
        // 废弃后不能再打，存量仍可撤
        assertOk(ops.send("DELETE", TAGS + "/entities/OFFER/" + offer1 + "/" + code, ""));
        assertOk(ops.send("DELETE", TAGS + "/entities/OFFER/" + offer2 + "/" + code, ""));

        // 商品实例清完，但还有生效的订单标：仍不让退
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        jdbc.sql(
                        "INSERT INTO order_tag (id, entity_type, entity_no, tag_code, source, created_by, created_at, updated_at)"
                                + " VALUES (88001, 'ORDER', 'S-GOV', ?, 'OPS', 1, ?, ?)")
                .params(code, now, now)
                .update();
        assertError(
                ops.send("POST", TAGS + "/definitions/" + code + "/retire", retire), 409, "CONFIG_EXT_ILLEGAL_STATE");
        jdbc.sql("UPDATE order_tag SET status = 'REVOKED' WHERE id = 88001").update();
        JsonNode retired = body(ops.send("POST", TAGS + "/definitions/" + code + "/retire", retire));
        assertThat(retired.get("status").asString()).isEqualTo("RETIRED");
        assertThat(audits("ext:definition:retire")).isEqualTo(1);
    }

    // ---------------------------------------------------------------- 工具

    JsonNode find(JsonNode array, String field, String value) {
        List<String> seen = new ArrayList<>();
        for (JsonNode n : array) {
            seen.add(n.path(field).asString());
            if (value.equals(n.path(field).asString())) {
                return n;
            }
        }
        throw new AssertionError("no " + field + "=" + value + " in " + seen);
    }

    /**
     * 业务身份注册表（平台 SPI 计划 A2，变更 platform-spi #4–#8）：迁移预置 9 个身份（2c 一支 6 个，B2B 站 2b 一支 3 个），后台只读列表走 system:config（管理员有、客服没有）；
     * 解析器读同一张表，未登记的商家回落到 vsmall.2c。
     */
    @Test
    @Order(5)
    void bizIdentityRegistryIsSeededListedAndResolvable() throws Exception {
        JsonNode list = body(admin.get("/api/admin/v1/system/biz-identities"));
        List<String> codes = new ArrayList<>();
        list.forEach(n -> codes.add(n.get("code").asString()));
        assertThat(codes)
                .containsExactlyInAnyOrder(
                        "2b",
                        "voyageseek.2b",
                        "self.voyageseek.2b",
                        "2c",
                        "vsmall.2c",
                        "self.vsmall.2c",
                        "credential.self.vsmall.2c",
                        "dropship.self.vsmall.2c",
                        "voucher.self.vsmall.2c",
                        // 中国站身份（变更 cn-#5、C1-1）：美国站库里也种下，始终停用
                        "vsshop.2c",
                        "self.vsshop.2c",
                        "credential.self.vsshop.2c",
                        "dropship.self.vsshop.2c",
                        "voucher.self.vsshop.2c");
        // 中国站身份停用，其余（美国站与 B2B）启用
        list.forEach(n -> assertThat(n.get("status").asString())
                .as(n.get("code").asString())
                .isEqualTo(n.get("code").asString().endsWith("vsshop.2c") ? "DISABLED" : "ACTIVE"));
        assertThat(find(list, "code", "2c").get("parentCode").isNull()).isTrue();
        assertThat(find(list, "code", "2b").get("parentCode").isNull()).isTrue();
        assertThat(find(list, "code", "self.vsmall.2c").get("parentCode").asString())
                .isEqualTo("vsmall.2c");
        assertThat(find(list, "code", "self.voyageseek.2b").get("parentCode").asString())
                .isEqualTo("voyageseek.2b");
        assertThat(cs.get("/api/admin/v1/system/biz-identities").statusCode()).isEqualTo(403);

        assertThat(bizIdentities.resolve(1, FulfillmentType.PHYSICAL, null).code())
                .isEqualTo("self.vsmall.2c");
        assertThat(bizIdentities.resolve(1, FulfillmentType.VOUCHER, null).code())
                .isEqualTo("voucher.self.vsmall.2c");
        assertThat(bizIdentities
                        .resolve(1, FulfillmentType.PHYSICAL, ShipNodeType.SUPPLIER)
                        .code())
                .isEqualTo("dropship.self.vsmall.2c");
        assertThat(bizIdentities.resolve(1024, FulfillmentType.PHYSICAL, null).code())
                .isEqualTo("vsmall.2c");
        assertThat(bizIdentities.exists("s1024.vsmall.2c")).isFalse();
    }

    /** 经营指标只给 report:dashboard（运营有、客服没有）；后台错误提示按 Accept-Language 出中文，买家接口仍是英文（变更 iteration-5 #770、#772）。 */
    @Test
    @Order(5)
    void dashboardMetricsFollowTheirOwnPermissionAndAdminErrorsCanBeChinese() throws Exception {
        assertThat(body(ops.get("/api/admin/v1/dashboard")).get("metrics").isNull())
                .isFalse();
        JsonNode csBoard = body(cs.get("/api/admin/v1/dashboard"));
        assertThat(csBoard.get("metrics") == null || csBoard.get("metrics").isNull())
                .isTrue();

        HttpResponse<String> zh = cs.get("/api/admin/v1/system/accounts", "zh-CN,zh;q=0.9");
        assertThat(zh.statusCode()).isEqualTo(403);
        assertThat(json.readTree(zh.body()).get("message").asString()).isEqualTo("没有权限执行此操作。");
        HttpResponse<String> en = cs.get("/api/admin/v1/system/accounts");
        assertThat(en.statusCode()).isEqualTo(403);
        assertThat(json.readTree(en.body()).get("message").asString())
                .isEqualTo("You don't have permission to do this.");
        HttpResponse<String> buyer = cs.get("/api/buyer/v1/orders", "zh-CN,zh;q=0.9");
        assertThat(buyer.statusCode()).isEqualTo(401);
        assertThat(json.readTree(buyer.body()).get("message").asString()).doesNotContainPattern("\\p{IsHan}");
    }

    /** 开启“审核须另一人”后，运营提交的新产品本人不能通过（403 PRODUCT_SELF_REVIEW），另一人可以；关闭时本人可通过（变更 iteration-5 #778）。 */
    @Test
    @Order(6)
    void productSubmissionNeedsADifferentReviewerWhenTheSwitchIsOn() throws Exception {
        String key = "product.review.require-different-reviewer";
        String tag = java.util.UUID.randomUUID().toString().substring(0, 8);
        String root = body(admin.send(
                        "POST", "/api/admin/v1/catalog/categories", "{\"name\":\"Review Sep " + tag + "\"}"))
                .get("id")
                .asString();
        String leaf = body(admin.send(
                        "POST",
                        "/api/admin/v1/catalog/categories",
                        "{\"parentId\":\"" + root + "\",\"name\":\"Review Sep Leaf " + tag
                                + "\",\"taxCode\":\"txcd_99999999\"}"))
                .get("id")
                .asString();
        java.util.function.Function<String, String> submit = sku -> {
            try {
                return body(ops.send(
                                "POST",
                                "/api/admin/v1/product-library/submissions",
                                "{\"requestId\":\"rs-" + sku + "\",\"categoryId\":\"" + leaf
                                        + "\",\"familyName\":\"Sep " + sku
                                        + "\",\"variants\":[{\"type\":\"GOODS\",\"title\":\"Sep " + sku
                                        + "\",\"modelNumber\":\"SEP-" + sku + "\",\"weightLb\":2}]}"))
                        .get("id")
                        .asString();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        };
        String approve = "{\"approve\":true}";

        // 默认关闭：本人提交本人可通过
        String own = submit.apply(tag + "a");
        assertOk(ops.send("POST", "/api/admin/v1/product-reviews/submissions/" + own + "/review", approve));

        int version = jdbc.sql("SELECT version FROM sys_config WHERE config_key = ?")
                .param(key)
                .query(Integer.class)
                .single();
        assertOk(admin.send(
                "PUT",
                "/api/admin/v1/system/configs/" + key,
                "{\"value\":\"true\",\"version\":" + version + ",\"reason\":\"test\"}"));
        try {
            String next = submit.apply(tag + "b");
            HttpResponse<String> self =
                    ops.send("POST", "/api/admin/v1/product-reviews/submissions/" + next + "/review", approve);
            assertThat(self.statusCode()).as(self.body()).isEqualTo(403);
            assertThat(json.readTree(self.body()).get("code").asString()).isEqualTo("PRODUCT_SELF_REVIEW");
            assertOk(admin.send("POST", "/api/admin/v1/product-reviews/submissions/" + next + "/review", approve));
            assertThat(jdbc.sql("SELECT status FROM product_submission WHERE id = ?")
                            .param(Long.parseLong(next))
                            .query(String.class)
                            .single())
                    .isEqualTo("APPROVED");
        } finally {
            int now = jdbc.sql("SELECT version FROM sys_config WHERE config_key = ?")
                    .param(key)
                    .query(Integer.class)
                    .single();
            assertOk(admin.send(
                    "PUT",
                    "/api/admin/v1/system/configs/" + key,
                    "{\"value\":\"false\",\"version\":" + now + ",\"reason\":\"test\"}"));
        }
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

        HttpResponse<String> get(String path) throws Exception {
            return http.send(HttpRequest.newBuilder(uri(path)).GET().build(), HttpResponse.BodyHandlers.ofString());
        }

        HttpResponse<String> get(String path, String acceptLanguage) throws Exception {
            return http.send(
                    HttpRequest.newBuilder(uri(path))
                            .header("Accept-Language", acceptLanguage)
                            .GET()
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
        }

        HttpResponse<String> send(String method, String path, String body) throws Exception {
            if (xsrf() == null) {
                get("/api/buyer/v1/auth/providers");
            }
            return http.send(
                    HttpRequest.newBuilder(uri(path))
                            .header("Content-Type", "application/json")
                            .header("X-XSRF-TOKEN", xsrf())
                            .method(method, HttpRequest.BodyPublishers.ofString(body))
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

        URI uri(String path) {
            return URI.create("http://localhost:" + port + path);
        }
    }
}
