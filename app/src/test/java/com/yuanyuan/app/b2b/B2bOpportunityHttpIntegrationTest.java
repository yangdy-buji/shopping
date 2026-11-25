package com.yuanyuan.app.b2b;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.SharedContainers;
import com.yuanyuan.SharedMySql;
import com.yuanyuan.b2b.api.AttachmentApi;
import com.yuanyuan.b2b.api.InquiryApi;
import com.yuanyuan.b2b.api.InquiryApi.InquiryReceipt;
import com.yuanyuan.b2b.api.InquirySource;
import com.yuanyuan.b2b.api.InquiryType;
import com.yuanyuan.b2b.api.SubmitInquiryCommand;
import com.yuanyuan.common.storage.ObjectStorage;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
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
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** B2B 步 2 T7：商机、报价、分派规则、匿名化的后台接口（真实 HTTP + 权限 + 审计 + 入口幂等）。 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.flyway.enabled=true", "management.server.port=0"})
@ActiveProfiles({"web", "test"})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class B2bOpportunityHttpIntegrationTest {

    static final String B2B = "/api/admin/v1/b2b";
    static final String OPP = B2B + "/opportunities";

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
        ObjectStorage memoryStorage() {
            Map<String, byte[]> objects = new ConcurrentHashMap<>();
            return new ObjectStorage() {
                @Override
                public PresignedPut presignPut(String key, String contentType, long contentLength, Duration ttl) {
                    return new PresignedPut("https://storage.example.test/" + key, Instant.now());
                }

                @Override
                public void put(String key, String contentType, byte[] content) {
                    objects.put(key, content);
                }

                @Override
                public String publicUrl(String key) {
                    return "https://storage.example.test/" + key;
                }

                @Override
                public Optional<byte[]> get(String key, long maxBytes) {
                    return Optional.ofNullable(objects.get(key));
                }

                @Override
                public void delete(String key) {
                    objects.remove(key);
                }
            };
        }
    }

    @LocalServerPort
    int port;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    JsonMapper json;

    @Autowired
    InquiryApi inquiries;

    @Autowired
    AttachmentApi attachments;

    Browser admin;
    Browser sales;
    Browser colleague;
    Browser lead;
    Browser cs;
    Browser contactOnly;
    long salesId;
    long colleagueId;

    @BeforeAll
    void setUp() throws Exception {
        admin = new Browser();
        enroll(admin, "admin@example.test", "Test-Admin-Password-1");
        // 先只有一名业务员，询盘都派给他；建完再加同事
        JsonNode s = created("32", "sales");
        salesId = accountId(s);
        sales = signIn(s);
        lead = signIn(created("33", "lead"));
        cs = signIn(created("4", "cs"));
        JsonNode role = body(admin.send(
                "POST",
                "/api/admin/v1/system/roles",
                json.writeValueAsString(
                        Map.of("name", "contact only " + uid(), "permissions", List.of("b2b:contact")))));
        contactOnly = signIn(created(roleId(role), "contact"));
    }

    @Test
    void everyEndpointNeedsThePermissionAndOthersGet404() throws Exception {
        Case c = inquiry();
        Browser other = colleague();
        String no = c.no();
        String quote = body(sales.send("POST", OPP + "/" + no + "/quotes", quoteJson(null)))
                .get("quoteNo")
                .asString();
        long file = attachment(no);
        List<String[]> calls = List.of(
                new String[] {"GET", OPP + "/" + no, null},
                new String[] {"POST", OPP + "/" + no + "/status", "{\"version\":0,\"status\":\"FOLLOWING\"}"},
                new String[] {"POST", OPP + "/" + no + "/claim", "{\"version\":0}"},
                new String[] {"POST", OPP + "/" + no + "/transfer", "{\"version\":0,\"staffId\":\"" + salesId + "\"}"},
                new String[] {"POST", OPP + "/" + no + "/notes", "{\"text\":\"x\"}"},
                new String[] {"POST", OPP + "/" + no + "/follow-up", "{\"version\":0}"},
                new String[] {"POST", OPP + "/" + no + "/contact/reveal", "{\"reason\":\"call\"}"},
                new String[] {"GET", OPP + "/" + no + "/attachments/" + file, null},
                new String[] {"GET", OPP + "/" + no + "/quotes", null},
                new String[] {"POST", OPP + "/" + no + "/quotes", quoteJson(null)},
                new String[] {"PUT", OPP + "/" + no + "/quotes/" + quote, quoteJson(0)},
                new String[] {"POST", OPP + "/" + no + "/quotes/" + quote + "/send", "{\"version\":0}"},
                new String[] {"DELETE", OPP + "/" + no + "/quotes/" + quote + "?version=0", ""},
                new String[] {"GET", OPP + "/" + no + "/quotes/" + quote + "/pdf", null});
        for (String[] x : calls) {
            assertThat(call(cs, x).statusCode()).as("cs " + x[1]).isEqualTo(403);
            assertThat(call(other, x).statusCode()).as("colleague " + x[1]).isEqualTo(404);
            // 只有 b2b:contact 的什么都进不来（含查看联系方式）
            assertThat(call(contactOnly, x).statusCode()).as("contact " + x[1]).isEqualTo(403);
        }
        assertThat(call(contactOnly, new String[] {"POST", OPP + "/export", "{\"reason\":\"x\"}"})
                        .statusCode())
                .isEqualTo(403);
        // 列表与导出里也没有
        assertThat(body(other.get(OPP + "?keyword=" + no)).get("total").asInt()).isZero();
        assertThat(other.get(OPP + ".csv?keyword=" + no).body()).doesNotContain(no);
        // 主管才能做的
        for (String[] x : List.of(
                new String[] {"POST", OPP + "/" + no + "/merge", "{\"version\":0,\"sourceNo\":\"OP1\"}"},
                new String[] {"POST", OPP + "/" + no + "/reopen", "{\"version\":0}"},
                new String[] {"GET", B2B + "/assign-rules", null},
                new String[] {"PUT", B2B + "/assign-rules/1", "{\"staffId\":\"1\"}"},
                new String[] {"POST", B2B + "/contacts/" + c.contactId() + "/anonymize", "{\"reason\":\"gdpr\"}"})) {
            assertThat(call(sales, x).statusCode()).as("sales " + x[1]).isEqualTo(403);
        }
        // 什么都没变、没有写审计
        JsonNode d = body(sales.get(OPP + "/" + no));
        assertThat(d.get("status").asString()).isEqualTo("NEW");
        assertThat(auditsOf("b2b:contact:view", String.valueOf(c.contactId()))).isZero();
    }

    @Test
    void revealingNeedsAReasonAndIsAudited() throws Exception {
        Case c = inquiry();
        String url = OPP + "/" + c.no() + "/contact/reveal";
        assertThat(sales.send("POST", url, "{}").statusCode()).isEqualTo(400);
        assertThat(sales.send("POST", url, "{\"reason\":\"  \"}").statusCode()).isEqualTo(400);
        assertThat(auditsOf("b2b:contact:view", String.valueOf(c.contactId()))).isZero();
        HttpResponse<String> r = sales.send("POST", url, "{\"reason\":\"打电话确认图稿\"}");
        assertThat(body(r).get("email").asString()).isEqualTo(c.email());
        assertThat(r.headers().firstValue("Cache-Control").orElse("")).contains("no-store");
        Map<String, Object> a = jdbc.sql(
                        "SELECT reason, detail FROM operation_log WHERE action = 'b2b:contact:view' AND target_id = ?")
                .param(String.valueOf(c.contactId()))
                .query()
                .singleRow();
        assertThat(a.get("reason")).isEqualTo("打电话确认图稿");
        assertThat(String.valueOf(a.get("detail"))).contains(c.no()).doesNotContain(c.email());
        // 详情里仍是掩码
        assertThat(sales.get(OPP + "/" + c.no()).body()).doesNotContain(c.email());
    }

    @Test
    void attachmentsDownloadAsOctetStreamAndAreAudited() throws Exception {
        Case c = inquiry();
        long file = attachment(c.no());
        HttpResponse<byte[]> r = sales.bytes(OPP + "/" + c.no() + "/attachments/" + file);
        assertThat(r.statusCode()).isEqualTo(200);
        assertThat(r.headers().firstValue("Content-Type").orElse("")).startsWith("application/octet-stream");
        assertThat(r.headers().firstValue("X-Content-Type-Options")).contains("nosniff");
        assertThat(r.headers().firstValue("Cache-Control").orElse("")).contains("no-store");
        assertThat(r.headers().firstValue("Content-Disposition").orElse(""))
                .startsWith("attachment;")
                .contains(URLEncoder.encode("图稿", StandardCharsets.UTF_8))
                .doesNotContain("\n");
        assertThat(r.body()).isEqualTo(pdf());
        assertThat(auditsOf("b2b:attachment:download", String.valueOf(file))).isEqualTo(1);
        // 路径里的商机不对、id 不对都是 404
        Case other = inquiry();
        assertThat(sales.get(OPP + "/" + other.no() + "/attachments/" + file).statusCode())
                .isEqualTo(404);
        assertThat(sales.get(OPP + "/" + c.no() + "/attachments/abc").statusCode())
                .isEqualTo(404);
        assertThat(auditsOf("b2b:attachment:download", String.valueOf(file))).isEqualTo(1);
    }

    @Test
    void actionsAreAuditedIdempotentAndReturnOnlyTheNumber() throws Exception {
        Case c = inquiry();
        String no = c.no();
        String key = UUID.randomUUID().toString();
        String note = "{\"text\":\"SECRET-NOTE\"}";
        HttpResponse<String> r = sales.send("POST", OPP + "/" + no + "/notes", note, "Idempotency-Key", key);
        assertThat(body(r).get("opportunityNo").asString()).isEqualTo(no);
        assertOk(sales.send("POST", OPP + "/" + no + "/notes", note, "Idempotency-Key", key));
        assertThat(sales.send("POST", OPP + "/" + no + "/notes", "{\"text\":\"other\"}", "Idempotency-Key", key)
                        .statusCode())
                .isEqualTo(422);
        assertThat(auditsOf("b2b:opportunity:note", no)).isEqualTo(1);
        assertThat(jdbc.sql(
                                "SELECT COUNT(*) FROM operation_log WHERE target_id = ? AND CAST(detail AS CHAR) LIKE '%SECRET%'")
                        .param(no)
                        .query(Long.class)
                        .single())
                .isZero();
        JsonNode d = body(sales.get(OPP + "/" + no));
        assertThat(d.get("timeline").get(0).get("note").asString()).isEqualTo("SECRET-NOTE");
        assertThat(d.get("actions").toString()).contains("QUOTE").doesNotContain("MERGE");
        assertThat(d.get("inquiries").get(0).get("signedIn").asBoolean()).isFalse();
        assertThat(d.get("contacts").get(0).get("verified").asBoolean()).isFalse();
        assertThat(body(lead.get(OPP + "/" + no)).get("actions").toString()).contains("MERGE");

        assertError(
                sales.send("POST", OPP + "/" + no + "/status", "{\"version\":0,\"status\":\"LOST\"}"),
                400,
                "COMMON_INVALID_ARGUMENT");
        String at = Instant.now().plusSeconds(7200).toString();
        assertOk(sales.send(
                "POST",
                OPP + "/" + no + "/follow-up",
                "{\"version\":" + d.get("version").asInt() + ",\"nextFollowAt\":\"" + at + "\"}"));
        assertError(
                sales.send(
                        "POST",
                        OPP + "/" + no + "/status",
                        "{\"version\":" + d.get("version").asInt() + ",\"status\":\"FOLLOWING\"}"),
                409,
                "B2B_CONFLICT");
        int v = body(sales.get(OPP + "/" + no)).get("version").asInt();
        assertOk(sales.send(
                "POST",
                OPP + "/" + no + "/status",
                "{\"version\":" + v + ",\"status\":\"INVALID\",\"reason\":\"垃圾\"}"));
        v++;
        assertError(
                sales.send("POST", OPP + "/" + no + "/status", "{\"version\":" + v + ",\"status\":\"FOLLOWING\"}"),
                422,
                "B2B_ACTION_NOT_ALLOWED");
        assertOk(lead.send("POST", OPP + "/" + no + "/reopen", "{\"version\":" + v + "}"));
        assertThat(auditsOf("b2b:opportunity:reopen", no)).isEqualTo(1);
        // 没关闭的不能重开，也不记审计
        assertError(
                lead.send("POST", OPP + "/" + no + "/reopen", "{\"version\":" + (v + 1) + "}"),
                422,
                "B2B_ACTION_NOT_ALLOWED");
        assertThat(auditsOf("b2b:opportunity:reopen", no)).isEqualTo(1);

        // 合并
        Case keep = inquiry();
        assertOk(lead.send("POST", OPP + "/" + keep.no() + "/merge", "{\"version\":0,\"sourceNo\":\"" + no + "\"}"));
        assertThat(body(lead.get(OPP + "/" + no)).get("mergedInto").asString()).isEqualTo(keep.no());
        assertThat(auditsOf("b2b:opportunity:merge", keep.no())).isEqualTo(1);
    }

    /** 波 E：采购商公司与联系人更正。 */
    @Test
    void companyAndContactEndpointsCheckPermissionsAuditAndReturnNoPersonalData() throws Exception {
        Case c = inquiry();
        Browser other = colleague();
        JsonNode opp = body(sales.get(OPP + "/" + c.no()));
        String company = opp.get("companyId").asString();
        String contact = String.valueOf(c.contactId());
        int cv = opp.get("contacts").get(0).get("version").asInt();
        String save =
                "{\"version\":0,\"name\":\"Acme Gifts\",\"website\":\"acme.example.com\",\"scaleNote\":\"20 stores\"}";
        String fresh = "fresh." + uid() + "@fresh-" + uid() + ".com";
        String email = json.writeValueAsString(Map.of("version", cv, "email", fresh, "reason", "客户来信 " + fresh));
        String adopt = json.writeValueAsString(
                Map.of("version", cv, "inquiryNo", c.inquiryNo(), "fields", List.of("phone"), "reason", "核对"));
        String correct = "{\"version\":" + cv + ",\"name\":\"Corrected Person\",\"reason\":\"来电核对\"}";
        for (String[] x : List.of(
                new String[] {"GET", B2B + "/companies/" + company, null},
                new String[] {"PUT", B2B + "/companies/" + company, save},
                new String[] {"PUT", B2B + "/contacts/" + contact, correct},
                new String[] {"POST", B2B + "/contacts/" + contact + "/adopt-diff", adopt})) {
            assertThat(call(cs, x).statusCode()).as("cs " + x[1]).isEqualTo(403);
            assertThat(call(contactOnly, x).statusCode()).as("contact " + x[1]).isEqualTo(403);
            assertThat(call(other, x).statusCode()).as("colleague " + x[1]).isEqualTo(404);
        }
        // 更正邮箱：主管且有 b2b:contact
        String emailUrl = B2B + "/contacts/" + contact + "/email";
        for (Browser b : List.of(cs, contactOnly, other, sales)) {
            assertThat(b.send("POST", emailUrl, email).statusCode()).isEqualTo(403);
        }
        JsonNode leadOnly = body(admin.send(
                "POST",
                "/api/admin/v1/system/roles",
                json.writeValueAsString(Map.of(
                        "name", "lead without contact " + uid(), "permissions", List.of("b2b:opportunity-lead")))));
        Browser noContact = signIn(created(roleId(leadOnly), "leadonly"));
        assertThat(noContact.send("POST", emailUrl, email).statusCode()).isEqualTo(403);
        assertThat(noContact
                        .send("POST", B2B + "/contacts/" + contact + "/adopt-diff", adopt)
                        .statusCode())
                .isEqualTo(403);
        assertThat(body(other.get(B2B + "/companies?size=100")).toString()).doesNotContain("\"" + company + "\"");
        assertThat(cs.get(B2B + "/companies").statusCode()).isEqualTo(403);
        assertThat(body(sales.get(B2B + "/companies?size=100")).toString()).contains("\"" + company + "\"");
        assertThat(sales.get(B2B + "/companies/abc").statusCode()).isEqualTo(404);
        assertThat(auditsOf("b2b:contact:email", contact)).isZero();
        assertThat(auditsOf("b2b:company:update", company)).isZero();

        // 改公司：幂等、审计只有字段名
        String key = UUID.randomUUID().toString();
        JsonNode ack = body(sales.send("PUT", B2B + "/companies/" + company, save, "Idempotency-Key", key));
        assertThat(ack.get("changed").toString()).contains("website", "scaleNote");
        assertOk(sales.send("PUT", B2B + "/companies/" + company, save, "Idempotency-Key", key));
        assertThat(auditsOf("b2b:company:update", company)).isEqualTo(1);
        assertError(sales.send("PUT", B2B + "/companies/" + company, save), 409, "B2B_CONFLICT");
        JsonNode d = body(sales.get(B2B + "/companies/" + company));
        assertThat(d.get("website").asString()).isEqualTo("https://acme.example.com");
        assertThat(d.toString()).doesNotContain(c.email());

        // 改联系人：姓名、电话要 b2b:contact 与理由，只改语言不用
        assertThat(sales.send(
                                "PUT",
                                B2B + "/contacts/" + contact,
                                "{\"version\":" + cv + ",\"name\":\"Corrected Person\"}")
                        .statusCode())
                .isEqualTo(400);
        for (String field : List.of("\"name\":\"X\"", "\"phone\":\"\"")) {
            assertThat(noContact
                            .send(
                                    "PUT",
                                    B2B + "/contacts/" + contact,
                                    "{\"version\":" + cv + "," + field + ",\"reason\":\"x\"}")
                            .statusCode())
                    .isEqualTo(403);
        }
        assertThat(auditsOf("b2b:contact:update", contact)).isZero();
        Case languageOnly = inquiry();
        assertOk(noContact.send(
                "PUT", B2B + "/contacts/" + languageOnly.contactId(), "{\"version\":0,\"language\":\"zh\"}"));
        ack = body(sales.send("PUT", B2B + "/contacts/" + contact, correct));
        assertThat(ack.toString()).doesNotContain("Corrected Person").contains("name");
        assertThat(auditsOf("b2b:contact:update", contact)).isEqualTo(1);
        assertError(sales.send("PUT", B2B + "/contacts/" + contact, correct), 409, "B2B_CONFLICT");

        // 更正邮箱：理由必填、里面的邮箱掩掉；重试同一个 Key 只做一次
        int now = cv + 1;
        assertThat(lead.send(
                                "POST",
                                emailUrl,
                                json.writeValueAsString(Map.of("version", now, "email", fresh, "reason", " ")))
                        .statusCode())
                .isEqualTo(400);
        String right = json.writeValueAsString(Map.of("version", now, "email", fresh, "reason", "客户来信 " + fresh));
        String emailKey = UUID.randomUUID().toString();
        HttpResponse<String> done = lead.send("POST", emailUrl, right, "Idempotency-Key", emailKey);
        assertOk(done);
        assertThat(done.body()).doesNotContain(fresh);
        assertOk(lead.send("POST", emailUrl, right, "Idempotency-Key", emailKey));
        assertThat(auditsOf("b2b:contact:email", contact)).isEqualTo(1);
        // 撤销：同样的权限与理由，审计不带邮箱与哈希
        String revertUrl = emailUrl + "/revert";
        String revert = "{\"version\":" + (now + 1) + ",\"reason\":\"改错了\"}";
        for (Browser b : List.of(cs, contactOnly, other, sales, noContact)) {
            assertThat(b.send("POST", revertUrl, revert).statusCode()).isEqualTo(403);
        }
        assertThat(lead.send("POST", revertUrl, "{\"version\":" + (now + 1) + "}")
                        .statusCode())
                .isEqualTo(400);
        JsonNode shown =
                body(lead.get(B2B + "/companies/" + company)).get("contacts").get(0);
        assertThat(shown.get("emailRevertableUntil").isNull()).isFalse();
        assertOk(lead.send("POST", revertUrl, revert));
        assertThat(auditsOf("b2b:contact:email-revert", contact)).isEqualTo(1);
        assertError(
                lead.send("POST", revertUrl, "{\"version\":" + (now + 2) + ",\"reason\":\"再来\"}"),
                422,
                "B2B_ACTION_NOT_ALLOWED");
        now += 1;
        Case taken = inquiry();
        assertError(
                lead.send(
                        "POST",
                        emailUrl,
                        json.writeValueAsString(Map.of("version", now + 1, "email", taken.email(), "reason", "x"))),
                409,
                "B2B_EMAIL_TAKEN");
        for (Map<String, Object> a : jdbc.sql(
                        "SELECT reason, detail FROM operation_log WHERE target_id IN (?, ?) AND action LIKE 'b2b:%'")
                .params(contact, company)
                .query()
                .listOfRows()) {
            assertThat(String.valueOf(a))
                    .doesNotContain(fresh)
                    .doesNotContain(c.email())
                    .doesNotContain("Corrected Person")
                    .doesNotContain("20 stores")
                    .doesNotContain("acme.example.com")
                    .doesNotContainPattern("[0-9a-f]{64}");
        }
        assertError(
                lead.send(
                        "POST",
                        B2B + "/contacts/" + contact + "/adopt-diff",
                        json.writeValueAsString(Map.of(
                                "version",
                                now + 1,
                                "inquiryNo",
                                c.inquiryNo(),
                                "fields",
                                List.of("email"),
                                "reason",
                                "核对"))),
                400,
                "COMMON_INVALID_ARGUMENT");
    }

    @Test
    void manualCreationReturnsTheSameOpportunityOnRetry() throws Exception {
        Map<String, Object> req = new LinkedHashMap<>();
        req.put("requestId", UUID.randomUUID().toString());
        req.put("type", "DISTRIBUTION");
        req.put("company", "Fair Lead Ltd");
        req.put("contactName", "Ann");
        req.put("email", "ann." + uid() + "@fair-" + uid() + ".com");
        req.put("market", "Germany");
        req.put("language", "en");
        String no = body(sales.send("POST", OPP, json.writeValueAsString(req)))
                .get("opportunityNo")
                .asString();
        assertThat(body(sales.send("POST", OPP, json.writeValueAsString(req)))
                        .get("opportunityNo")
                        .asString())
                .isEqualTo(no);
        JsonNode d = body(sales.get(OPP + "/" + no));
        assertThat(d.get("source").asString()).isEqualTo("MANUAL");
        assertThat(d.get("owner").get("id").asString()).isEqualTo(String.valueOf(salesId));
        assertThat(cs.send("POST", OPP, json.writeValueAsString(req)).statusCode())
                .isEqualTo(403);
    }

    @Test
    void quotesOverHttp() throws Exception {
        Case c = inquiry();
        String base = OPP + "/" + c.no() + "/quotes";
        String key = UUID.randomUUID().toString();
        JsonNode q = body(sales.send("POST", base, quoteJson(null), "Idempotency-Key", key));
        String quoteNo = q.get("quoteNo").asString();
        assertThat(body(sales.send("POST", base, quoteJson(null), "Idempotency-Key", key))
                        .get("quoteNo")
                        .asString())
                .isEqualTo(quoteNo);
        assertThat(q.get("total").get("amount").asString()).isEqualTo("425.00");
        assertThat(q.get("lines").get(0).get("unitPrice").asString()).isEqualTo("0.085");
        assertError(sales.send("POST", base, quoteJson(null)), 409, "B2B_QUOTE_DRAFT_EXISTS");
        // 单价只收普通小数、至多 4 位
        for (String bad : List.of("1e3", "0.00001", "-1", "abc", "")) {
            assertThat(sales.send("PUT", base + "/" + quoteNo, quoteJson(0).replace("0.085", bad))
                            .statusCode())
                    .as(bad)
                    .isEqualTo(400);
        }
        assertThat(sales.send("PUT", base + "/" + quoteNo, quoteJson(null)).statusCode())
                .isEqualTo(400);
        JsonNode edited =
                body(sales.send("PUT", base + "/" + quoteNo, quoteJson(0).replace("5000", "100")));
        assertThat(edited.get("total").get("amount").asString()).isEqualTo("8.50");
        assertError(sales.send("PUT", base + "/" + quoteNo, quoteJson(0)), 409, "B2B_CONFLICT");
        HttpResponse<byte[]> pdf = sales.bytes(base + "/" + quoteNo + "/pdf");
        assertThat(pdf.headers().firstValue("Content-Type")).contains("application/pdf");
        assertThat(new String(pdf.body(), 0, 5, StandardCharsets.US_ASCII)).isEqualTo("%PDF-");
        JsonNode sent = body(sales.send("POST", base + "/" + quoteNo + "/send", "{\"version\":1}"));
        assertThat(sent.get("sent").asBoolean()).isTrue();
        assertError(sales.send("PUT", base + "/" + quoteNo, quoteJson(2)), 409, "B2B_QUOTE_LOCKED");
        assertThat(auditsOf("b2b:quote:send", quoteNo)).isEqualTo(1);
        assertThat(body(sales.get(OPP + "/" + c.no())).get("status").asString()).isEqualTo("QUOTED");
        assertThat(body(sales.get(base))).hasSize(1);
        // 删草稿：只删草稿，留审计
        assertError(sales.send("DELETE", base + "/" + quoteNo + "?version=2", ""), 409, "B2B_QUOTE_LOCKED");
        String draft =
                body(sales.send("POST", base, quoteJson(null))).get("quoteNo").asString();
        assertThat(sales.send("DELETE", base + "/" + draft, "").statusCode()).isEqualTo(400);
        assertError(sales.send("DELETE", base + "/" + draft + "?version=9", ""), 409, "B2B_CONFLICT");
        assertOk(sales.send("DELETE", base + "/" + draft + "?version=0", ""));
        assertThat(auditsOf("b2b:quote:delete", draft)).isEqualTo(1);
        assertThat(body(sales.get(base))).hasSize(1);
    }

    @Test
    void csvMasksContactsByDefaultAndPlainExportNeedsPermissionReasonAndAudit() throws Exception {
        Case c = inquiry();
        jdbc.sql("UPDATE b2b_company SET name = ? WHERE id = (SELECT company_id FROM b2b_contact WHERE id = ?)")
                .params("=HYPERLINK(\"http://evil\")", c.contactId())
                .update();
        HttpResponse<String> masked = sales.get(OPP + ".csv?keyword=" + c.no());
        assertThat(masked.statusCode()).isEqualTo(200);
        assertThat(masked.headers().firstValue("Content-Type").orElse("")).startsWith("text/csv");
        assertThat(masked.body())
                .contains(c.no())
                .contains("\"'=HYPERLINK(\"\"http://evil\"\")\"")
                .contains("***00")
                .contains("b***@")
                .doesNotContain(c.email());
        // 明文只走 POST；GET 带什么参数都是掩码
        assertThat(sales.get(OPP + ".csv?includeContact=true&reason=x&keyword=" + c.no())
                        .body())
                .doesNotContain(c.email());
        String export = OPP + "/export";
        assertThat(sales.send("POST", export, "{\"keyword\":\"" + c.no() + "\"}")
                        .statusCode())
                .isEqualTo(400);
        long before = audits("b2b:contact:export");
        HttpResponse<String> plain = sales.send(
                "POST", export, "{\"keyword\":\"" + c.no() + "\",\"reason\":\"mailing to " + c.email() + "\"}");
        assertThat(plain.headers().firstValue("Content-Type").orElse("")).startsWith("text/csv");
        assertThat(plain.headers().firstValue("Content-Disposition").orElse("")).startsWith("attachment");
        assertThat(plain.body()).contains(c.email()).contains("'+1 415 555 0100");
        assertThat(audits("b2b:contact:export")).isEqualTo(before + 1);
        Map<String, Object> a = jdbc.sql("SELECT reason, detail FROM operation_log WHERE action = 'b2b:contact:export'"
                        + " ORDER BY id DESC LIMIT 1")
                .query()
                .singleRow();
        // 理由里的邮箱掩掉再记
        assertThat(String.valueOf(a.get("reason")))
                .startsWith("mailing to b***@")
                .doesNotContain(c.email());
        assertThat(String.valueOf(a.get("detail"))).contains("rows").doesNotContain(c.email());
        // 没有 b2b:contact 的业务员不能导明文
        JsonNode role = body(admin.send(
                "POST",
                "/api/admin/v1/system/roles",
                json.writeValueAsString(
                        Map.of("name", "opp only " + uid(), "permissions", List.of("b2b:opportunity")))));
        JsonNode account = created(roleId(role), "opponly");
        Browser oppOnly = signIn(account);
        try {
            assertThat(oppOnly.send("POST", OPP + "/export", "{\"reason\":\"x\"}")
                            .statusCode())
                    .isEqualTo(403);
            assertThat(oppOnly.get(OPP + ".csv").statusCode()).isEqualTo(200);
            assertThat(oppOnly.send("POST", OPP + "/" + c.no() + "/contact/reveal", "{\"reason\":\"x\"}")
                            .statusCode())
                    .isEqualTo(403);
        } finally {
            disable(accountId(account));
        }
    }

    @Test
    void assignRulesOverHttp() throws Exception {
        JsonNode staff = body(sales.get(B2B + "/assignable-staff"));
        assertThat(staff.toString()).contains("\"" + salesId + "\"");
        long category = System.nanoTime();
        jdbc.sql(
                        "INSERT INTO b2b_category (id, slug, name, intro, sort, enabled, version, created_by, updated_by, created_at,"
                                + " updated_at) VALUES (?, ?, '{\"en\":\"Pins\",\"zh\":\"徽章\"}', '{\"en\":\"i\",\"zh\":\"i\"}', 0, 1, 0, 1, 1,"
                                + " UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))")
                .params(category, "c-" + uid())
                .update();
        JsonNode saved = body(lead.send("PUT", B2B + "/assign-rules/" + category, "{\"staffId\":\"" + salesId + "\"}"));
        assertThat(saved.get("staff").get("id").asString()).isEqualTo(String.valueOf(salesId));
        assertError(
                lead.send("PUT", B2B + "/assign-rules/" + category, "{\"staffId\":\"1\"}".replace("\"1\"", "\"99\"")),
                422,
                "B2B_STAFF_NOT_ASSIGNABLE");
        assertThat(lead.send("DELETE", B2B + "/assign-rules/" + category, "").statusCode())
                .isBetween(200, 299);
        assertThat(auditsOf("b2b:assign-rule:save", String.valueOf(category))).isEqualTo(1);
        assertThat(auditsOf("b2b:assign-rule:remove", String.valueOf(category))).isEqualTo(1);
    }

    @Test
    void anonymizingNeedsBothPermissionsAReasonAndIsAudited() throws Exception {
        Case c = inquiry();
        long file = attachment(c.no());
        String url = B2B + "/contacts/" + c.contactId() + "/anonymize";
        assertThat(contactOnly.send("POST", url, "{\"reason\":\"x\"}").statusCode())
                .isEqualTo(403);
        assertThat(lead.send("POST", url, "{\"reason\":\"\"}").statusCode()).isEqualTo(400);
        JsonNode r = body(lead.send("POST", url, "{\"reason\":\"CCPA 删除请求\"}"));
        assertThat(r.get("alreadyAnonymized").asBoolean()).isFalse();
        assertThat(r.get("filesPending").asInt()).isZero();
        assertThat(auditsOf("b2b:contact:anonymize", String.valueOf(c.contactId())))
                .isEqualTo(1);
        assertThat(lead.get(OPP + "/" + c.no() + "/attachments/" + file).statusCode())
                .isEqualTo(404);
        // 审计日志里也没有邮箱、电话（理由写了也掩掉）
        lead.send("POST", url, "{\"reason\":\"request from " + c.email() + " +1 415 555 0100\"}");
        assertThat(jdbc.sql("SELECT CONCAT_WS(' ', reason, CAST(detail AS CHAR)) FROM operation_log")
                        .query(String.class)
                        .list())
                .noneMatch(x -> x.contains(c.email()) || x.contains("415 555 0100"));
        assertError(
                lead.send("POST", OPP + "/" + c.no() + "/contact/reveal", "{\"reason\":\"x\"}"),
                422,
                "B2B_CONTACT_ANONYMIZED");
        assertThat(body(lead.send("POST", url, "{\"reason\":\"重跑\"}"))
                        .get("alreadyAnonymized")
                        .asBoolean())
                .isTrue();
        assertThat(lead.send("POST", B2B + "/contacts/1/anonymize", "{\"reason\":\"x\"}")
                        .statusCode())
                .isEqualTo(404);
    }

    @Test
    void dashboardCountsFollowTheVisibleScope() throws Exception {
        Case c = inquiry();
        Browser other = colleague();
        long mine = todo(sales, "B2B_OPPORTUNITY_NEW");
        assertThat(mine).isGreaterThanOrEqualTo(1);
        assertThat(todo(other, "B2B_OPPORTUNITY_NEW")).isLessThan(mine);
        assertThat(todo(lead, "B2B_OTHER_INQUIRY")).isNotNegative();
        JsonNode todos = body(sales.get("/api/admin/v1/dashboard")).get("todos");
        assertThat(todos.toString()).contains("B2B_FOLLOW_DUE").doesNotContain("B2B_OTHER_INQUIRY");
        assertThat(c.no()).isNotBlank();
    }

    // ---------------------------------------------------------------- 辅助

    record Case(String no, String inquiryNo, long contactId, String email) {}

    Case inquiry() {
        if (colleagueId != 0) {
            // 询盘都派给 sales：同事先停用
            disable(colleagueId);
        }
        String email = "buyer." + uid() + "@acme-" + uid() + ".com";
        InquiryReceipt r = inquiries.submit(command(email, List.of()));
        Map<String, Object> q = jdbc.sql("SELECT contact_id FROM b2b_inquiry WHERE inquiry_no = ?")
                .param(r.inquiryNo())
                .query()
                .singleRow();
        jdbc.sql("UPDATE b2b_opportunity SET owner_id = ? WHERE opportunity_no = ?")
                .params(salesId, r.opportunityNo())
                .update();
        return new Case(r.opportunityNo(), r.inquiryNo(), ((Number) q.get("contact_id")).longValue(), email);
    }

    static SubmitInquiryCommand command(String email, List<String> uploads) {
        return new SubmitInquiryCommand(
                UUID.randomUUID().toString(),
                InquirySource.FORM,
                InquiryType.WHOLESALE,
                "Acme Gifts",
                "Jane Buyer",
                email,
                "+1 415 555 0100",
                "United States",
                "5000 pcs",
                "hello",
                null,
                List.of(),
                uploads,
                "en",
                null,
                Map.of(),
                "2026-11",
                null,
                null,
                "203.0.113.1");
    }

    /** 给这条商机的询盘补一个附件。 */
    long attachment(String no) {
        String token = attachments.upload("图稿.pdf", pdf(), "203.0.113.5").uploadToken();
        InquiryReceipt r = inquiries.submit(command("buyer." + uid() + "@acme-" + uid() + ".com", List.of(token)));
        long file = jdbc.sql(
                        "SELECT a.id FROM b2b_attachment a JOIN b2b_inquiry i ON i.id = a.inquiry_id WHERE i.inquiry_no = ?")
                .param(r.inquiryNo())
                .query(Long.class)
                .single();
        jdbc.sql("UPDATE b2b_attachment SET inquiry_id = (SELECT i.id FROM b2b_inquiry i JOIN b2b_opportunity o"
                        + " ON o.id = i.opportunity_id WHERE o.opportunity_no = ? LIMIT 1) WHERE id = ?")
                .params(no, file)
                .update();
        return file;
    }

    static byte[] pdf() {
        return "%PDF-1.7\nminimal test document".getBytes(StandardCharsets.US_ASCII);
    }

    String quoteJson(Integer version) {
        Map<String, Object> m = new LinkedHashMap<>();
        if (version != null) {
            m.put("version", version);
        }
        m.put("currency", "USD");
        m.put("tradeTerms", "FOB Ningbo");
        m.put("validUntil", LocalDate.now().plusDays(30).toString());
        m.put("lines", List.of(Map.of("title", "Enamel pin", "quantity", 5000, "unitPrice", "0.085")));
        return json.writeValueAsString(m);
    }

    /** 另一名业务员（没有这些商机）。 */
    Browser colleague() throws Exception {
        if (colleague == null) {
            JsonNode a = created("32", "colleague");
            colleagueId = accountId(a);
            colleague = signIn(a);
        }
        jdbc.sql("UPDATE admin_account SET status = 'ACTIVE' WHERE id = ?")
                .param(colleagueId)
                .update();
        return colleague;
    }

    void disable(long accountId) {
        jdbc.sql("UPDATE admin_account SET status = 'DISABLED' WHERE id = ?")
                .param(accountId)
                .update();
    }

    long todo(Browser b, String type) throws Exception {
        for (JsonNode t : body(b.get("/api/admin/v1/dashboard")).get("todos")) {
            if (t.get("type").asString().equals(type)) {
                return t.get("count").asLong();
            }
        }
        throw new AssertionError("no todo " + type);
    }

    long audits(String action) {
        return jdbc.sql("SELECT COUNT(*) FROM operation_log WHERE action = ?")
                .param(action)
                .query(Long.class)
                .single();
    }

    long auditsOf(String action, String target) {
        return jdbc.sql("SELECT COUNT(*) FROM operation_log WHERE action = ? AND target_id = ?")
                .params(action, target)
                .query(Long.class)
                .single();
    }

    static String uid() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 8);
    }

    HttpResponse<String> call(Browser b, String[] x) throws Exception {
        return x[0].equals("GET") ? b.get(x[1]) : b.send(x[0], x[1], x[2]);
    }

    static String totp(String secret) throws Exception {
        java.lang.reflect.Method m =
                Class.forName("com.yuanyuan.user.domain.Totp").getMethod("code", String.class, long.class);
        return (String) m.invoke(null, secret, Instant.now().getEpochSecond() / 30);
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

    long accountId(JsonNode created) {
        return jdbc.sql("SELECT id FROM admin_account WHERE login_email = ?")
                .param(created.get("loginEmail").asString())
                .query(Long.class)
                .single();
    }

    static String roleId(JsonNode role) {
        return role.has("id") ? role.get("id").asString() : role.get("roleId").asString();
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

        HttpResponse<String> get(String path) throws Exception {
            return http.send(HttpRequest.newBuilder(uri(path)).GET().build(), HttpResponse.BodyHandlers.ofString());
        }

        HttpResponse<byte[]> bytes(String path) throws Exception {
            return http.send(HttpRequest.newBuilder(uri(path)).GET().build(), HttpResponse.BodyHandlers.ofByteArray());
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
