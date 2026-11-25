package com.yuanyuan.app.b2b;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.yuanyuan.SharedContainers;
import com.yuanyuan.SharedMySql;
import com.yuanyuan.b2b.api.ContactPrivacyApi;
import com.yuanyuan.b2b.api.InquiryApi;
import com.yuanyuan.b2b.api.InquiryApi.InquiryReceipt;
import com.yuanyuan.b2b.api.InquirySource;
import com.yuanyuan.b2b.api.InquiryType;
import com.yuanyuan.b2b.api.SubmitInquiryCommand;
import com.yuanyuan.channel.open.api.HumanVerificationApi;
import com.yuanyuan.chat.api.ChatContactDirectory;
import com.yuanyuan.common.DomainEvent;
import com.yuanyuan.common.web.auth.SessionLogin;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.config.application.DbFeatureFlags;
import com.yuanyuan.events.chat.ChatSummaryReady;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.redis.autoconfigure.DataRedisConnectionDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.modulith.events.IncompleteEventPublications;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** B2B 步 3 合并接线：聊天 ↔ 询盘、商机、联系人（真实 HTTP、MySQL、Redis、事件）。 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.flyway.enabled=true",
            "management.server.port=0",
            "shop.b2b.edge-keys=" + B2bChatLinkIntegrationTest.EDGE,
            "shop.b2b.allowed-origins=" + B2bChatLinkIntegrationTest.SITE,
            "shop.b2b.site-url=" + B2bChatLinkIntegrationTest.SITE
        })
@ActiveProfiles({"web", "test"})
class B2bChatLinkIntegrationTest {

    static final String EDGE = "edge-link-edge-link-edge-link-edge-link";
    static final String SITE = "https://site.example.test";
    static final String API = "/api/b2b/v1";
    static final String CHAT = "/chat/sessions";
    static final Duration WAIT = Duration.ofSeconds(30);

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
        Human human() {
            return new Human();
        }

        @Bean
        Probe linkProbe() {
            return new Probe();
        }
    }

    /** 人机验证：缺省没启用；打开后只认 {@code ok}。 */
    static class Human implements HumanVerificationApi {
        volatile boolean on;

        @Override
        public boolean enabled() {
            return on;
        }

        @Override
        public String provider() {
            return on ? TURNSTILE : null;
        }

        @Override
        public String siteKey() {
            return on ? "site-key" : null;
        }

        @Override
        public Verification verify(String token, String remoteIp) {
            return "ok".equals(token)
                    ? new Verification(true, List.of())
                    : Verification.failed("invalid-input-response");
        }
    }

    @TestComponent
    @RestController
    static class Probe {

        @PostMapping("/api/b2b/v1/it-link-probe/login")
        String login(@RequestParam long contactId, HttpServletRequest http) {
            SessionLogin.rotate(http, Duration.ofMinutes(5));
            Instant now = Instant.now();
            SessionLogin.bind(
                    http,
                    new SessionPrincipal(
                            SessionPrincipal.B2B_CONTACT,
                            contactId,
                            null,
                            null,
                            Set.of(),
                            now,
                            now.plusSeconds(3600),
                            0));
            return "ok";
        }
    }

    @LocalServerPort
    int port;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    JsonMapper json;

    @Autowired
    DbFeatureFlags flags;

    @Autowired
    InquiryApi inquiries;

    @Autowired
    ContactPrivacyApi privacy;

    @Autowired
    ChatContactDirectory directory;

    @Autowired
    IncompleteEventPublications incomplete;

    @Autowired
    Human human;

    @Autowired
    StringRedisTemplate redis;

    @Autowired
    PlatformTransactionManager txManager;

    @Autowired
    ApplicationEventPublisher events;

    final HttpClient http = HttpClient.newHttpClient();
    final List<SseClient> streams = new ArrayList<>();

    @BeforeEach
    void on() {
        for (String f : List.of("b2b.inquiry", "b2b.account", "chat.enabled")) {
            flag(f, true);
        }
        human.on = false;
        redis.delete(redis.keys("b2b:rl:*"));
    }

    @AfterEach
    void close() {
        streams.forEach(SseClient::close);
    }

    void flag(String key, boolean on) {
        jdbc.sql("UPDATE feature_flag SET enabled = ? WHERE flag_key = ?")
                .params(on ? 1 : 0, key)
                .update();
        flags.invalidate();
    }

    class Browser {
        final String ip = "198.18." + ThreadLocalRandom.current().nextInt(256) + "."
                + ThreadLocalRandom.current().nextInt(1, 255);
        String vid;
        String sid;

        HttpRequest.Builder request(String path) {
            return HttpRequest.newBuilder(URI.create("http://localhost:" + port + API + path))
                    .header("X-Edge-Key", EDGE)
                    .header("X-Edge-Client-IP", ip)
                    .header("Origin", SITE)
                    .header("X-XSRF-TOKEN", "t")
                    .header("Content-Type", "application/json")
                    .header(
                            "Cookie",
                            "XSRF-TOKEN=t"
                                    + (vid == null ? "" : "; SHOP_B2B_VID=" + vid)
                                    + (sid == null ? "" : "; SHOP_B2B_SID=" + sid));
        }

        HttpResponse<String> get(String path) throws Exception {
            return keep(http.send(request(path).build(), HttpResponse.BodyHandlers.ofString()));
        }

        HttpResponse<String> post(String path, Object body, String... headers) throws Exception {
            HttpRequest.Builder r = request(path)
                    .POST(HttpRequest.BodyPublishers.ofString(body == null ? "" : json.writeValueAsString(body)));
            for (int i = 0; i + 1 < headers.length; i += 2) {
                r.header(headers[i], headers[i + 1]);
            }
            return keep(http.send(r.build(), HttpResponse.BodyHandlers.ofString()));
        }

        HttpResponse<String> keep(HttpResponse<String> r) {
            for (String c : r.headers().allValues("Set-Cookie")) {
                String value = c.contains("Max-Age=0;") ? null : c.substring(c.indexOf('=') + 1, c.indexOf(';'));
                if (c.startsWith("SHOP_B2B_VID=")) {
                    vid = value;
                } else if (c.startsWith("SHOP_B2B_SID=")) {
                    sid = value;
                }
            }
            return r;
        }

        /** 建会话并说一句话。 */
        String talk(String text) throws Exception {
            HttpResponse<String> r = post(CHAT, Map.of("language", "en", "page", "/", "listSlugs", List.of()));
            assertThat(r.statusCode()).as(r.body()).isIn(200, 201);
            String id = body(r).get("id").asString();
            say(id, text);
            return id;
        }

        void say(String id, String text) throws Exception {
            HttpResponse<String> r = post(
                    CHAT + "/" + id + "/messages",
                    Map.of("clientMessageId", UUID.randomUUID().toString(), "text", text));
            assertThat(r.statusCode()).as(r.body()).isEqualTo(201);
        }

        HttpResponse<String> contact(String id, String key, Map<String, Object> form) throws Exception {
            return post(CHAT + "/" + id + "/contact", form, "Idempotency-Key", key);
        }

        void login(long contactId) throws Exception {
            jdbc.sql("UPDATE b2b_contact SET status = 'ACTIVE' WHERE id = ? AND status = 'UNVERIFIED'")
                    .param(contactId)
                    .update();
            assertThat(post("/it-link-probe/login?contactId=" + contactId, null).statusCode())
                    .isEqualTo(200);
        }

        SseClient stream(String id) throws Exception {
            SseClient s = SseClient.open(
                    http,
                    request(CHAT + "/" + id + "/events")
                            .header("Accept", "text/event-stream")
                            .build());
            streams.add(s);
            assertThat(s.next().name()).isEqualTo("session");
            return s;
        }
    }

    JsonNode body(HttpResponse<String> r) {
        return json.readTree(r.body());
    }

    static String key() {
        return UUID.randomUUID().toString();
    }

    static String email() {
        String u = UUID.randomUUID().toString().substring(0, 8);
        return "buyer." + u + "@acme-" + u + ".com";
    }

    static Map<String, Object> card(String email) {
        Map<String, Object> f = new LinkedHashMap<>();
        f.put("company", "Acme " + email.substring(6, 14));
        f.put("contactName", "Jane Buyer");
        f.put("email", email);
        f.put("market", "United States");
        f.put("consent", true);
        f.put("consentVersion", "2026-11");
        return f;
    }

    static Map<String, Object> form(String email) {
        Map<String, Object> f = card(email);
        f.put("type", "WHOLESALE");
        f.put("message", "Need samples first.");
        f.put("language", "en");
        return f;
    }

    Map<String, Object> inquiry(String no) {
        return jdbc.sql(
                        "SELECT i.*, o.opportunity_no FROM b2b_inquiry i JOIN b2b_opportunity o ON o.id = i.opportunity_id"
                                + " WHERE i.inquiry_no = ?")
                .param(no)
                .query()
                .singleRow();
    }

    Map<String, Object> chat(String id) {
        return jdbc.sql("SELECT * FROM chat_session WHERE id = ?")
                .param(Long.parseLong(id))
                .query()
                .singleRow();
    }

    String submitted(HttpResponse<String> r) {
        assertThat(r.statusCode()).as(r.body()).isEqualTo(201);
        return body(r).get("inquiryNo").asString();
    }

    long contactOf(String inquiryNo) {
        return ((Number) inquiry(inquiryNo).get("contact_id")).longValue();
    }

    // ---------------------------------------------------------------- 联系方式卡片

    @Test
    void theContactCardCreatesAChatInquiryAndLinksTheSession() throws Exception {
        Browser b = new Browser();
        String id = b.talk("hello");
        assertThat(body(b.get(CHAT + "/current")).get("showContactCard").asBoolean())
                .isTrue();
        String email = email();
        String key = key();
        HttpResponse<String> first = b.contact(id, key, card(email));
        String no = submitted(first);
        assertThat(first.body()).doesNotContain(email);
        Map<String, Object> q = inquiry(no);
        assertThat(q.get("source")).isEqualTo("CHAT");
        assertThat(q.get("chat_session_id")).isEqualTo(Long.parseLong(id));
        assertThat(chat(id).get("opportunity_no")).isEqualTo(q.get("opportunity_no"));
        assertThat(chat(id).get("followup_reason")).isEqualTo("CONTACT_SUBMITTED");
        JsonNode s = body(b.get(CHAT + "/current"));
        assertThat(s.get("contactSubmitted").asBoolean()).isTrue();
        assertThat(s.get("showContactCard").asBoolean()).isFalse();
        // 联系方式不进消息流
        assertThat(b.get(CHAT + "/" + id + "/messages").body()).doesNotContain(email);

        // 重放：同号、一条询盘；入口记录没了由领域认出，也不再要人机验证
        assertThat(submitted(b.contact(id, key, card(email)))).isEqualTo(no);
        redis.delete(redis.keys("*idem*"));
        human.on = true;
        assertThat(submitted(b.contact(id, key, card(email)))).isEqualTo(no);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM b2b_inquiry WHERE chat_session_id = ?")
                        .param(Long.parseLong(id))
                        .query(Long.class)
                        .single())
                .isEqualTo(1L);
        Map<String, Object> changed = card(email);
        changed.put("market", "Canada");
        assertThat(b.contact(id, key, changed).statusCode()).isEqualTo(422);

        // 人机验证打开：没有令牌 422，有令牌并入同一商机
        HttpResponse<String> noToken = b.contact(id, key(), changed);
        assertThat(noToken.statusCode()).isEqualTo(422);
        assertThat(body(noToken).get("code").asString()).isEqualTo("B2B_HUMAN_CHECK_FAILED");
        changed.put("turnstileToken", "ok");
        String second = submitted(b.contact(id, key(), changed));
        assertThat(inquiry(second).get("opportunity_no")).isEqualTo(q.get("opportunity_no"));
    }

    @Test
    void theContactCardIsCheckedLikeAnyInquiry() throws Exception {
        Browser b = new Browser();
        String id = b.talk("hello");
        Map<String, Object> f = card(email());
        assertThat(b.post(CHAT + "/" + id + "/contact", f).statusCode()).isEqualTo(400);
        assertThat(b.contact(id, "bad key", f).statusCode()).isEqualTo(400);
        f.put("consent", false);
        HttpResponse<String> r = b.contact(id, key(), f);
        assertThat(r.statusCode()).isEqualTo(400);
        assertThat(body(r).get("details").get("field").asString()).isEqualTo("consent");
        f.put("consent", true);
        f.put("company", "");
        r = b.contact(id, key(), f);
        assertThat(r.statusCode()).isEqualTo(400);
        assertThat(body(r).get("details").get("field").asString()).isEqualTo("company");
        // 别人的会话；询盘开关关着
        Browser other = new Browser();
        other.talk("x");
        assertThat(other.contact(id, key(), card(email())).statusCode()).isEqualTo(404);
        flag("b2b.inquiry", false);
        assertThat(b.contact(id, key(), card(email())).statusCode()).isEqualTo(404);
        assertThat(chat(id).get("opportunity_no")).isNull();
        // 建会话也过人机验证
        human.on = true;
        HttpResponse<String> open = new Browser().post(CHAT, Map.of("language", "en"));
        assertThat(open.statusCode()).isEqualTo(422);
        assertThat(new Browser()
                        .post(CHAT, Map.of("language", "en", "turnstileToken", "ok"))
                        .statusCode())
                .isEqualTo(201);
    }

    /** 询盘落库而挂接没跑到（进程退出）：由 InquirySubmitted 补挂，坐席清过的待跟进不会再冒出来。 */
    @Test
    void theEventLinksTheSessionWhenTheDirectCallDidNot() throws Exception {
        Browser b = new Browser();
        String id = b.talk("hello");
        InquiryReceipt r = inquiries.submit(command(email(), Long.parseLong(id)));
        await().atMost(WAIT).until(() -> r.opportunityNo().equals(chat(id).get("opportunity_no")));
        assertThat(chat(id).get("contact_submitted")).isEqualTo(1);
    }

    static SubmitInquiryCommand command(String email, Long chatSessionId) {
        return new SubmitInquiryCommand(
                key(),
                InquirySource.CHAT,
                InquiryType.WHOLESALE,
                "Acme " + email.substring(6, 14),
                "Jane Buyer",
                email,
                null,
                "United States",
                null,
                null,
                null,
                List.of(),
                List.of(),
                "en",
                null,
                Map.of(),
                "2026-11",
                null,
                chatSessionId,
                "198.51.100.7");
    }

    /** 商品是会话带入的、随页面变：重放不因它变了而 422（M1）；换一条会话用同一个 Key 是 422。 */
    @Test
    void aReplayIsNotAffectedByThePageTheBuyerIsOnNow() throws Exception {
        Browser b = new Browser();
        String id = b.talk("hello");
        Map<String, Object> f = card(email());
        String key = key();
        String no = submitted(b.contact(id, key, f));
        b.post(
                CHAT + "/" + id + "/messages",
                Map.of(
                        "clientMessageId",
                        UUID.randomUUID().toString(),
                        "text",
                        "this one",
                        "context",
                        Map.of("page", "/products/tote", "listingSlug", "tote-bag")));
        redis.delete(redis.keys("*idem*"));
        assertThat(submitted(b.contact(id, key, f))).isEqualTo(no);
        Browser other = new Browser();
        String second = other.talk("x");
        redis.delete(redis.keys("*idem*"));
        assertThat(other.contact(second, key, f).statusCode()).isEqualTo(422);
    }

    /** 超过 24 小时的表单询盘另建商机：会话仍挂原来那条；原商机关闭后再交卡片才换到新的。旧事件补投不回退，处理过的待跟进不再冒。 */
    @Test
    void theSessionFollowsOnlyTheCardAndNeverAnOlderEvent() throws Exception {
        Browser b = new Browser();
        String id = b.talk("hello");
        String first = submitted(b.contact(id, key(), card(email())));
        Object a = inquiry(first).get("opportunity_no");
        settled(first);
        jdbc.sql("UPDATE b2b_opportunity SET created_at = created_at - INTERVAL 25 HOUR WHERE opportunity_no = ?")
                .param(a)
                .update();
        jdbc.sql("UPDATE chat_session SET needs_followup = 0, followup_reason = NULL WHERE id = ?")
                .param(Long.parseLong(id))
                .update();
        String form = submitted(b.post("/inquiries", form(email()), "Idempotency-Key", key()));
        assertThat(inquiry(form).get("opportunity_no")).isNotEqualTo(a);
        assertThat(inquiry(form).get("chat_session_id")).isEqualTo(Long.parseLong(id));
        settled(form);
        assertThat(chat(id).get("opportunity_no")).isEqualTo(a);
        assertThat(chat(id).get("needs_followup")).isEqualTo(0);

        jdbc.sql("UPDATE b2b_opportunity SET status = 'LOST' WHERE id IN (SELECT opportunity_id FROM b2b_inquiry"
                        + " WHERE chat_session_id = ?)")
                .param(Long.parseLong(id))
                .update();
        String second = submitted(b.contact(id, key(), card(email())));
        Object n = inquiry(second).get("opportunity_no");
        assertThat(n).isNotEqualTo(a);
        assertThat(chat(id).get("opportunity_no")).isEqualTo(n);
        settled(second);
        jdbc.sql("UPDATE chat_session SET needs_followup = 0, followup_reason = NULL WHERE id = ?")
                .param(Long.parseLong(id))
                .update();
        // 最早那条的事件补投
        jdbc.sql("UPDATE EVENT_PUBLICATION SET completion_date = NULL WHERE listener_id LIKE '%chat%'"
                        + " AND serialized_event LIKE ?")
                .param("%" + first + "%")
                .update();
        await().atMost(WAIT).pollInterval(Duration.ofSeconds(1)).until(() -> {
            incomplete.resubmitIncompletePublicationsOlderThan(Duration.ZERO);
            return pending(first) == 0;
        });
        assertThat(chat(id).get("opportunity_no")).isEqualTo(n);
        assertThat(chat(id).get("needs_followup")).isEqualTo(0);
    }

    long pending(String inquiryNo) {
        return jdbc.sql("SELECT COUNT(*) FROM EVENT_PUBLICATION WHERE completion_date IS NULL"
                        + " AND listener_id LIKE '%chat%' AND serialized_event LIKE ?")
                .param("%" + inquiryNo + "%")
                .query(Long.class)
                .single();
    }

    /** 聊天已处理完这条询盘的事件。 */
    void settled(String inquiryNo) {
        await().atMost(WAIT).until(() -> pending(inquiryNo) == 0);
    }

    // ---------------------------------------------------------------- 忘记这个浏览器

    @Test
    void forgettingClearsTheCookieAndRevokesTheCredential() throws Exception {
        Browser b = new Browser();
        String id = b.talk("hello");
        String vid = b.vid;
        HttpResponse<String> r = b.post("/chat/forget", null);
        assertThat(r.statusCode()).as(r.body()).isEqualTo(204);
        assertThat(r.headers().allValues("Set-Cookie"))
                .anySatisfy(c -> assertThat(c)
                        .startsWith("SHOP_B2B_VID=;")
                        .contains("Max-Age=0")
                        .contains("Path=/")
                        .contains("HttpOnly"));
        assertThat(b.vid).isNull();
        assertThat(b.post("/chat/forget", null).statusCode()).isEqualTo(204);
        b.vid = vid;
        assertThat(b.get(CHAT + "/" + id + "/messages").statusCode()).isEqualTo(404);
        assertThat(b.get(CHAT + "/current").statusCode()).isEqualTo(204);
        assertThat(withText(id)).as("会话留给后台").isPositive();

        // 已登录：只清凭证，不绑定、不登出
        Browser in = new Browser();
        String other = in.talk("hello");
        long contact = contactOf(submitted(new Browser().post("/inquiries", form(email()), "Idempotency-Key", key())));
        in.login(contact);
        assertThat(in.post("/chat/forget", null).statusCode()).isEqualTo(204);
        assertThat(chat(other).get("contact_id")).isNull();
        assertThat(in.get("/me").statusCode()).isEqualTo(200);

        // CSRF 与开关照常
        HttpRequest noToken = HttpRequest.newBuilder(URI.create("http://localhost:" + port + API + "/chat/forget"))
                .header("X-Edge-Key", EDGE)
                .header("Origin", SITE)
                .POST(HttpRequest.BodyPublishers.noBody())
                .build();
        assertThat(http.send(noToken, HttpResponse.BodyHandlers.ofString()).statusCode())
                .isEqualTo(403);
        flag("chat.enabled", false);
        assertThat(b.post("/chat/forget", null).statusCode()).isEqualTo(404);
    }

    // ---------------------------------------------------------------- 表单询盘带会话

    @Test
    void aFormInquiryIsLinkedToTheVisitorsOwnRecentConversation() throws Exception {
        Browser b = new Browser();
        String id = b.talk("hello");
        String key = key();
        Map<String, Object> f = form(email());
        String no = submitted(b.post("/inquiries", f, "Idempotency-Key", key));
        assertThat(inquiry(no).get("chat_session_id")).isEqualTo(Long.parseLong(id));
        await().atMost(WAIT).until(() -> inquiry(no).get("opportunity_no").equals(chat(id).get("opportunity_no")));
        // 重放与会话无关：换个没有会话的浏览器重试仍是同一个号
        redis.delete(redis.keys("*idem*"));
        assertThat(submitted(new Browser().post("/inquiries", f, "Idempotency-Key", key)))
                .isEqualTo(no);

        // 现在这条没说过话 → 回落到之前说过话的
        assertThat(b.post(CHAT + "/" + id + "/close", null).statusCode()).isEqualTo(204);
        String blank = body(b.post(CHAT, Map.of("language", "en"))).get("id").asString();
        assertThat(blank).isNotEqualTo(id);
        String fallback = submitted(b.post("/inquiries", form(email()), "Idempotency-Key", key()));
        assertThat(inquiry(fallback).get("chat_session_id")).isEqualTo(Long.parseLong(id));

        // 没说过话的会话、别人的会话、聊天关着：不带
        Browser silent = new Browser();
        silent.post(CHAT, Map.of("language", "en"));
        String none = submitted(silent.post("/inquiries", form(email()), "Idempotency-Key", key()));
        assertThat(inquiry(none).get("chat_session_id")).isNull();
        Browser fresh = new Browser();
        fresh.vid = "x".repeat(43);
        none = submitted(fresh.post("/inquiries", form(email()), "Idempotency-Key", key()));
        assertThat(inquiry(none).get("chat_session_id")).isNull();
        flag("chat.enabled", false);
        none = submitted(b.post("/inquiries", form(email()), "Idempotency-Key", key()));
        assertThat(inquiry(none).get("chat_session_id")).isNull();
    }

    @Test
    void myInquiryShowsTheConversationOnlyToItsOwner() throws Exception {
        Browser b = new Browser();
        String id = b.talk("hello");
        String no = submitted(b.post("/inquiries", form(email()), "Idempotency-Key", key()));
        long contact = contactOf(no);
        // 换一台没有会话的设备登录：会话还没绑定到本人，不给
        Browser phone = new Browser();
        phone.login(contact);
        assertThat(body(phone.get("/me/inquiries/" + no)).get("chatSessionId").isNull())
                .isTrue();
        // 原浏览器登录并打开聊天后绑定，两边都能看
        b.login(contact);
        assertThat(body(b.get(CHAT + "/current")).get("id").asString()).isEqualTo(id);
        assertThat(body(phone.get("/me/inquiries/" + no)).get("chatSessionId").asString())
                .isEqualTo(id);
        assertThat(phone.get(CHAT + "/" + id + "/messages").statusCode()).isEqualTo(200);

        // 登出清掉访客 Cookie
        HttpResponse<String> out = b.post("/auth/logout", null);
        assertThat(out.statusCode()).isEqualTo(204);
        assertThat(out.headers().allValues("Set-Cookie"))
                .anySatisfy(c -> assertThat(c).startsWith("SHOP_B2B_VID=;").contains("Max-Age=0"));
        assertThat(b.vid).isNull();
        assertThat(b.get(CHAT + "/current").statusCode()).isEqualTo(204);
    }

    // ---------------------------------------------------------------- 匿名化

    long withText(String id) {
        return jdbc.sql("SELECT COUNT(*) FROM chat_message WHERE session_id = ? AND text_cipher IS NOT NULL")
                .param(Long.parseLong(id))
                .query(Long.class)
                .single();
    }

    @Test
    void anonymizingTheContactClearsBoundAndUnboundConversationsAndEndsTheirStreams() throws Exception {
        // 未登录、只提交过联系方式
        Browser anonymous = new Browser();
        String card = anonymous.talk("my secret");
        String email = email();
        String no = submitted(anonymous.contact(card, key(), card(email)));
        long contact = contactOf(no);
        // 另一台设备登录后的会话，没有询盘
        Browser signedIn = new Browser();
        signedIn.login(contact);
        String bound = signedIn.talk("another secret");
        // 无关的人
        Browser bystander = new Browser();
        String other = bystander.talk("unrelated");
        assertThat(directory.find(contact)).get().satisfies(a -> {
            assertThat(a.email()).isEqualTo(email);
            assertThat(a.locale()).isEqualTo("en-US");
            assertThat(a.verified()).isTrue();
        });

        SseClient s1 = anonymous.stream(card);
        SseClient s2 = signedIn.stream(bound);
        for (int run = 0; run < 2; run++) {
            new TransactionTemplate(txManager).executeWithoutResult(t -> privacy.anonymize(contact));
        }
        await().atMost(WAIT).until(() -> withText(card) == 0 && withText(bound) == 0);
        // 流中匿名化：正常结束，没有混进错误体
        assertThat(s1.next("(end)")).isEqualTo(SseClient.END);
        assertThat(s2.next("(end)")).isEqualTo(SseClient.END);
        for (String id : List.of(card, bound)) {
            assertThat(chat(id).get("anonymized_at")).isNotNull();
            assertThat(chat(id).get("contact_id")).isNull();
        }
        assertThat(withText(other)).isPositive();
        assertThat(bystander.get(CHAT + "/" + other + "/messages").statusCode()).isEqualTo(200);
        assertThat(anonymous.get(CHAT + "/" + card + "/messages").statusCode()).isEqualTo(404);
        assertThat(signedIn.get(CHAT + "/" + bound + "/messages").statusCode()).isEqualTo(404);
        assertThat(directory.find(contact)).isEmpty();
    }

    // ---------------------------------------------------------------- 往来与时间线

    @Test
    void chattingKeepsTheContactAndOpportunityAliveAndLeavesTimelineEvents() throws Exception {
        Browser b = new Browser();
        String id = b.talk("hello");
        String no = submitted(b.contact(id, key(), card(email())));
        long contact = contactOf(no);
        Object opportunity = inquiry(no).get("opportunity_id");
        b.login(contact);
        back(contact, opportunity);
        b.say(id, "still interested");
        await().atMost(WAIT).until(() -> recent(contact, opportunity) == 2);
        // 同一天只推一次
        back(contact, opportunity);
        b.say(id, "and again");
        await().during(Duration.ofSeconds(2)).atMost(WAIT).until(() -> recent(contact, opportunity) == 0);

        b.post(CHAT + "/" + id + "/handoff", null);
        b.post(CHAT + "/" + id + "/close", null);
        await().atMost(WAIT).until(() -> timeline(opportunity).size() == 2);
        assertThat(timeline(opportunity).get(0)).contains("HANDOFF").contains("BUYER_REQUEST");
        assertThat(timeline(opportunity).get(1)).contains("CLOSED").contains("BUYER");
        assertThat(String.join("", timeline(opportunity))).doesNotContain("interested");

        // 同一动作一小时内合并
        b.say(id, "back");
        b.post(CHAT + "/" + id + "/handoff", null);
        b.post(CHAT + "/" + id + "/close", null);
        await().atMost(WAIT)
                .until(() -> jdbc.sql("SELECT COUNT(*) FROM EVENT_PUBLICATION WHERE completion_date IS NULL"
                                        + " AND serialized_event LIKE ?")
                                .param("%\"bizNo\":\"" + id + "\"%")
                                .query(Long.class)
                                .single()
                        == 0);
        assertThat(timeline(opportunity))
                .hasSizeBetween(2, 4)
                .filteredOn(m -> m.contains("CLOSED"))
                .hasSizeLessThan(3);

        // 没有商机的会话不进任何时间线
        Browser anonymous = new Browser();
        String plain = anonymous.talk("x");
        anonymous.post(CHAT + "/" + plain + "/close", null);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM b2b_opportunity_event WHERE type = 'CHAT' AND ref_id = ?")
                        .param(Long.parseLong(plain))
                        .query(Long.class)
                        .single())
                .isZero();
    }

    /** 总结新版本进时间线：只有版本号与序号，没有正文；同一事件只记一次。 */
    @Test
    void aSummaryVersionIsRecordedOnTheTimeline() throws Exception {
        Browser b = new Browser();
        String id = b.talk("hello");
        String no = submitted(b.contact(id, key(), card(email())));
        Object opportunity = inquiry(no).get("opportunity_id");
        String opportunityNo = jdbc.sql("SELECT opportunity_no FROM b2b_opportunity WHERE id = ?")
                .param(opportunity)
                .query(String.class)
                .single();
        ChatSummaryReady e = new ChatSummaryReady(
                DomainEvent.newEventId(), id, Instant.now(), 3, 17, opportunityNo, "self.voyageseek.2b");
        for (int i = 0; i < 2; i++) {
            new TransactionTemplate(txManager).executeWithoutResult(s -> events.publishEvent(e));
        }
        await().atMost(WAIT).until(() -> summaryEvents(opportunity).size() == 1);
        await().during(Duration.ofSeconds(1))
                .atMost(WAIT)
                .until(() -> summaryEvents(opportunity).size() == 1);
        assertThat(json.readTree(summaryEvents(opportunity).getFirst()).propertyNames())
                .containsExactlyInAnyOrder("versionNo", "uptoSeq");
    }

    List<String> summaryEvents(Object opportunity) {
        return jdbc.sql("SELECT CAST(meta AS CHAR) FROM b2b_opportunity_event WHERE opportunity_id = ?"
                        + " AND type = 'CHAT_SUMMARY'")
                .param(opportunity)
                .query(String.class)
                .list();
    }

    void back(long contact, Object opportunity) {
        jdbc.sql("UPDATE b2b_contact SET last_activity_at = last_activity_at - INTERVAL 30 DAY WHERE id = ?")
                .param(contact)
                .update();
        jdbc.sql("UPDATE b2b_opportunity SET last_activity_at = last_activity_at - INTERVAL 30 DAY WHERE id = ?")
                .param(opportunity)
                .update();
    }

    long recent(long contact, Object opportunity) {
        return jdbc.sql("SELECT (SELECT COUNT(*) FROM b2b_contact WHERE id = ? AND last_activity_at >"
                        + " UTC_TIMESTAMP(3) - INTERVAL 1 DAY) + (SELECT COUNT(*) FROM b2b_opportunity WHERE id = ?"
                        + " AND last_activity_at > UTC_TIMESTAMP(3) - INTERVAL 1 DAY)")
                .params(contact, opportunity)
                .query(Long.class)
                .single();
    }

    List<String> timeline(Object opportunity) {
        return jdbc.sql(
                        "SELECT CAST(meta AS CHAR) FROM b2b_opportunity_event WHERE opportunity_id = ? AND type = 'CHAT'"
                                + " ORDER BY created_at, id")
                .param(opportunity)
                .query(String.class)
                .list();
    }

    // ---------------------------------------------------------------- 流中关开关

    @Test
    void streamsEndCleanlyWhenTheFeatureIsTurnedOff() throws Exception {
        Browser b = new Browser();
        String id = b.talk("hello");
        SseClient s = b.stream(id);
        flag("chat.enabled", false);
        // 3 秒轮询内发现，正常结束，没有错误体
        assertThat(s.next("(end)")).isEqualTo(SseClient.END);
        flag("chat.enabled", true);
        assertThat(b.get(CHAT + "/" + id + "/messages").statusCode()).isEqualTo(200);
    }
}
