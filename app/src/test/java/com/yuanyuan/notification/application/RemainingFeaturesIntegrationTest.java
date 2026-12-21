package com.yuanyuan.notification.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.yuanyuan.SharedContainers;
import com.yuanyuan.SharedMySql;
import com.yuanyuan.config.api.JobOpsApi;
import com.yuanyuan.cs.api.GuestContactApi;
import com.yuanyuan.notification.api.NotificationSendApi;
import com.yuanyuan.notification.api.RecipientResolver;
import com.yuanyuan.search.api.CmsPageApi;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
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
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 切片 G（一期剩余功能，变更 iteration-5 #520–#559）端到端：真实 HTTP、MySQL、Redis、真实 SMTP → Mailpit。
 * 在 notification.application 包里以便直接推进分批告知（任务 bean 只在 worker）。
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.flyway.enabled=true", "management.server.port=0"})
@ActiveProfiles({"web", "test"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class RemainingFeaturesIntegrationTest {

    static final GenericContainer<?> MAILPIT = SharedContainers.mailpit();

    static {
        MAILPIT.start();
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.mail.host", MAILPIT::getHost);
        r.add("spring.mail.port", () -> MAILPIT.getMappedPort(1025));
        r.add("shop.notification.ops-email", () -> "ops@example.test");
    }

    /** 除 id 9999001 外转给真实解析；9999001 的语言是 es-US，证明发送路径按收件人语言选模板。 */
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
        @Primary
        RecipientResolver spanishRecipient(List<RecipientResolver> all) {
            RecipientResolver real = all.stream()
                    .filter(r -> r.getClass().getSimpleName().contains("UserRecipientResolver"))
                    .findFirst()
                    .orElseThrow();
            return id -> id == SPANISH_ID
                    ? Optional.of(new RecipientResolver.Recipient(id, "es@example.test", null, "es-US"))
                    : real.resolve(id);
        }
    }

    static final long SPANISH_ID = 9999001L;

    @LocalServerPort
    int port;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    JsonMapper json;

    @Autowired
    PolicyUpdateService policyUpdates;

    @Autowired
    CmsPageApi cms;

    @Autowired
    JobOpsApi jobs;

    @Autowired
    NotificationSendApi sender;

    @Autowired
    GuestContactApi guests;

    Browser admin;

    @BeforeAll
    void login() throws Exception {
        admin = new Browser();
        JsonNode first = body(admin.send(
                "POST",
                "/api/admin/v1/auth/login",
                "{\"email\":\"admin@example.test\",\"password\":\"Test-Admin-Password-1\"}"));
        HttpResponse<String> enrolled = admin.send(
                "POST",
                "/api/admin/v1/auth/mfa/enroll",
                "{\"enrollToken\":\"" + first.get("enrollToken").asString() + "\",\"totp\":\""
                        + totp(first.get("totpSecret").asString(), 0) + "\"}");
        assertThat(enrolled.statusCode()).as(enrolled.body()).isEqualTo(200);
    }

    // ---------------------------------------------------------------- 政策页

    /** 迁移脚本的正文原样进库、原样从接口出来（\、引号、en dash 都没被改）。 */
    @Test
    @Order(1)
    void seededPoliciesRoundTripThroughDatabaseAndApi() throws Exception {
        String sql;
        try (var files = Files.list(Path.of("../db/migration"))) {
            sql = Files.readString(files.filter(f -> f.toString().endsWith("__search__policy_pages.sql"))
                    .findFirst()
                    .orElseThrow());
        }
        var rows = java.util.regex.Pattern.compile(
                        "\\((\\d+)01, \\1, 1, '([^']*+(?:''[^']*+)*+)',\\n   '([^']*+(?:''[^']*+)*+)',\\n")
                .matcher(sql)
                .results()
                .toList();
        assertThat(rows).hasSize(7);
        Map<String, String> slugs = Map.of(
                "580101", "returns",
                "580102", "shipping",
                "580103", "privacy",
                "580104", "notice-at-collection",
                "580105", "terms",
                "580106", "accessibility",
                "580107", "intellectual-property");
        // 之后单页追加的版本（配送政策第 2 版 V202612226603，变更 iteration-5 #679；配送第 3 版与退货第 2 版
        // V202612229530，#804；上线前法律预审 V202612229906：配送第 4 版、退货第 3 版、其余第 2 版）：
        // 接口返回每页最新生效的版本，与 policy-cms.test.tsx 一样取全部 __search__policy_*.sql 里的最新版
        Map<String, String[]> latest = new java.util.HashMap<>(); // pageId -> {versionNo, body, effectiveAt}
        try (var files = Files.list(Path.of("../db/migration"))) {
            for (Path f : files.filter(f -> f.getFileName().toString().matches(".*__search__policy_.*\\.sql"))
                    .toList()) {
                var m = java.util.regex.Pattern.compile(
                                "[( ](\\d+), (\\d+), (\\d+), '[^']*+(?:''[^']*+)*+',\\n   '([^']*+(?:''[^']*+)*+)',\\n   '[^']*',(?: \\d,)? '([^']*)'")
                        .matcher(Files.readString(f));
                while (m.find()) {
                    String[] cur = latest.get(m.group(2));
                    if (cur == null || Integer.parseInt(m.group(3)) > Integer.parseInt(cur[0])) {
                        latest.put(m.group(2), new String[] {m.group(3), m.group(4), m.group(5)});
                    }
                }
            }
        }
        assertThat(latest).hasSize(7);
        assertThat(latest.get("580102")[0]).isEqualTo("4");
        assertThat(latest.get("580101")[0]).isEqualTo("3");
        // 品牌改名迁移（__search__vsmall_policy_rename.sql，变更 iteration-5 #640）在种子之上把正文的 Yuanyuan 换成 VS Mall
        boolean renamed =
                migrationContains("__search__vsmall_policy_rename.sql", "REPLACE(body, 'Yuanyuan', 'VS Mall')");
        // 美国站品牌再改名（__search__vsgoods_policy_rename.sql，2026-12-17）在上一步之上把 VS Mall 换成 VS Goods
        boolean renamed2 =
                migrationContains("__search__vsgoods_policy_rename.sql", "REPLACE(body, 'VS Mall', 'VS Goods')");
        for (var r : rows) {
            String[] want = latest.get(r.group(1));
            HttpResponse<String> res =
                    new Browser().send("GET", "/api/buyer/v1/policies/" + slugs.get(r.group(1)), null);
            assertThat(res.statusCode()).isEqualTo(200);
            JsonNode page = json.readTree(res.body());
            String body = want[1].replace("''", "'");
            String expected = renamed ? body.replace("Yuanyuan", "VS Mall") : body;
            assertThat(page.get("body").asString())
                    .isEqualTo(renamed2 ? expected.replace("VS Mall", "VS Goods") : expected);
            assertThat(page.get("versionNo").asInt()).isEqualTo(Integer.parseInt(want[0]));
            assertThat(page.get("effectiveAt").asString())
                    .startsWith(want[2].substring(0, 16).replace(' ', 'T'));
            assertThat(res.headers().firstValue("Set-Cookie")).isEmpty();
        }
        Browser buyer = new Browser();
        assertThat(buyer.send("GET", "/api/buyer/v1/policies/nope", null).statusCode())
                .isEqualTo(404);
        // 帮助中心不含政策页；政策接口不含帮助页
        assertThat(buyer.send("GET", "/api/buyer/v1/help/articles/terms", null).statusCode())
                .isEqualTo(404);
        assertThat(buyer.send("GET", "/api/buyer/v1/policies/refund-timing", null)
                        .statusCode())
                .isEqualTo(404);
        assertThat(buyer.send("GET", "/api/buyer/v1/help/articles", null).body())
                .doesNotContain("\"terms\"");
    }

    private JsonNode policyDetail(String slug) throws Exception {
        for (JsonNode p : body(admin.send("GET", "/api/admin/v1/cms/pages", null))) {
            if (slug.equals(p.get("slug").asString())) {
                return p;
            }
        }
        throw new AssertionError(slug);
    }

    @Test
    @Order(2)
    void policyPublishingRules() throws Exception {
        JsonNode p = policyDetail("accessibility");
        String id = p.get("id").asString();
        assertThat(p.get("type").asString()).isEqualTo("POLICY");
        // 不能下线
        assertThat(code(admin.send(
                        "POST",
                        "/api/admin/v1/cms/pages/" + id + "/archive",
                        "{\"archived\":true,\"version\":" + p.get("version").asInt() + "}")))
                .isEqualTo("CMS_PAGE_POLICY_NOT_ARCHIVABLE");
        // 不合法模板存不进去
        assertThat(code(admin.send(
                        "PUT",
                        "/api/admin/v1/cms/pages/" + id + "/draft",
                        json.writeValueAsString(Map.of(
                                "title", "Accessibility Statement",
                                "body", "<script>alert(1)</script>",
                                "version", p.get("version").asInt())))))
                .isEqualTo("CMS_PAGE_INVALID");
        // 帮助文章不能标重大变更
        JsonNode help = policyDetail("refund-timing");
        HttpResponse<String> draft = admin.send(
                "PUT",
                "/api/admin/v1/cms/pages/" + help.get("id").asString() + "/draft",
                json.writeValueAsString(Map.of(
                        "title",
                        "x",
                        "body",
                        "y",
                        "version",
                        help.get("version").asInt())));
        assertThat(draft.statusCode()).isEqualTo(200);
        assertThat(code(admin.send(
                        "POST",
                        "/api/admin/v1/cms/pages/" + help.get("id").asString() + "/publish",
                        json.writeValueAsString(Map.of(
                                "materialChange",
                                true,
                                "version",
                                body(draft).get("page").get("version").asInt())))))
                .isEqualTo("CMS_PAGE_INVALID");
    }

    /** 定时发布 Terms：发布时告知（生效日写进邮件），到点才变条款版本、才对买家生效，通告只一次。 */
    @Test
    @Order(3)
    void scheduledMaterialTermsNotifyAtPublishAndTakeEffectLater() throws Exception {
        JsonNode p = policyDetail("terms");
        String id = p.get("id").asString();
        String oldVersion = termsVersion();
        JsonNode draft = body(admin.send(
                "PUT",
                "/api/admin/v1/cms/pages/" + id + "/draft",
                json.writeValueAsString(Map.of(
                        "title",
                        "Terms of Use",
                        "body",
                        "<p>New terms from {{legal.entityName}}</p>",
                        "version",
                        p.get("version").asInt()))));
        Instant effective = Instant.now().plus(Duration.ofDays(30));
        body(admin.send(
                "POST",
                "/api/admin/v1/cms/pages/" + id + "/publish",
                json.writeValueAsString(Map.of(
                        "effectiveAt",
                        effective.toString(),
                        "materialChange",
                        true,
                        "version",
                        draft.get("page").get("version").asInt()))));
        // 到点前：买家仍看旧版，条款版本不变
        assertThat(new Browser()
                        .send("GET", "/api/buyer/v1/policies/terms", null)
                        .body())
                .doesNotContain("New terms");
        assertThat(cms.announceDueVersions()).isZero();
        assertThat(termsVersion()).isEqualTo(oldVersion);
        // 重大变更登记了批次
        await().atMost(Duration.ofSeconds(20)).until(() -> broadcastStatus("terms") != null);

        // 到点
        // 数据库时钟可能比 JVM 快几毫秒：往前拨一分钟
        jdbc.sql(
                        "UPDATE cms_page_version v JOIN cms_page p ON p.id = v.page_id"
                                + " SET v.effective_at = UTC_TIMESTAMP(3) - INTERVAL 1 MINUTE WHERE p.slug = 'terms' AND v.version_no = 3")
                .update();
        assertThat(cms.announceDueVersions()).isEqualTo(1);
        assertThat(cms.announceDueVersions()).isZero();
        assertThat(new Browser()
                        .send("GET", "/api/buyer/v1/policies/terms", null)
                        .body())
                .contains("New terms");
        String today = java.time.LocalDate.now(java.time.ZoneId.of("America/Los_Angeles"))
                .toString();
        assertThat(oldVersion).isNotEqualTo(today);
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(termsVersion()).isEqualTo(today));
        // 第二次事件不是重大变更：批次数不增加
        assertThat(jdbc.sql("SELECT COUNT(*) FROM notification_broadcast WHERE slug = 'terms'")
                        .query(Long.class)
                        .single())
                .isEqualTo(1);
    }

    private String termsVersion() {
        return jdbc.sql("SELECT config_value FROM sys_config WHERE config_key = 'site.legal.terms-version'")
                .query(String.class)
                .single();
    }

    private String broadcastStatus(String slug) {
        return jdbc.sql("SELECT status FROM notification_broadcast WHERE slug = :s ORDER BY id DESC LIMIT 1")
                .param("s", slug)
                .query(String.class)
                .optional()
                .orElse(null);
    }

    /** 分批限速：每轮不超过额度，断点续发不重复；注销买家不发；真实 SMTP 到 Mailpit。 */
    @Test
    @Order(4)
    void policyUpdateIsBatchedResumableAndReachesRealSmtp() throws Exception {
        String tag = "pol" + UUID.randomUUID().toString().substring(0, 6);
        List<String> emails = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            String email = tag + i + "@example.test";
            emails.add(email);
            insertBuyer(7000000L + i, email, "NORMAL");
        }
        insertBuyer(7000009L, tag + "closed@example.test", "CLOSED");
        jdbc.sql("UPDATE sys_config SET config_value = '2', version = version + 1"
                        + " WHERE config_key = 'notification.policy-update.batch-per-minute'")
                .update();
        jdbc.sql("DELETE FROM notification_broadcast").update();
        jdbc.sql("""
                INSERT INTO notification_broadcast
                 (event_id, template_code, slug, version_no, effective_at, status, cursor_id, created_at, updated_at)
                VALUES ('e-batch', 'POLICY_UPDATE', 'privacy', 9, '2027-03-05 20:00:00', 'RUNNING', 6999999,
                        UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))""").update();
        // 配置快照 30 秒：等它读到 2
        await().atMost(Duration.ofSeconds(45)).until(() -> policyUpdates.currentBatchSize() == 2);

        policyUpdates.dispatchBatch();
        assertThat(sentCount(tag)).isEqualTo(2);
        // 崩溃重跑：游标退回，同样的人不会收到第二封
        jdbc.sql("UPDATE notification_broadcast SET cursor_id = 6999999 WHERE event_id = 'e-batch'")
                .update();
        policyUpdates.dispatchBatch();
        assertThat(sentCount(tag)).isEqualTo(2);
        policyUpdates.dispatchBatch();
        assertThat(sentCount(tag)).isEqualTo(4);
        policyUpdates.dispatchBatch();
        assertThat(sentCount(tag)).isEqualTo(5);
        policyUpdates.dispatchBatch();
        assertThat(broadcastStatus("privacy")).isEqualTo("DONE");

        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
            JsonNode found = mailpit("to:" + emails.get(0));
            assertThat(found.get("messages_count").asInt()).isEqualTo(1);
            assertThat(found.get("messages").get(0).get("Subject").asString())
                    .isEqualTo("We are updating our Privacy Policy");
            String text = mailpitText(found.get("messages").get(0).get("ID").asString());
            assertThat(text).contains("March 5, 2027").contains("/policies/privacy");
        });
        assertThat(mailpit("to:" + tag + "closed@example.test")
                        .get("messages_count")
                        .asInt())
                .isZero();
        JsonNode progress = body(admin.send("GET", "/api/admin/v1/notification/broadcasts", null));
        assertThat(progress.get(0).get("status").asString()).isEqualTo("DONE");
    }

    private int sentCount(String tag) {
        return jdbc.sql("SELECT COUNT(*) FROM notification_send_log l WHERE l.template_code = 'POLICY_UPDATE'"
                        + " AND l.event_id = 'POLICY_UPDATE:privacy:9' AND l.status = 'SENT'"
                        + " AND l.recipient_id BETWEEN 7000000 AND 7000009")
                .query(Integer.class)
                .single();
    }

    private void insertBuyer(long id, String email, String status) {
        jdbc.sql("""
                INSERT INTO `user` (id, email, status, register_source, created_at, updated_at)
                VALUES (:id, :email, :status, 'OTP', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))""")
                .param("id", id)
                .param("email", email)
                .param("status", status)
                .update();
    }

    // ---------------------------------------------------------------- 条件、语言、日志

    private JsonNode mapping(String template) throws Exception {
        for (JsonNode m : body(admin.send("GET", "/api/admin/v1/notification/mappings", null))) {
            if (template.equals(m.get("templateCode").asString())) {
                return m;
            }
        }
        throw new AssertionError(template);
    }

    private HttpResponse<String> updateCondition(JsonNode m, String expr) throws Exception {
        return admin.send(
                "PUT",
                "/api/admin/v1/notification/mappings/" + m.get("id").asString(),
                json.writeValueAsString(Map.of(
                        "enabled",
                        true,
                        "channels",
                        List.of("EMAIL"),
                        "filterExpr",
                        expr,
                        "version",
                        m.get("version").asInt())));
    }

    @Test
    @Order(5)
    void conditionsAreValidatedOnSaveAndApplyWhenSending() throws Exception {
        JsonNode m = mapping("CASE_SLA_ESCALATED");
        assertThat(code(updateCondition(m, "T(java.lang.Runtime).getRuntime()")))
                .isEqualTo("NOTIFY_TEMPLATE_INVALID");
        assertThat(code(updateCondition(m, "noSuchVariable == 1"))).isEqualTo("NOTIFY_TEMPLATE_INVALID");
        assertThat(code(updateCondition(mapping("ORDER_CONFIRMED"), "tag:x"))).isEqualTo("NOTIFY_TEMPLATE_INVALID");
        HttpResponse<String> ok = updateCondition(m, "level == 2 || queue in (VIP, \"Big Accounts\")");
        assertThat(ok.statusCode()).as(ok.body()).isEqualTo(200);
        // 种子里的 condition_expr 是代码判定的说明，不参与发送
        assertThat(mapping("SHIPMENT_DELAYED").get("conditionExpr").asString()).isEqualTo("consentRequired == false");
        assertThat(mapping("SHIPMENT_DELAYED").get("filterExpr").asString()).isEmpty();
        assertThat(mapping("CASE_SLA_ESCALATED").get("filterExpr").asString()).contains("level == 2");

        Map<String, String> vars = Map.of(
                "caseNo",
                "C1",
                "level",
                "1",
                "breach",
                "x",
                "role",
                "r",
                "queue",
                "Normal",
                "priority",
                "P3",
                "adminUrl",
                "http://a");
        var skipped = sender.sendForEvent(new NotificationSendApi.SendNowCommand(
                "cond-1", "CASE_SLA_ESCALATED", "EMAIL", "OPS", 0, "cond@example.test", vars));
        assertThat(skipped.status()).isEqualTo("SUPPRESSED");
        assertThat(jdbc.sql("SELECT error_code FROM notification_send_log WHERE event_id = 'cond-1'")
                        .query(String.class)
                        .single())
                .isEqualTo("NOTIFY_CONDITION_NOT_MET");
        // 重投幂等
        assertThat(sender.sendForEvent(new NotificationSendApi.SendNowCommand(
                                "cond-1", "CASE_SLA_ESCALATED", "EMAIL", "OPS", 0, "cond@example.test", vars))
                        .status())
                .isEqualTo("SUPPRESSED");
        Map<String, String> match = new java.util.HashMap<>(vars);
        match.put("level", "2");
        assertThat(sender.sendForEvent(new NotificationSendApi.SendNowCommand(
                                "cond-2", "CASE_SLA_ESCALATED", "EMAIL", "OPS", 0, "cond@example.test", match))
                        .status())
                .isEqualTo("SENT");
        // 库里的表达式被手改坏：照发（多发好过漏发）
        jdbc.sql("UPDATE event_template_mapping SET filter_expr = '((' WHERE template_code = 'CASE_SLA_ESCALATED'")
                .update();
        assertThat(sender.sendForEvent(new NotificationSendApi.SendNowCommand(
                                "cond-3", "CASE_SLA_ESCALATED", "EMAIL", "OPS", 0, "cond@example.test", vars))
                        .status())
                .isEqualTo("SENT");
        jdbc.sql("UPDATE event_template_mapping SET filter_expr = '' WHERE template_code = 'CASE_SLA_ESCALATED'")
                .update();
    }

    @Test
    @Order(6)
    void newLocaleIsDraftedPublishedAndChosenByRecipientLocale() throws Exception {
        String base = "/api/admin/v1/notification/templates/CS_CASE_RECEIVED/EMAIL";
        assertThat(code(admin.send("POST", base + "/locales", "{\"locale\":\"spanish\"}")))
                .isEqualTo("NOTIFY_TEMPLATE_INVALID");
        JsonNode draft =
                body(admin.send("POST", base + "/locales", "{\"sourceLocale\":\"en-US\",\"locale\":\"es-US\"}"));
        assertThat(draft.get("locale").asString()).isEqualTo("es-US");
        assertThat(draft.get("versions").get(0).get("status").asString()).isEqualTo("DRAFT");
        assertThat(draft.get("variables")).isNotEmpty();
        assertThat(code(admin.send("POST", base + "/locales", "{\"locale\":\"es-US\"}")))
                .isEqualTo("NOTIFY_TEMPLATE_CONFLICT");
        String expected = draft.get("versions").get(0).get("updatedAt").asString();
        // 变量仍受来源语言约束
        JsonNode bad = body(admin.send(
                "PUT",
                base + "/draft?locale=es-US",
                json.writeValueAsString(Map.of(
                        "subject",
                        "Hola {{caseNo}}",
                        "body",
                        "Recibido {{caseNo}}",
                        "expectedDraftUpdatedAt",
                        expected))));
        String saved = bad.get("versions").get(0).get("updatedAt").asString();
        assertThat(code(admin.send(
                        "PUT",
                        base + "/draft?locale=es-US",
                        json.writeValueAsString(
                                Map.of("subject", "Hola {{nope}}", "body", "x", "expectedDraftUpdatedAt", saved)))))
                .isEqualTo("NOTIFY_TEMPLATE_INVALID");
        // 未发布前谁都收不到西语
        sender.sendNow(new NotificationSendApi.SendNowCommand(
                "loc-0", "CS_CASE_RECEIVED", "EMAIL", "BUYER", SPANISH_ID, "es@example.test", Map.of("caseNo", "C9")));
        assertThat(localeOf("loc-0")).isEqualTo("en-US");
        body(admin.send(
                "POST",
                base + "/publish?locale=es-US",
                json.writeValueAsString(Map.of("draftVersion", 1, "expectedDraftUpdatedAt", saved))));
        // 西语收件人选西语，英语收件人仍用 en-US（版本号跨语言也不串）
        sender.sendNow(new NotificationSendApi.SendNowCommand(
                "loc-1", "CS_CASE_RECEIVED", "EMAIL", "BUYER", SPANISH_ID, "es@example.test", Map.of("caseNo", "C9")));
        assertThat(localeOf("loc-1")).isEqualTo("es-US");
        await().atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> assertThat(mailpit("subject:\"Hola C9\"")
                                .get("messages_count")
                                .asInt())
                        .isEqualTo(1));
        insertBuyer(7000100L, "en-locale@example.test", "NORMAL");
        sender.sendNow(new NotificationSendApi.SendNowCommand(
                "loc-2",
                "CS_CASE_RECEIVED",
                "EMAIL",
                "BUYER",
                7000100L,
                "en-locale@example.test",
                Map.of("caseNo", "C9")));
        assertThat(localeOf("loc-2")).isEqualTo("en-US");
    }

    private String localeOf(String requestId) {
        return jdbc.sql("SELECT template_locale FROM notification_send_log WHERE event_id = :e")
                .param("e", requestId)
                .query(String.class)
                .single();
    }

    @Test
    @Order(7)
    void sendLogSearchHashesEmailMasksAndAudits() throws Exception {
        String base = "/api/admin/v1/notification/send-log";
        assertThat(code(admin.send("GET", base, null))).isEqualTo("NOTIFY_LOG_QUERY_INVALID");
        String email = "COND@example.test";
        JsonNode page = body(admin.send(
                "GET", base + "?email=" + URLEncoder.encode(email, StandardCharsets.UTF_8) + "&size=50", null));
        assertThat(page.get("total").asInt()).isGreaterThanOrEqualTo(3);
        JsonNode first = page.get("items").get(0);
        assertThat(first.get("addressHashPrefix").asString()).hasSize(8);
        assertThat(page.toString()).doesNotContain("cond@example.test");
        JsonNode byTemplate =
                body(admin.send("GET", base + "?templateCode=CASE_SLA_ESCALATED&status=SUPPRESSED", null));
        assertThat(byTemplate.get("items").get(0).get("errorCode").asString()).isEqualTo("NOTIFY_CONDITION_NOT_MET");
        String detail = jdbc.sql(
                        "SELECT CAST(detail AS CHAR) FROM operation_log WHERE action = 'notification:log:search'"
                                + " ORDER BY created_at LIMIT 1 OFFSET 0")
                .query(String.class)
                .single();
        assertThat(detail).doesNotContainIgnoringCase("cond@example.test");
    }

    // ---------------------------------------------------------------- CMP

    @Test
    @Order(8)
    void consentConfigBumpsVersionWithTextAndReachesSiteSettings() throws Exception {
        String base = "/api/admin/v1/privacy/consent-config";
        JsonNode c = body(admin.send("GET", base, null));
        assertThat(c.get("textVersion").asString()).isEqualTo("cookie-v1");
        JsonNode site = body(new Browser().send("GET", "/api/buyer/v1/site/settings", null));
        assertThat(site.get("consentBannerEnabled").asBoolean()).isTrue();
        assertThat(site.get("consentBody").isNull()).isTrue();
        assertThat(code(admin.send(
                        "PUT",
                        base,
                        json.writeValueAsString(Map.of(
                                "bannerEnabled",
                                true,
                                "title",
                                "<b>x</b>",
                                "body",
                                "",
                                "version",
                                c.get("version").asInt())))))
                .isEqualTo("CONFIG_VALUE_INVALID");
        // 只改开关：版本不变
        JsonNode off = body(admin.send(
                "PUT",
                base,
                json.writeValueAsString(Map.of(
                        "bannerEnabled",
                        false,
                        "title",
                        "",
                        "body",
                        "",
                        "version",
                        c.get("version").asInt()))));
        assertThat(off.get("textVersion").asString()).isEqualTo("cookie-v1");
        assertThat(off.get("bannerEnabled").asBoolean()).isFalse();
        // 改文案：版本升
        JsonNode changed = body(admin.send(
                "PUT",
                base,
                json.writeValueAsString(Map.of(
                        "bannerEnabled",
                        true,
                        "title",
                        "Cookies",
                        "body",
                        "We use cookies.",
                        "version",
                        off.get("version").asInt()))));
        assertThat(changed.get("textVersion").asString()).isEqualTo("cookie-v2");
        // 旧版本号：冲突，整笔回滚
        assertThat(code(admin.send(
                        "PUT",
                        base,
                        json.writeValueAsString(Map.of(
                                "bannerEnabled",
                                true,
                                "title",
                                "Other",
                                "body",
                                "Other",
                                "version",
                                off.get("version").asInt())))))
                .isEqualTo("CONFIG_VERSION_CONFLICT");
        assertThat(body(admin.send("GET", base, null)).get("title").asString()).isEqualTo("Cookies");
        // 买家站带新版本留证：用户模块接受新版本号，同意记录里是 cookie-v2（同意证据链不断）
        Browser visitor = new Browser();
        HttpResponse<String> consent = visitor.send(
                "POST",
                "/api/buyer/v1/privacy/consents",
                "{\"visitorId\":\"visitor-g-0001\",\"analytics\":false,\"advertising\":false,"
                        + "\"textVersion\":\"cookie-v2\",\"source\":\"BANNER\"}");
        assertThat(consent.statusCode()).as(consent.body()).isBetween(200, 299);
        assertThat(jdbc.sql(
                                "SELECT COUNT(*) FROM consent_record WHERE subject_id = 'visitor-g-0001' AND text_version = 'cookie-v2'")
                        .query(Long.class)
                        .single())
                .isGreaterThan(0);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM operation_log WHERE action = 'privacy:consent-config:update'")
                        .query(Long.class)
                        .single())
                .isEqualTo(2);
    }

    // ---------------------------------------------------------------- 任务大盘

    @Test
    @Order(9)
    void jobDashboardShowsProcessedAndMaxOverdueAndReplayIsAudited() throws Exception {
        Instant now = Instant.now();
        jobs.register(List.of(
                new JobOpsApi.JobRegistration("trade.pay-timeout-close", "0 * * * * *", 60, true),
                new JobOpsApi.JobRegistration("report.amount-check", "x", 86400, true),
                new JobOpsApi.JobRegistration("fulfillment.delay-consent", "x", 3600, true)));
        jobs.recordFinished(new JobOpsApi.JobFinished(
                "trade.pay-timeout-close", now.minusSeconds(1), now, true, null, false, 7L, 2));
        jobs.recordFinished(new JobOpsApi.JobFinished(
                "trade.pay-timeout-close", now.minusSeconds(1), now, true, null, false, 3L, 0));
        jobs.recordFinished(
                new JobOpsApi.JobFinished("report.amount-check", now.minusSeconds(1), now, true, null, false));
        // 一张过期 1 小时的待付款父单：最大超期至少 3500 秒
        jdbc.sql("""
                INSERT INTO parent_order (id, parent_order_no, user_id, source, biz_type, total_item_amount, total_pay_amount,
                                          pay_status, pay_deadline, submit_token, created_at, updated_at)
                VALUES (88800001, 'PJOBTEST1', 1, 'CART', 'NORMAL', 1.00, 1.00, 'UNPAID',
                        UTC_TIMESTAMP(3) - INTERVAL 1 HOUR, 'jobtest', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))""").update();
        JsonNode list = body(admin.send("GET", "/api/admin/v1/system/jobs", null));
        JsonNode pay = find(list, "trade.pay-timeout-close");
        assertThat(pay.get("processedToday").asLong()).isEqualTo(10);
        assertThat(pay.get("lastProcessed").asLong()).isEqualTo(3);
        assertThat(pay.get("itemsFailedToday").asLong()).isEqualTo(2);
        assertThat(pay.get("maxOverdueSeconds").asLong()).isGreaterThanOrEqualTo(3500);
        assertThat(pay.get("replayable").asBoolean()).isTrue();
        // 没上报的任务显示空，不是 0；没有截止字段的任务没有最大超期
        JsonNode amount = find(list, "report.amount-check");
        assertThat(amount.get("processedToday").isNull()).isTrue();
        assertThat(amount.get("maxOverdueSeconds").isNull()).isTrue();
        assertThat(amount.get("replayable").asBoolean()).isFalse();
        // 没有积压 = 0
        assertThat(find(list, "fulfillment.delay-consent")
                        .get("maxOverdueSeconds")
                        .asLong())
                .isZero();
        jdbc.sql("DELETE FROM parent_order WHERE parent_order_no = 'PJOBTEST1'").update();

        assertThat(code(admin.send(
                        "POST",
                        "/api/admin/v1/system/jobs/report.amount-check/replay",
                        "{\"bizNo\":\"X\",\"reason\":\"r\"}")))
                .isEqualTo("CONFIG_JOB_REPLAY_UNSUPPORTED");
        assertThat(code(admin.send(
                        "POST", "/api/admin/v1/system/jobs/trade.pay-timeout-close/replay", "{\"bizNo\":\"X\"}")))
                .isEqualTo("COMMON_INVALID_ARGUMENT");
        for (String job : List.of(
                "trade.pay-timeout-close",
                "trade.auto-complete",
                "aftersale.timeout",
                "fulfillment.ship-overdue",
                "fulfillment.delay-consent")) {
            JsonNode r = body(admin.send(
                    "POST", "/api/admin/v1/system/jobs/" + job + "/replay", "{\"bizNo\":\"NOPE\",\"reason\":\"客诉\"}"));
            assertThat(r.get("outcome").asString()).as(job).isEqualTo("NOT_FOUND");
        }
        assertThat(jdbc.sql("SELECT COUNT(*) FROM operation_log WHERE action = 'system:job:replay'")
                        .query(Long.class)
                        .single())
                .isEqualTo(5);
    }

    private static JsonNode find(JsonNode list, String job) {
        for (JsonNode n : list) {
            if (job.equals(n.get("job").asString())) {
                return n;
            }
        }
        throw new AssertionError(job);
    }

    @Test
    @Order(10)
    void dashboardCountsFailingJobs() throws Exception {
        Instant now = Instant.now();
        jobs.recordFinished(new JobOpsApi.JobFinished(
                "report.amount-check", now.minusSeconds(1), now, false, "java.lang.IllegalStateException", false));
        await().atMost(Duration.ofSeconds(45)).untilAsserted(() -> {
            JsonNode d = body(admin.send("GET", "/api/admin/v1/dashboard", null));
            assertThat(d.toString()).contains("JOB_FAILING");
            boolean hit = false;
            for (JsonNode group : d.get("todos")) {
                if ("JOB_FAILING".equals(group.path("type").asString())
                        && group.path("count").asLong() > 0) {
                    hit = true;
                }
            }
            assertThat(hit).isTrue();
        });
    }

    // ---------------------------------------------------------------- 税务

    @Test
    @Order(11)
    void taxZipRatesAndCodeMappings() throws Exception {
        JsonNode settings = body(admin.send("GET", "/api/admin/v1/tax/settings", null));
        JsonNode zip = null;
        for (JsonNode s : settings.get("settings")) {
            if ("tax.fallback.zip-rates".equals(s.get("key").asString())) {
                zip = s;
            }
        }
        assertThat(zip).isNotNull();
        assertThat(code(admin.send(
                        "PUT",
                        "/api/admin/v1/tax/settings/tax.fallback.zip-rates",
                        json.writeValueAsString(Map.of(
                                "value",
                                "{\"CA\":{\"9A\":\"9\"}}",
                                "version",
                                zip.get("version").asInt())))))
                .isEqualTo("CONFIG_VALUE_INVALID");
        assertThat(admin.send(
                                "PUT",
                                "/api/admin/v1/tax/settings/tax.fallback.zip-rates",
                                json.writeValueAsString(Map.of(
                                        "value",
                                        "{\"CA\":{\"900\":\"9.50\"}}",
                                        "version",
                                        zip.get("version").asInt())))
                        .statusCode())
                .isEqualTo(200);

        jdbc.sql("""
                INSERT INTO category (id, parent_id, level, path, name, is_leaf, sort, status, tax_code, created_at, updated_at)
                VALUES (8880001, 0, 1, '/8880001/', 'TaxMapRoot', 1, 0, 'ENABLED', NULL, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))""").update();
        JsonNode rows = body(admin.send("GET", "/api/admin/v1/tax/code-mappings", null));
        assertThat(rows.toString()).contains("TaxMapRoot");
        assertThat(code(admin.send("PUT", "/api/admin/v1/tax/code-mappings/8880001", "{\"taxCode\":\"BAD\"}")))
                .isEqualTo("CONFIG_VALUE_INVALID");
        JsonNode saved = body(admin.send(
                "PUT",
                "/api/admin/v1/tax/code-mappings/8880001",
                "{\"taxCode\":\"txcd_99999999\",\"reason\":\"初始化\"}"));
        assertThat(saved.get("taxCode").asString()).isEqualTo("txcd_99999999");
        assertThat(jdbc.sql("SELECT tax_code FROM category WHERE id = 8880001")
                        .query(String.class)
                        .single())
                .isEqualTo("txcd_99999999");
        assertThat(jdbc.sql("SELECT COUNT(*) FROM operation_log WHERE action = 'tax:code-mapping:update'")
                        .query(Long.class)
                        .single())
                .isEqualTo(1);
        assertThat(admin.send("PUT", "/api/admin/v1/tax/code-mappings/1234", "{\"taxCode\":\"\"}")
                        .statusCode())
                .isEqualTo(404);
    }

    // ---------------------------------------------------------------- 游客回复

    @Test
    @Order(12)
    void guestReplyGoesToTheEncryptedAddressIdempotentlyWithoutPlaintext() throws Exception {
        String email = "guest" + UUID.randomUUID().toString().substring(0, 6) + "@example.test";
        GuestContactApi.GuestContactResult created = guests.submit(new GuestContactApi.GuestContactCommand(
                UUID.randomUUID().toString(), email, "Pat", GuestContactApi.TOPIC_CONTACT, null, "Hi", "Question"));
        String caseNo = created.caseNo();
        String path = "/api/admin/v1/cs/cases/" + caseNo + "/guest-reply";
        String body = "{\"requestId\":\"r1\",\"content\":\"Here is the answer <b>now</b> $1 {{x}}\"}";
        JsonNode r = body(admin.send("POST", path, body));
        assertThat(r.get("deliveryStatus").asString()).isEqualTo("SENT");
        // 双击：不重复写时间线、不重复发信
        assertThat(body(admin.send("POST", path, body)).get("deliveryStatus").asString())
                .isEqualTo("SENT");
        assertThat(jdbc.sql("SELECT COUNT(*) FROM cs_case_event WHERE case_no = :c AND event_type = 'REPLY'")
                        .param("c", caseNo)
                        .query(Long.class)
                        .single())
                .isEqualTo(1);
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
            JsonNode found = mailpit("to:" + email + " subject:\"Reply to your request\"");
            assertThat(found.get("messages_count").asInt()).isEqualTo(1);
            assertThat(mailpitText(found.get("messages").get(0).get("ID").asString()))
                    .contains("Here is the answer");
        });
        // 审计与发送日志都没有明文地址，审计没有正文
        String audit = jdbc.sql(
                        "SELECT CAST(detail AS CHAR) FROM operation_log WHERE action = 'cs:guest:reply' AND target_id = :c LIMIT 1")
                .param("c", caseNo)
                .query(String.class)
                .single();
        assertThat(audit).doesNotContain(email).doesNotContain("answer");
        assertThat(jdbc.sql("SELECT COUNT(*) FROM notification_send_log WHERE address_hash = :e")
                        .param("e", email)
                        .query(Long.class)
                        .single())
                .isZero();
        // 回复是可重投的（不进 NOT_RETRIED）；重发载荷发完已删除
        assertThat(SyncRetryPayloads.NOT_RETRIED).doesNotContain("CS_GUEST_REPLY");
        assertThat(jdbc.sql("SELECT COUNT(*) FROM notification_retry_payload WHERE template_code = 'CS_GUEST_REPLY'")
                        .query(Long.class)
                        .single())
                .isZero();
        // 买家工单与不存在的工单：404
        assertThat(admin.send("POST", "/api/admin/v1/cs/cases/NOPE/guest-reply", body)
                        .statusCode())
                .isEqualTo(404);
        // 空内容不写时间线（事务回滚，幂等登记也回滚）
        assertThat(admin.send("POST", path, "{\"requestId\":\"r2\",\"content\":\" \"}")
                        .statusCode())
                .isEqualTo(400);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM cs_guest_reply WHERE case_no = :c")
                        .param("c", caseNo)
                        .query(Long.class)
                        .single())
                .isEqualTo(1);
    }

    // ---------------------------------------------------------------- MSRP 依据文件

    @Test
    @Order(13)
    void msrpEvidenceUploadValidation() throws Exception {
        assertThat(code(admin.send(
                        "POST",
                        "/api/admin/v1/prices/msrp/evidence-uploads",
                        "{\"offerId\":\"1\",\"contentType\":\"text/html\",\"contentLength\":10}")))
                .isEqualTo("COMMON_INVALID_ARGUMENT");
        assertThat(code(admin.send(
                        "POST",
                        "/api/admin/v1/prices/msrp/evidence-uploads",
                        "{\"offerId\":\"1\",\"contentType\":\"application/pdf\",\"contentLength\":99999999}")))
                .isEqualTo("COMMON_INVALID_ARGUMENT");
        assertThat(code(admin.send(
                        "POST", "/api/admin/v1/prices/msrp/1/evidence-url", "{\"fileKey\":\"product/public.png\"}")))
                .isEqualTo("COMMON_INVALID_ARGUMENT");
    }

    // ---------------------------------------------------------------- 通知小改（#552、#553）

    @Autowired
    org.springframework.context.ApplicationEventPublisher events;

    @Autowired
    org.springframework.transaction.support.TransactionTemplate tx;

    private void publish(Object event) {
        tx.executeWithoutResult(s -> events.publishEvent(event));
    }

    private String sendStatus(String requestId) {
        return jdbc.sql("SELECT status FROM notification_send_log WHERE event_id = :e AND channel = 'EMAIL'")
                .param("e", requestId)
                .query(String.class)
                .optional()
                .orElse(null);
    }

    /** 赔付券（含退款补发）到期提醒是交易类：没有营销同意也发；营销券没同意不发（#485 闸门不变）。 */
    @Test
    @Order(14)
    void compensationCouponExpiryIsTransactionalButMarketingCouponNeedsConsent() throws Exception {
        String email = "coupon" + UUID.randomUUID().toString().substring(0, 6) + "@example.test";
        insertBuyer(7000200L, email, "NORMAL");
        Instant validTo = Instant.parse("2027-01-15T08:00:00Z");
        publish(new com.yuanyuan.events.promotion.CouponExpiring(
                "ce-1", "91", Instant.now(), 91L, 7000200L, "$20 store credit", validTo, "COMPENSATION", null));
        publish(new com.yuanyuan.events.promotion.CouponExpiring(
                "ce-2", "92", Instant.now(), 92L, 7000200L, "10% off", validTo, "CLAIM", null));
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            assertThat(sendStatus("COUPON_NOTICE_SERVICE:91")).isEqualTo("SENT");
            assertThat(sendStatus("COUPON_NOTICE:92")).isEqualTo("SUPPRESSED");
        });
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
            JsonNode found = mailpit("to:" + email);
            assertThat(found.get("messages_count").asInt()).isEqualTo(1);
            assertThat(found.get("messages").get(0).get("Subject").asString())
                    .isEqualTo("Your store credit expires soon");
            String text = mailpitText(found.get("messages").get(0).get("ID").asString());
            assertThat(text)
                    .contains("$20 store credit")
                    .contains("Jan 15, 2027")
                    .doesNotContain("nsubscribe");
        });
    }

    /** 退款永久失败转线下：买家收到交易类邮件与站内信，只一次；可重试的失败不打扰买家。 */
    @Test
    @Order(15)
    void permanentRefundFailureTellsTheBuyerOnce() throws Exception {
        String email = "refund" + UUID.randomUUID().toString().substring(0, 6) + "@example.test";
        insertBuyer(7000300L, email, "NORMAL");
        jdbc.sql("""
                INSERT INTO notification_order_digest (id, parent_order_no, order_no, kind, user_id, expected_count, payload, created_at)
                VALUES (88800301, 'PREFUND1', '', 'CREATED', 7000300, 0, '{}', UTC_TIMESTAMP(3))""").update();
        com.yuanyuan.common.Money amount = com.yuanyuan.common.Money.usd("42.50");
        publish(new com.yuanyuan.events.payment.RefundFailed(
                "rf-0",
                "AS1",
                Instant.now(),
                "RF1",
                "AFTERSALE",
                "PAY1",
                "PREFUND1",
                amount,
                "card_declined",
                false,
                "self.vsmall.2c"));
        publish(new com.yuanyuan.events.payment.RefundFailed(
                "rf-1",
                "AS1",
                Instant.now(),
                "RF1",
                "AFTERSALE",
                "PAY1",
                "PREFUND1",
                amount,
                "account_closed",
                true,
                "self.vsmall.2c"));
        publish(new com.yuanyuan.events.payment.RefundFailed(
                "rf-2",
                "AS1",
                Instant.now(),
                "RF1",
                "AFTERSALE",
                "PAY1",
                "PREFUND1",
                amount,
                "account_closed",
                true,
                "self.vsmall.2c"));
        await().atMost(Duration.ofSeconds(30))
                .untilAsserted(() ->
                        assertThat(sendStatus("REFUND_OFFLINE_REQUIRED:RF1")).isEqualTo("SENT"));
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
            JsonNode found = mailpit("to:" + email);
            assertThat(found.get("messages_count").asInt()).isEqualTo(1);
            String text = mailpitText(found.get("messages").get(0).get("ID").asString());
            assertThat(text)
                    .contains("$42.50")
                    .contains("PREFUND1")
                    .contains("check or bank transfer")
                    .doesNotContain("account_closed");
        });
        assertThat(jdbc.sql("SELECT COUNT(*) FROM inbox_message WHERE recipient_id = 7000300")
                        .query(Long.class)
                        .single())
                .isEqualTo(1);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM notification_send_log WHERE recipient_id = 7000300")
                        .query(Long.class)
                        .single())
                .isEqualTo(2);
    }

    // ---------------------------------------------------------------- 工具

    static String totp(String secret, int offset) throws Exception {
        java.lang.reflect.Method m =
                Class.forName("com.yuanyuan.user.domain.Totp").getMethod("code", String.class, long.class);
        long step = Instant.now().getEpochSecond() / 30 + offset;
        return (String) m.invoke(null, secret, step);
    }

    private JsonNode mailpit(String query) throws Exception {
        HttpResponse<String> r = HttpClient.newHttpClient()
                .send(
                        HttpRequest.newBuilder(URI.create("http://" + MAILPIT.getHost() + ":"
                                        + MAILPIT.getMappedPort(8025) + "/api/v1/search?query="
                                        + URLEncoder.encode(query, StandardCharsets.UTF_8)))
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
        return json.readTree(r.body());
    }

    private String mailpitText(String id) throws Exception {
        HttpResponse<String> r = HttpClient.newHttpClient()
                .send(
                        HttpRequest.newBuilder(URI.create("http://" + MAILPIT.getHost() + ":"
                                        + MAILPIT.getMappedPort(8025) + "/api/v1/message/" + id))
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
        return json.readTree(r.body()).get("Text").asString();
    }

    private JsonNode body(HttpResponse<String> r) {
        assertThat(r.statusCode()).as(r.body()).isBetween(200, 299);
        return json.readTree(r.body());
    }

    private String code(HttpResponse<String> r) {
        assertThat(r.statusCode()).as(r.body()).isGreaterThanOrEqualTo(400);
        return json.readTree(r.body()).get("code").asString();
    }

    class Browser {
        final HttpClient http = HttpClient.newBuilder()
                .cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL))
                .build();
        String xsrf;
        final CookieManager cookies = (CookieManager) http.cookieHandler().orElseThrow();

        HttpResponse<String> send(String method, String path, String body) throws Exception {
            URI uri = URI.create("http://localhost:" + port + path);
            if (!"GET".equals(method) && xsrf == null) {
                http.send(
                        HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/admin/v1/session"))
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
                xsrf = cookies.getCookieStore().getCookies().stream()
                        .filter(c -> "XSRF-TOKEN".equals(c.getName()))
                        .map(java.net.HttpCookie::getValue)
                        .findFirst()
                        .orElse("");
            }
            HttpRequest.Builder b = HttpRequest.newBuilder(uri).header("Content-Type", "application/json");
            if (xsrf != null) {
                b.header("X-XSRF-TOKEN", xsrf);
            }
            b.method(
                    method,
                    body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
            return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
        }
    }

    /** 迁移目录里以 suffix 结尾的脚本是否含 needle（品牌改名迁移在种子之上替换站名）。 */
    private static boolean migrationContains(String suffix, String needle) throws java.io.IOException {
        try (var files = Files.list(Path.of("../db/migration"))) {
            return files.filter(f -> f.toString().endsWith(suffix))
                    .findFirst()
                    .map(f -> {
                        try {
                            return Files.readString(f).contains(needle);
                        } catch (java.io.IOException e) {
                            throw new java.io.UncheckedIOException(e);
                        }
                    })
                    .orElse(false);
        }
    }
}
