package com.yuanyuan.app.b2b;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.atMost;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;

import com.yuanyuan.SharedContainers;
import com.yuanyuan.SharedMySql;
import com.yuanyuan.b2b.api.B2bViewer;
import com.yuanyuan.b2b.api.InquiryApi;
import com.yuanyuan.b2b.api.InquirySource;
import com.yuanyuan.b2b.api.InquiryType;
import com.yuanyuan.b2b.api.OpportunityAdminApi;
import com.yuanyuan.b2b.api.SubmitInquiryCommand;
import com.yuanyuan.chat.api.ChatBuyerApi;
import com.yuanyuan.chat.api.ChatBuyerApi.OpenCommand;
import com.yuanyuan.chat.api.ChatBuyerApi.Opened;
import com.yuanyuan.chat.api.ChatBuyerApi.SendCommand;
import com.yuanyuan.chat.api.ChatCaller;
import com.yuanyuan.chat.api.ChatContactDirectory;
import com.yuanyuan.chat.api.ChatTranslationApi;
import com.yuanyuan.chat.api.ChatTranslationApi.Preview;
import com.yuanyuan.chat.api.ChatTranslationApi.PreviewStatus;
import com.yuanyuan.chat.application.ChatTestAccess;
import com.yuanyuan.common.web.auth.Auth;
import com.yuanyuan.common.web.auth.PublicEndpoint;
import com.yuanyuan.common.web.auth.SessionLogin;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.config.application.DbFeatureFlags;
import com.yuanyuan.user.api.AdminAccountApi;
import com.yuanyuan.user.api.AdminAccountApi.CreateAccountCommand;
import com.yuanyuan.user.api.AuditApi;
import jakarta.servlet.http.HttpServletRequest;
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
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.StreamSupport;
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
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** B2B 步 3 T12：坐席台接口（真实 HTTP 与 SSE）——权限、越权、看原文审计、接起并发、接待上限、离线、转交、幂等、连接复核、开关。 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.flyway.enabled=true",
            "management.server.port=0",
            // 轮询设得很长：能及时收到说明唤醒有效
            "shop.chat.stream.poll=PT1M",
            "shop.chat.stream.ping=PT0.3S",
            "shop.chat.stream.check-every=PT0.5S",
            "shop.chat.stream.max-life=PT30S"
        })
@ActiveProfiles({"web", "test"})
class ChatDeskHttpIntegrationTest {

    static final String CHAT = "/api/admin/v1/chat";
    static final String SESSIONS = CHAT + "/sessions";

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
        Probe deskProbe() {
            return new Probe();
        }

        @Bean
        @Primary
        ChatContactDirectory deskContacts() {
            return id -> id == 777001L
                    ? Optional.of(new ChatContactDirectory.ContactAddress(
                            "jane.buyer@acme.example", "en-US", "Jane Buyer", true))
                    : Optional.empty();
        }
    }

    @TestComponent
    @RestController
    static class Probe {

        @PublicEndpoint
        @PostMapping("/api/admin/v1/it-desk-probe/login")
        String login(@RequestParam long accountId, @RequestParam Set<String> permissions, HttpServletRequest http) {
            SessionLogin.rotate(http, Duration.ofMinutes(5));
            Instant now = Instant.now();
            SessionLogin.bind(
                    http,
                    new SessionPrincipal(
                            SessionPrincipal.ADMIN,
                            accountId,
                            1L,
                            "Probe",
                            permissions,
                            now,
                            now.plusSeconds(3600),
                            accountId));
            return "ok";
        }

        /** 改会话里的权限而不换会话。 */
        @PublicEndpoint
        @PostMapping("/api/admin/v1/it-desk-probe/permissions")
        String permissions(@RequestParam Set<String> permissions, HttpServletRequest http) {
            SessionPrincipal p = Auth.admin(http);
            SessionLogin.bind(
                    http,
                    new SessionPrincipal(
                            p.accountType(),
                            p.accountId(),
                            p.sellerId(),
                            p.displayName(),
                            permissions,
                            p.authenticatedAt(),
                            p.absoluteExpiresAt(),
                            p.authSessionId()));
            return "ok";
        }

        @PublicEndpoint
        @PostMapping("/api/admin/v1/it-desk-probe/logout")
        String logout(HttpServletRequest http) {
            SessionLogin.logout(http);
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
    ChatBuyerApi buyers;

    @Autowired
    AdminAccountApi accounts;

    @Autowired
    StringRedisTemplate redis;

    @Autowired
    InquiryApi inquiries;

    @Autowired
    OpportunityAdminApi opportunities;

    @Autowired
    TransactionTemplate tx;

    @Autowired
    ApplicationContext ctx;

    @MockitoSpyBean
    AuditApi audit;

    @MockitoSpyBean
    ChatTranslationApi translations;

    final HttpClient http = HttpClient.newHttpClient();
    final List<SseClient> streams = new ArrayList<>();

    @BeforeEach
    void on() {
        flag(true);
        jdbc.sql("DELETE FROM chat_agent_presence").update();
    }

    @AfterEach
    void closeStreams() {
        streams.forEach(SseClient::close);
    }

    void flag(boolean on) {
        jdbc.sql("UPDATE feature_flag SET enabled = ? WHERE flag_key = 'chat.enabled'")
                .param(on ? 1 : 0)
                .update();
        flags.invalidate();
    }

    // ---------------------------------------------------------------- 辅助

    /** 一名登录的员工。 */
    class Staff {
        final long id;
        String sid;

        Staff(String name, String... permissions) throws Exception {
            id = accounts.createAccount(new CreateAccountCommand(
                            "chat.desk." + UUID.randomUUID().toString().substring(0, 8) + "@staff.example.test",
                            name,
                            Set.of(32L),
                            1L))
                    .accountId();
            HttpResponse<String> r = post(
                    "/api/admin/v1/it-desk-probe/login?accountId=" + id + "&permissions="
                            + String.join(",", permissions),
                    null);
            assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
            sid = r.headers().allValues("Set-Cookie").stream()
                    .filter(c -> c.startsWith("SHOP_ADMIN_SID="))
                    .map(c -> c.substring(c.indexOf('=') + 1, c.indexOf(';')))
                    .findFirst()
                    .orElseThrow();
        }

        HttpRequest.Builder request(String path, String... headers) {
            HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                    .header("X-XSRF-TOKEN", "t")
                    .header("Accept-Language", "zh-CN")
                    .header("Cookie", "XSRF-TOKEN=t" + (sid == null ? "" : "; SHOP_ADMIN_SID=" + sid));
            for (int i = 0; i + 1 < headers.length; i += 2) {
                b.header(headers[i], headers[i + 1]);
            }
            return b;
        }

        HttpResponse<String> get(String path) throws Exception {
            return http.send(request(path).build(), HttpResponse.BodyHandlers.ofString());
        }

        HttpResponse<String> post(String path, Object body, String... headers) throws Exception {
            return send("POST", path, body, headers);
        }

        HttpResponse<String> send(String method, String path, Object body, String... headers) throws Exception {
            return http.send(
                    request(path, headers)
                            .header("Content-Type", "application/json")
                            .method(
                                    method,
                                    HttpRequest.BodyPublishers.ofString(
                                            body == null ? "" : json.writeValueAsString(body)))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
        }

        HttpResponse<String> presence(String status) throws Exception {
            return send("PUT", CHAT + "/presence", Map.of("status", status));
        }

        Staff online() throws Exception {
            ok(presence("ONLINE"));
            return this;
        }

        HttpResponse<String> act(long session, String action) throws Exception {
            return post(SESSIONS + "/" + session + "/" + action, null);
        }

        HttpResponse<String> say(long session, String clientId, String text) throws Exception {
            return post(SESSIONS + "/" + session + "/messages", Map.of("clientMessageId", clientId, "text", text));
        }

        SseClient stream(long session, int after, String... headers) throws Exception {
            SseClient c = SseClient.open(
                    http,
                    request(SESSIONS + "/" + session + "/events?after=" + after, headers)
                            .header("Accept", "text/event-stream")
                            .build());
            streams.add(c);
            return c;
        }
    }

    Staff agent(String name) throws Exception {
        return new Staff(name, "chat:agent");
    }

    Staff manager() throws Exception {
        return new Staff("Manager", "chat:manage");
    }

    record Visitor(String token, long session, Long contact) {
        ChatCaller caller() {
            return new ChatCaller(token, contact);
        }
    }

    Visitor visitor() {
        return visitor(null);
    }

    Visitor visitor(Long contact) {
        Opened o = buyers.open(
                new ChatCaller(null, contact),
                new OpenCommand("en", "/products/enamel-pins", "enamel-pins", List.of("enamel-pins", "lapel-pins")));
        return new Visitor(o.newVisitorToken(), o.session().id(), contact);
    }

    int say(Visitor v, String text) {
        return buyers.send(
                        v.caller(),
                        v.session(),
                        new SendCommand(UUID.randomUUID().toString(), text, null, null))
                .seq();
    }

    JsonNode ok(HttpResponse<String> r) {
        assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
        return json.readTree(r.body());
    }

    void error(HttpResponse<String> r, int status, String code) {
        assertThat(r.statusCode()).as(r.body()).isEqualTo(status);
        assertThat(json.readTree(r.body()).get("code").asString()).isEqualTo(code);
    }

    long audits(String action, long session, long staff) {
        return jdbc.sql("SELECT COUNT(*) FROM operation_log WHERE action = ? AND target_id = ? AND account_id = ?")
                .params(action, Long.toString(session), staff)
                .query(Long.class)
                .single();
    }

    static List<String> ids(JsonNode items) {
        return StreamSupport.stream(items.spliterator(), false)
                .map(n -> n.get("id").asString())
                .toList();
    }

    static List<String> texts(JsonNode array) {
        return StreamSupport.stream(array.spliterator(), false)
                .map(JsonNode::asString)
                .toList();
    }

    // ---------------------------------------------------------------- 权限

    @Test
    void everyEndpointIsForbiddenWithoutChatPermissions() throws Exception {
        Staff sales = new Staff("Sales", "b2b:opportunity", "b2b:listing", "cs:case");
        Visitor v = visitor();
        say(v, "hi");
        String one = SESSIONS + "/" + v.session();
        for (String path : List.of(
                CHAT + "/desk",
                SESSIONS,
                one,
                one + "/transcript",
                one + "/events",
                one + "/summaries",
                CHAT + "/agents",
                CHAT + "/settings")) {
            error(sales.get(path), 403, "COMMON_FORBIDDEN");
        }
        for (String action : List.of("accept", "takeover", "end", "followup/clear")) {
            error(sales.act(v.session(), action), 403, "COMMON_FORBIDDEN");
        }
        error(sales.post(one + "/transfer", Map.of("agentId", "1")), 403, "COMMON_FORBIDDEN");
        error(sales.say(v.session(), "client-0001", "x"), 403, "COMMON_FORBIDDEN");
        error(sales.post(one + "/translate", null), 403, "COMMON_FORBIDDEN");
        error(sales.post(one + "/messages/preview", Map.of("text", "x")), 403, "COMMON_FORBIDDEN");
        error(sales.get("/api/admin/v1/b2b/reports"), 403, "COMMON_FORBIDDEN");
        error(sales.post(CHAT + "/presence/heartbeat", null), 403, "COMMON_FORBIDDEN");
        error(sales.presence("ONLINE"), 403, "COMMON_FORBIDDEN");
        error(sales.send("PUT", CHAT + "/settings", Map.of("version", 0)), 403, "COMMON_FORBIDDEN");
        // 没登录
        Staff nobody = agent("Nobody");
        nobody.sid = null;
        assertThat(nobody.get(CHAT + "/desk").statusCode()).isEqualTo(401);
        assertThat(nobody.get(one + "/events").statusCode()).isEqualTo(401);
    }

    @Test
    void managersReadEverythingButOnlyAgentsServe() throws Exception {
        Staff manager = manager();
        Staff agent = agent("Li Lei").online();
        Visitor v = visitor();
        say(v, "hello");
        JsonNode desk = ok(manager.get(CHAT + "/desk"));
        assertThat(ids(desk.get("waiting").get("items"))).contains(Long.toString(v.session()));
        // 不能接待就没有任何动作按钮
        assertThat(ok(manager.get(SESSIONS + "/" + v.session())).get("session").get("actions"))
                .isEmpty();
        error(manager.act(v.session(), "accept"), 403, "COMMON_FORBIDDEN");
        error(manager.presence("ONLINE"), 403, "COMMON_FORBIDDEN");
        error(agent.get(CHAT + "/settings"), 403, "COMMON_FORBIDDEN");
        error(agent.send("PUT", CHAT + "/settings", Map.of("version", 0)), 403, "COMMON_FORBIDDEN");
        JsonNode session = ok(agent.get(SESSIONS + "/" + v.session())).get("session");
        assertThat(texts(session.get("actions"))).containsExactly("ACCEPT", "TAKE_OVER");
    }

    @Test
    void unknownSessionsAre404AndAgentsCannotActOnSessionsTheyDoNotServe() throws Exception {
        Staff a = agent("A").online();
        Staff b = agent("B").online();
        for (String id : List.of("1", "0", "-5", "abc", "99999999999999999999")) {
            error(a.get(SESSIONS + "/" + id), 404, "CHAT_NOT_FOUND");
            error(a.get(SESSIONS + "/" + id + "/transcript"), 404, "CHAT_NOT_FOUND");
            error(a.get(SESSIONS + "/" + id + "/events"), 404, "CHAT_NOT_FOUND");
        }
        error(a.act(1, "accept"), 404, "CHAT_NOT_FOUND");
        Visitor v = visitor();
        say(v, "hello");
        ok(a.act(v.session(), "accept"));
        error(b.say(v.session(), "client-0001", "x"), 409, "CHAT_CONFLICT");
        error(b.act(v.session(), "end"), 409, "CHAT_CONFLICT");
        error(b.act(v.session(), "takeover"), 409, "CHAT_CONFLICT");
        error(b.act(v.session(), "accept"), 409, "CHAT_CONFLICT");
        error(
                b.post(SESSIONS + "/" + v.session() + "/transfer", Map.of("agentId", Long.toString(b.id))),
                409,
                "CHAT_CONFLICT");
        assertThat(texts(ok(b.get(SESSIONS + "/" + v.session())).get("session").get("actions")))
                .isEmpty();
        assertThat(texts(ok(a.get(SESSIONS + "/" + v.session())).get("session").get("actions")))
                .containsExactly("SEND", "TRANSFER", "END");
    }

    // ---------------------------------------------------------------- 接待全程

    @Test
    void servingASessionFromTheQueueOverSse() throws Exception {
        Staff a = agent("Li Lei").online();
        Visitor v = visitor();
        int first = say(v, "Hello 你好");
        JsonNode desk = ok(a.get(CHAT + "/desk"));
        assertThat(desk.get("enabled").asBoolean()).isTrue();
        assertThat(ids(desk.get("waiting").get("items"))).contains(Long.toString(v.session()));

        JsonNode accepted = ok(a.act(v.session(), "accept"));
        assertThat(accepted.get("status").asString()).isEqualTo("HUMAN_ACTIVE");
        assertThat(accepted.get("id").isString()).isTrue();
        assertThat(accepted.get("agentId").asString()).isEqualTo(Long.toString(a.id));
        assertThat(audits("chat:session-accept", v.session(), a.id)).isEqualTo(1);
        assertThat(ok(a.post(CHAT + "/presence/heartbeat", null)).get("serving").asInt())
                .isEqualTo(1);

        SseClient live = a.stream(v.session(), 0);
        assertThat(live.response.statusCode()).isEqualTo(200);
        assertThat(live.response.headers().firstValue("Content-Type").orElse(""))
                .startsWith("text/event-stream");
        assertThat(live.response.headers().firstValue("X-Accel-Buffering")).contains("no");
        assertThat(live.response.headers().firstValue("Cache-Control")).contains("no-store");
        assertThat(json.readTree(live.next("session").data()).get("status").asString())
                .isEqualTo("HUMAN_ACTIVE");
        JsonNode m = json.readTree(live.next("message").data());
        assertThat(m.get("seq").asInt()).isEqualTo(first);
        assertThat(m.get("text").asString()).isEqualTo("Hello 你好");
        // 系统消息给后台用中文（买家看英文）
        JsonNode sys = json.readTree(live.next("message").data());
        assertThat(sys.get("systemCode").asString()).isEqualTo("WAITING");
        assertThat(sys.get("text").asString()).contains("转接");
        assertThat(json.readTree(live.next("message").data()).get("systemCode").asString())
                .isEqualTo("AGENT_JOINED");

        // 坐席发出：幂等，连接上也收到，名字与客户端号都有
        JsonNode sent = ok(a.say(v.session(), "client-0001", "How can I help?"));
        assertThat(ok(a.say(v.session(), "client-0001", "How can I help?")).get("seq"))
                .isEqualTo(sent.get("seq"));
        JsonNode echoed = json.readTree(live.next("message").data());
        assertThat(echoed).isEqualTo(sent);
        assertThat(echoed.get("agentName").asString()).isEqualTo("Li Lei");
        assertThat(echoed.get("clientMessageId").asString()).isEqualTo("client-0001");
        error(a.say(v.session(), "client-0002", "x".repeat(4001)), 400, "COMMON_INVALID_ARGUMENT");
        error(a.say(v.session(), "短", "x"), 400, "COMMON_INVALID_ARGUMENT");

        // 断开后续传：Last-Event-ID 与 after 取大，不重不漏
        int seen = echoed.get("seq").asInt();
        live.close();
        int second = say(v, "MOQ?");
        int third = say(v, "And lead time?");
        SseClient again = a.stream(v.session(), 0, "Last-Event-ID", Integer.toString(seen));
        assertThat(again.next("message").id()).isEqualTo(Integer.toString(second));
        assertThat(again.next("message").id()).isEqualTo(Integer.toString(third));

        // 轮询补齐与 SSE 同一份
        JsonNode page = ok(a.get(SESSIONS + "/" + v.session() + "/transcript?after=" + seen));
        assertThat(page.get("items").size()).isEqualTo(2);
        assertThat(page.get("items").get(0).get("clientMessageId").isNull()).isTrue();
        assertThat(page.get("session").get("unansweredSince").isNull()).isFalse();
        // 自己接待的，不写查看审计
        assertThat(audits("chat:transcript:view", v.session(), a.id)).isZero();

        JsonNode ended = ok(a.act(v.session(), "end"));
        assertThat(ended.get("status").asString()).isEqualTo("CLOSED");
        assertThat(texts(ended.get("actions"))).containsExactly("TAKE_OVER");
        assertThat(audits("chat:session-end", v.session(), a.id)).isEqualTo(1);
        // 结束后 7 天内可以再接管
        assertThat(ok(a.act(v.session(), "takeover")).get("status").asString()).isEqualTo("HUMAN_ACTIVE");
        // 审计里没有正文
        assertThat(jdbc.sql("SELECT COUNT(*) FROM operation_log WHERE action LIKE 'chat:%' AND (detail LIKE '%MOQ%'"
                                + " OR detail LIKE '%help%')")
                        .query(Long.class)
                        .single())
                .isZero();
    }

    @Test
    void detailShowsTheBuyerContextWithMaskedContact() throws Exception {
        Staff a = agent("A").online();
        Visitor v = visitor(777001L);
        say(v, "hello");
        HttpResponse<String> r = a.get(SESSIONS + "/" + v.session());
        JsonNode d = ok(r);
        assertThat(r.headers().firstValue("Cache-Control")).contains("no-store");
        assertThat(d.get("contact").get("email").asString()).isEqualTo("j***@acme.example");
        assertThat(d.get("contact").get("name").asString()).isEqualTo("J*** B***");
        assertThat(r.body()).doesNotContain("jane.buyer").doesNotContain("777001");
        assertThat(d.get("session").get("signedIn").asBoolean()).isTrue();
        assertThat(d.get("session").get("page").asString()).isEqualTo("/products/enamel-pins");
        assertThat(d.get("listings").size()).isEqualTo(2);
        assertThat(d.get("listings").get(0).get("slug").asString()).isEqualTo("enamel-pins");
        assertThat(d.get("events").get(0).get("to").asString()).isEqualTo("WAITING_HUMAN");
        // 没登录的没有联系人
        Visitor anonymous = visitor();
        JsonNode plain = ok(a.get(SESSIONS + "/" + anonymous.session()));
        assertThat(plain.get("contact").isNull()).isTrue();
        assertThat(plain.get("session").get("signedIn").asBoolean()).isFalse();
    }

    // ---------------------------------------------------------------- 看原文审计

    @Test
    void readingATranscriptOneNeverServedIsAuditedOncePerWindow() throws Exception {
        Staff server = agent("Server").online();
        Staff other = agent("Other");
        Staff manager = manager();
        Visitor v = visitor();
        say(v, "my secret price is 12");
        ok(server.act(v.session(), "accept"));
        // 看会话与列表不含正文，不审计
        assertThat(other.get(SESSIONS + "/" + v.session()).body()).doesNotContain("secret price");
        ok(other.get(CHAT + "/desk"));
        assertThat(audits("chat:transcript:view", v.session(), other.id)).isZero();

        for (int i = 0; i < 4; i++) {
            ok(other.get(SESSIONS + "/" + v.session() + "/transcript?after=0"));
        }
        // 十分钟窗口内一条；恰好跨过窗口边界时两条
        assertThat(audits("chat:transcript:view", v.session(), other.id)).isBetween(1L, 2L);
        // 不从头读、走 SSE 一样要记
        ok(manager.get(SESSIONS + "/" + v.session() + "/transcript?after=1"));
        assertThat(audits("chat:transcript:view", v.session(), manager.id)).isBetween(1L, 2L);
        Staff streamer = agent("Streamer");
        assertThat(streamer.stream(v.session(), 0).next("message").data()).contains("secret price");
        assertThat(audits("chat:transcript:view", v.session(), streamer.id)).isBetween(1L, 2L);
        // 结束后最后接待的人不记
        ok(server.act(v.session(), "end"));
        ok(server.get(SESSIONS + "/" + v.session() + "/transcript"));
        assertThat(audits("chat:transcript:view", v.session(), server.id)).isZero();
        // 转走之后、重开由别人接待之后要记；历史列表同一口径
        Staff next = agent("Next").online();
        ok(server.act(v.session(), "takeover"));
        ok(server.post(SESSIONS + "/" + v.session() + "/transfer", Map.of("agentId", Long.toString(next.id))));
        assertThat(ids(ok(server.get(SESSIONS)).get("items"))).doesNotContain(Long.toString(v.session()));
        assertThat(ids(ok(next.get(SESSIONS)).get("items"))).contains(Long.toString(v.session()));
        ok(server.get(SESSIONS + "/" + v.session() + "/transcript"));
        assertThat(audits("chat:transcript:view", v.session(), server.id)).isBetween(1L, 2L);
        ok(next.act(v.session(), "end"));
        assertThat(ids(ok(next.get(SESSIONS + "?status=CLOSED")).get("items"))).contains(Long.toString(v.session()));
        assertThat(ids(ok(server.get(SESSIONS)).get("items"))).doesNotContain(Long.toString(v.session()));
        ok(next.get(SESSIONS + "/" + v.session() + "/transcript"));
        assertThat(audits("chat:transcript:view", v.session(), next.id)).isZero();
        // 不存在的会话不留审计
        error(other.get(SESSIONS + "/42/transcript"), 404, "CHAT_NOT_FOUND");
        assertThat(audits("chat:transcript:view", 42, other.id)).isZero();
        assertThat(jdbc.sql(
                                "SELECT COUNT(*) FROM operation_log WHERE action = 'chat:transcript:view' AND detail LIKE '%secret%'")
                        .query(Long.class)
                        .single())
                .isZero();
    }

    /** 轮询不每次撞库里的唯一键。 */
    @Test
    void repeatedReadsInAWindowWriteTheAuditOnce() throws Exception {
        Staff other = agent("Other");
        Visitor v = visitor();
        say(v, "hello");
        for (int i = 0; i < 6; i++) {
            ok(other.get(SESSIONS + "/" + v.session() + "/transcript?after=" + i));
        }
        verify(audit, atMost(2))
                .record(argThat(c -> c != null
                        && "chat:transcript:view".equals(c.action())
                        && Long.toString(v.session()).equals(c.targetId())));
    }

    @Test
    void withoutAnAuditRowNobodyReadsTheTranscript() throws Exception {
        Staff other = agent("Other");
        Visitor v = visitor();
        say(v, "my secret price is 12");
        doThrow(new IllegalStateException("audit down"))
                .when(audit)
                .record(argThat(c -> c != null && "chat:transcript:view".equals(c.action())));
        HttpResponse<String> page = other.get(SESSIONS + "/" + v.session() + "/transcript");
        assertThat(page.statusCode()).isEqualTo(500);
        assertThat(page.body()).doesNotContain("secret price");
        HttpResponse<String> stream = other.get(SESSIONS + "/" + v.session() + "/events");
        assertThat(stream.statusCode()).isEqualTo(500);
        assertThat(stream.body()).doesNotContain("secret price");
        reset(audit);
        assertThat(other.get(SESSIONS + "/" + v.session() + "/transcript").body())
                .contains("secret price");
        assertThat(audits("chat:transcript:view", v.session(), other.id)).isBetween(1L, 2L);
    }

    /** 已生效的操作不因审计写不上而报错：否则幂等键被释放，重试得到 409。 */
    @Test
    void aFailedAuditDoesNotUndoOrHideAnActionThatHappened() throws Exception {
        Staff a = agent("A").online();
        Visitor v = visitor();
        say(v, "hello");
        doThrow(new IllegalStateException("audit down"))
                .when(audit)
                .record(argThat(c -> c != null && c.action().startsWith("chat:session-")));
        for (String action : List.of("accept", "end")) {
            String path = SESSIONS + "/" + v.session() + "/" + action;
            String key = UUID.randomUUID().toString();
            JsonNode first = ok(a.post(path, null, "Idempotency-Key", key));
            assertThat(ok(a.post(path, null, "Idempotency-Key", key))).isEqualTo(first);
        }
        reset(audit);
        assertThat(ok(a.get(SESSIONS + "/" + v.session()))
                        .get("session")
                        .get("status")
                        .asString())
                .isEqualTo("CLOSED");
        assertThat(audits("chat:session-accept", v.session(), a.id)).isZero();
    }

    // ---------------------------------------------------------------- 按商机看

    static SubmitInquiryCommand inquiry(String email, Long chatSessionId) {
        return new SubmitInquiryCommand(
                UUID.randomUUID().toString(),
                InquirySource.CHAT,
                InquiryType.WHOLESALE,
                "Acme " + email,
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

    String opportunity(Staff owner, Long chatSessionId) {
        String no = inquiries
                .submit(inquiry(UUID.randomUUID().toString().substring(0, 12) + "@corp.example", chatSessionId))
                .opportunityNo();
        jdbc.sql("UPDATE b2b_opportunity SET owner_id = ? WHERE opportunity_no = ?")
                .params(owner.id, no)
                .update();
        return no;
    }

    int version(String no) {
        return jdbc.sql("SELECT version FROM b2b_opportunity WHERE opportunity_no = ?")
                .param(no)
                .query(Integer.class)
                .single();
    }

    static List<String> chatIds(JsonNode list) {
        return StreamSupport.stream(list.spliterator(), false)
                .map(n -> n.get("session").get("id").asString())
                .toList();
    }

    @Test
    void opportunityStaffReadTheChatsOfOpportunitiesTheyCanSeeOnly() throws Exception {
        Staff owner = new Staff("Owner", "b2b:opportunity");
        Staff other = new Staff("Other", "b2b:opportunity");
        Staff lead = new Staff("Lead", "b2b:opportunity-lead");
        Staff agent = agent("Agent").online();
        Visitor v = visitor();
        say(v, "I need 5000 badges");
        ok(agent.act(v.session(), "accept"));
        ok(agent.say(v.session(), "client-0001", "Sure"));
        String no = opportunity(owner, v.session());
        Visitor stranger = visitor();
        say(stranger, "unrelated secret");
        String chats = "/api/admin/v1/b2b/opportunities/" + no + "/chats";

        HttpResponse<String> listed = owner.get(chats);
        JsonNode list = ok(listed);
        assertThat(chatIds(list)).containsExactly(Long.toString(v.session()));
        // 系统消息不算：买家 1 + 坐席 1
        assertThat(list.get(0).get("messageCount").asInt()).isEqualTo(2);
        assertThat(list.get(0).get("session").get("actions")).isEmpty();
        assertThat(listed.body()).doesNotContain("5000 badges");
        assertThat(audits("chat:transcript:view", v.session(), owner.id)).isZero();

        HttpResponse<String> read = owner.get(chats + "/" + v.session() + "/transcript?after=0");
        JsonNode page = ok(read);
        assertThat(read.headers().firstValue("Cache-Control")).contains("no-store");
        assertThat(page.get("items").get(0).get("text").asString()).isEqualTo("I need 5000 badges");
        int seq = page.get("items").get(0).get("seq").asInt();
        assertThat(ok(owner.get(chats + "/" + v.session() + "/transcript?after=" + seq))
                        .get("items")
                        .get(0)
                        .get("seq")
                        .asInt())
                .isGreaterThan(seq);
        assertThat(audits("chat:transcript:view", v.session(), owner.id)).isBetween(1L, 2L);
        assertThat(jdbc.sql(
                                "SELECT detail FROM operation_log WHERE action = 'chat:transcript:view' AND account_id = ? LIMIT 1")
                        .param(owner.id)
                        .query(String.class)
                        .single())
                .contains(no);
        assertThat(chatIds(ok(lead.get(chats)))).containsExactly(Long.toString(v.session()));

        // 看不到的商机、别人的会话号、不存在的、不是数字：同样 404，不留审计
        error(other.get(chats), 404, "B2B_NOT_FOUND");
        error(other.get(chats + "/" + v.session() + "/transcript"), 404, "B2B_NOT_FOUND");
        for (String id : List.of(Long.toString(stranger.session()), "42", "x", "99999999999999999999")) {
            error(owner.get(chats + "/" + id + "/transcript"), 404, "B2B_NOT_FOUND");
        }
        error(owner.get("/api/admin/v1/b2b/opportunities/OP-NOPE/chats"), 404, "B2B_NOT_FOUND");
        assertThat(audits("chat:transcript:view", v.session(), other.id)).isZero();
        assertThat(audits("chat:transcript:view", stranger.session(), owner.id)).isZero();
        // 商机权限进不了坐席台的接口；坐席权限也进不了这里
        error(owner.get(SESSIONS + "/" + v.session() + "/transcript"), 403, "COMMON_FORBIDDEN");
        error(agent.get(chats), 403, "COMMON_FORBIDDEN");
        // 转给别人后立即看不到
        jdbc.sql("UPDATE b2b_opportunity SET owner_id = ? WHERE opportunity_no = ?")
                .params(other.id, no)
                .update();
        error(owner.get(chats + "/" + v.session() + "/transcript"), 404, "B2B_NOT_FOUND");
        ok(other.get(chats + "/" + v.session() + "/transcript"));
        // 没有对话的商机
        assertThat(ok(owner.get("/api/admin/v1/b2b/opportunities/" + opportunity(owner, null) + "/chats")))
                .isEmpty();
    }

    @Test
    void mergedOpportunitiesBringTheirChatsAlong() throws Exception {
        Staff owner = new Staff("Owner", "b2b:opportunity");
        Staff lead = new Staff("Lead", "b2b:opportunity-lead");
        Visitor a = visitor();
        Visitor b = visitor();
        say(a, "from a");
        say(b, "from b");
        String keep = opportunity(owner, a.session());
        String source = opportunity(lead, b.session());
        String chats = "/api/admin/v1/b2b/opportunities/" + keep + "/chats";
        error(owner.get(chats + "/" + b.session() + "/transcript"), 404, "B2B_NOT_FOUND");
        tx.executeWithoutResult(s -> opportunities.merge(keep, version(keep), source, new B2bViewer(lead.id, true)));
        assertThat(chatIds(ok(owner.get(chats))))
                .containsExactlyInAnyOrder(Long.toString(a.session()), Long.toString(b.session()));
        assertThat(ok(owner.get(chats + "/" + b.session() + "/transcript"))
                        .get("items")
                        .get(0)
                        .get("text")
                        .asString())
                .isEqualTo("from b");
        assertThat(audits("chat:transcript:view", b.session(), owner.id)).isBetween(1L, 2L);
    }

    // ---------------------------------------------------------------- 总结与翻译

    static final String SUMMARY_V1 =
            "{\"companyRole\":\"\",\"items\":\"badges\",\"quantity\":\"\",\"market\":\"\",\"useCase\":\"\",\"customization\":\"\","
                    + "\"timing\":\"\",\"budget\":\"\",\"nextStep\":\"\",\"concerns\":[],\"unresolved\":[],\"aiAnswered\":[],\"messageRefs\":[1]}";

    @Test
    void summariesComeNewestFirstWithTheSameRightsAndAuditAsTheTranscript() throws Exception {
        Staff agent = agent("Agent").online();
        Staff other = agent("Other");
        Visitor v = visitor();
        say(v, "I need badges");
        ok(agent.act(v.session(), "accept"));
        String path = SESSIONS + "/" + v.session() + "/summaries";
        assertThat(ok(agent.get(path)).get("items")).isEmpty();
        ChatTestAccess.summary(ctx, v.session(), 1, 1, SUMMARY_V1);
        ChatTestAccess.summary(
                ctx,
                v.session(),
                2,
                3,
                SUMMARY_V1
                        .replace("\"quantity\":\"\"", "\"quantity\":\"5000\"")
                        .replace("\"unresolved\":[]", "\"unresolved\":[\"价格\"]"));
        HttpResponse<String> r = other.get(path);
        JsonNode items = ok(r).get("items");
        assertThat(r.headers().firstValue("Cache-Control")).contains("no-store");
        assertThat(items.size()).isEqualTo(2);
        assertThat(items.get(0).get("versionNo").asInt()).isEqualTo(2);
        assertThat(items.get(0).get("uptoSeq").asInt()).isEqualTo(3);
        assertThat(items.get(0).get("quantity").asString()).isEqualTo("5000");
        assertThat(texts(items.get(0).get("unresolved"))).containsExactly("价格");
        assertThat(items.get(0).get("messageRefs").get(0).asInt()).isEqualTo(1);
        assertThat(items.get(1).get("items").asString()).isEqualTo("badges");
        assertThat(audits("chat:transcript:view", v.session(), other.id)).isBetween(1L, 2L);
        assertThat(audits("chat:transcript:view", v.session(), agent.id)).isZero();
        error(other.get(SESSIONS + "/42/summaries"), 404, "CHAT_NOT_FOUND");
    }

    @Test
    void aLateTranslationIsPushedAgainWithoutMovingTheCursor() throws Exception {
        Staff agent = agent("Agent").online();
        Visitor v = visitor();
        int seq = say(v, "What is the MOQ?");
        ok(agent.act(v.session(), "accept"));
        SseClient live = agent.stream(v.session(), 0);
        SseClient.Event first = live.next("message");
        assertThat(first.id()).isEqualTo(Integer.toString(seq));
        assertThat(json.readTree(first.data()).get("translations")).isEmpty();
        ChatTestAccess.translated(ctx, v.session(), seq, "起订量是多少？");
        SseClient.Event again = live.next("message");
        while (again != null && again.id() != null) {
            again = live.next("message");
        }
        assertThat(again).isNotNull();
        JsonNode m = json.readTree(again.data());
        assertThat(m.get("seq").asInt()).isEqualTo(seq);
        assertThat(m.get("translations").get("zh").asString()).isEqualTo("起订量是多少？");
        assertThat(m.get("translationFailed").asBoolean()).isFalse();
    }

    @Test
    void previewAndTranslateGoThroughTheDomainAndTheConfirmedTranslationIsStored() throws Exception {
        Staff agent = agent("Agent").online();
        Staff other = agent("Other").online();
        Staff manager = manager();
        Visitor v = visitor();
        say(v, "hello");
        String one = SESSIONS + "/" + v.session();
        // 没接待：不能预览
        error(agent.post(one + "/messages/preview", Map.of("text", "你好")), 409, "CHAT_CONFLICT");
        ok(agent.act(v.session(), "accept"));
        error(other.post(one + "/messages/preview", Map.of("text", "你好")), 409, "CHAT_CONFLICT");
        error(manager.post(one + "/messages/preview", Map.of("text", "你好")), 403, "COMMON_FORBIDDEN");
        // 开关默认关
        JsonNode off = ok(agent.post(one + "/messages/preview", Map.of("text", "你好")));
        assertThat(off.get("status").asString()).isEqualTo("DISABLED");
        assertThat(off.get("translation").isNull()).isTrue();
        doReturn(new Preview(PreviewStatus.OK, "en", "Hello there"))
                .when(translations)
                .preview(v.session(), agent.id, "你好");
        HttpResponse<String> r = agent.post(one + "/messages/preview", Map.of("text", "你好"));
        assertThat(r.headers().firstValue("Cache-Control")).contains("no-store");
        assertThat(ok(r).get("translation").asString()).isEqualTo("Hello there");
        JsonNode sent = ok(agent.post(
                one + "/messages",
                Map.of("clientMessageId", "client-0001", "text", "你好", "translation", "Hello there!")));
        assertThat(sent.get("translations").get("en").asString()).isEqualTo("Hello there!");
        assertThat(buyers.messages(v.caller(), v.session(), 0, 100)
                        .items()
                        .getLast()
                        .translations())
                .containsEntry("en", "Hello there!");

        // 补译：权限与审计同原文；开关关着原样返回；看不到的会话不调
        assertThat(ok(manager.post(one + "/translate", null)).get("items").size())
                .isEqualTo(2);
        assertThat(audits("chat:transcript:view", v.session(), manager.id)).isBetween(1L, 2L);
        error(manager.post(SESSIONS + "/42/translate", null), 404, "CHAT_NOT_FOUND");
        // 同一会话 10 秒一次，换人也一样
        HttpResponse<String> again = agent.post(one + "/translate", null);
        error(again, 429, "COMMON_RATE_LIMITED");
        assertThat(Long.parseLong(again.headers().firstValue("Retry-After").orElseThrow()))
                .isBetween(1L, 10L);
        verify(translations, atMost(1)).translateRecent(v.session());
        verify(translations, never()).translateRecent(42L);
        // 正文不进审计
        assertThat(jdbc.sql("SELECT COUNT(*) FROM operation_log WHERE action LIKE 'chat:%' AND detail LIKE '%Hello%'")
                        .query(Long.class)
                        .single())
                .isZero();
        // 聊天开关关着：不能预览
        flag(false);
        error(agent.post(one + "/messages/preview", Map.of("text", "你好")), 503, "CHAT_DISABLED");
    }

    @Test
    void opportunityStaffReadSummariesAndTranslateOnlyTheChatsTheyMayRead() throws Exception {
        Staff owner = new Staff("Owner", "b2b:opportunity");
        Staff other = new Staff("Other", "b2b:opportunity");
        Visitor v = visitor();
        say(v, "I need badges");
        String no = opportunity(owner, v.session());
        Visitor stranger = visitor();
        say(stranger, "unrelated");
        ChatTestAccess.summary(ctx, v.session(), 1, 1, SUMMARY_V1);
        String chat = "/api/admin/v1/b2b/opportunities/" + no + "/chats/" + v.session();
        assertThat(ok(owner.get(chat + "/summaries"))
                        .get("items")
                        .get(0)
                        .get("items")
                        .asString())
                .isEqualTo("badges");
        assertThat(audits("chat:transcript:view", v.session(), owner.id)).isBetween(1L, 2L);
        assertThat(ok(owner.post(chat + "/translate", null))
                        .get("items")
                        .get(0)
                        .get("text")
                        .asString())
                .isEqualTo("I need badges");
        error(other.get(chat + "/summaries"), 404, "B2B_NOT_FOUND");
        error(other.post(chat + "/translate", null), 404, "B2B_NOT_FOUND");
        String strange = "/api/admin/v1/b2b/opportunities/" + no + "/chats/" + stranger.session();
        error(owner.get(strange + "/summaries"), 404, "B2B_NOT_FOUND");
        error(owner.post(strange + "/translate", null), 404, "B2B_NOT_FOUND");
        assertThat(audits("chat:transcript:view", stranger.session(), owner.id)).isZero();
        verify(translations, never()).translateRecent(stranger.session());
    }

    @Test
    void theDetailSaysWhetherAiCanServeThisSession() throws Exception {
        Staff agent = agent("Agent").online();
        Visitor v = visitor();
        say(v, "hello");
        JsonNode ai = ok(agent.get(SESSIONS + "/" + v.session())).get("ai");
        assertThat(ai.get("off").asString()).isEqualTo("DISABLED");
        assertThat(ai.get("handoffReason").isNull()).isTrue();
    }

    // ---------------------------------------------------------------- 报表与水位

    @Test
    void reportsAreForLeadsAndTheRangeIsValidated() throws Exception {
        Staff lead = new Staff("Lead", "b2b:opportunity-lead");
        String base = "/api/admin/v1/b2b/reports";
        JsonNode r = ok(lead.get(base));
        assertThat(r.get("opportunities").get("stages").size()).isEqualTo(6);
        assertThat(r.get("chats").get("sessions").asLong()).isNotNegative();
        assertThat(r.get("ai").get("limitUsd").decimalValue()).isPositive();
        assertThat(java.time.LocalDate.parse(r.get("to").asString()).toEpochDay()
                        - java.time.LocalDate.parse(r.get("from").asString()).toEpochDay())
                .isEqualTo(29);
        assertThat(ok(lead.get(base + "?from=2020-01-01&to=2020-12-31"))
                        .get("from")
                        .asString())
                .isEqualTo("2020-01-01");
        for (String q : List.of("?from=2026-02-02&to=2026-02-01", "?from=2024-01-01&to=2026-02-01", "?from=x")) {
            assertThat(lead.get(base + q).statusCode()).as(q).isEqualTo(400);
        }
        error(new Staff("Sales", "b2b:opportunity", "chat:manage").get(base), 403, "COMMON_FORBIDDEN");
    }

    @Test
    void theKnowledgePageShowsHowBigTheSystemPromptIs() throws Exception {
        Staff editor = new Staff("Editor", "b2b:kb");
        JsonNode s = ok(editor.get("/api/admin/v1/b2b/kb/prompt-size"));
        assertThat(s.get("limit").asInt()).isEqualTo(60_000);
        assertThat(s.get("instructions").asInt()).isBetween(500, 5000);
        assertThat(s.get("total").asInt())
                .isEqualTo(s.get("instructions").asInt()
                        + s.get("catalog").asInt()
                        + s.get("articles").asInt());
        assertThat(s.get("over").asBoolean()).isFalse();
        error(new Staff("Agent", "chat:agent").get("/api/admin/v1/b2b/kb/prompt-size"), 403, "COMMON_FORBIDDEN");
    }

    // ---------------------------------------------------------------- 离开页面

    @Test
    void leavingThePageShortensTheOnlineTimeButAHeartbeatBringsItBack() throws Exception {
        Staff a = agent("A").online();
        assertThat(a.post(CHAT + "/presence/leave", null).statusCode()).isEqualTo(204);
        // 还在宽限期：刷新页面不闪成离线
        assertThat(ok(a.get(CHAT + "/agents")).size()).isEqualTo(1);
        jdbc.sql("UPDATE chat_agent_presence SET heartbeat_at = heartbeat_at - INTERVAL 36 SECOND WHERE agent_id = ?")
                .param(a.id)
                .update();
        assertThat(ok(a.get(CHAT + "/agents")).size()).isZero();
        // 重复离开不会把心跳拨晚
        a.post(CHAT + "/presence/leave", null);
        assertThat(ok(a.get(CHAT + "/agents")).size()).isZero();
        // 重新打开页面：状态还在
        assertThat(ok(a.post(CHAT + "/presence/heartbeat", null)).get("status").asString())
                .isEqualTo("ONLINE");
        assertThat(new Staff("M", "chat:manage")
                        .post(CHAT + "/presence/leave", null)
                        .statusCode())
                .isEqualTo(403);
    }

    // ---------------------------------------------------------------- 并发、上限、离线、转交

    @Test
    void onlyOneOfTwoAgentsAcceptsAtTheSameTime() throws Exception {
        Staff a = agent("A").online();
        Staff b = agent("B").online();
        for (int i = 0; i < 5; i++) {
            Visitor v = visitor();
            say(v, "hello " + i);
            CyclicBarrier start = new CyclicBarrier(2);
            try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
                List<Future<HttpResponse<String>>> both = new ArrayList<>();
                for (Staff s : List.of(a, b)) {
                    both.add(pool.submit((Callable<HttpResponse<String>>) () -> {
                        start.await();
                        return s.act(v.session(), "accept");
                    }));
                }
                List<Integer> codes = new ArrayList<>();
                for (Future<HttpResponse<String>> f : both) {
                    codes.add(f.get().statusCode());
                }
                assertThat(codes).containsExactlyInAnyOrder(200, 409);
            }
            assertThat(audits("chat:session-accept", v.session(), a.id)
                            + audits("chat:session-accept", v.session(), b.id))
                    .isEqualTo(1);
            Staff winner = ok(a.get(SESSIONS + "/" + v.session()))
                            .get("session")
                            .get("agentId")
                            .asString()
                            .equals(Long.toString(a.id))
                    ? a
                    : b;
            ok(winner.act(v.session(), "end"));
        }
    }

    /** 一名坐席同时接两个会话而只剩一个名额：恰好接起一个。 */
    @Test
    void capacityHoldsUnderConcurrencyAndOfflineAgentsCannotAccept() throws Exception {
        Staff a = agent("A").online();
        int capacity =
                ok(a.post(CHAT + "/presence/heartbeat", null)).get("capacity").asInt();
        for (int i = 0; i < capacity - 1; i++) {
            Visitor v = visitor();
            say(v, "fill " + i);
            ok(a.act(v.session(), "accept"));
        }
        Visitor x = visitor();
        Visitor y = visitor();
        say(x, "x");
        say(y, "y");
        CyclicBarrier start = new CyclicBarrier(2);
        List<HttpResponse<String>> results = new ArrayList<>();
        try (ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<HttpResponse<String>>> both = new ArrayList<>();
            for (Visitor v : List.of(x, y)) {
                both.add(pool.submit((Callable<HttpResponse<String>>) () -> {
                    start.await();
                    return a.act(v.session(), "accept");
                }));
            }
            for (Future<HttpResponse<String>> f : both) {
                results.add(f.get());
            }
        }
        assertThat(results.stream().map(HttpResponse::statusCode)).containsExactlyInAnyOrder(200, 409);
        HttpResponse<String> full =
                results.stream().filter(r -> r.statusCode() == 409).findFirst().orElseThrow();
        error(full, 409, "CHAT_AGENT_FULL");
        assertThat(full.body()).contains("上限");
        assertThat(ok(a.post(CHAT + "/presence/heartbeat", null)).get("serving").asInt())
                .isEqualTo(capacity);
        long left = results.get(0).statusCode() == 409 ? x.session() : y.session();

        // 满了不能接起、能接管；没上线的两样都不行
        Staff off = agent("Off");
        Staff spare = agent("Spare").online();
        error(off.act(left, "accept"), 409, "CHAT_AGENT_OFFLINE");
        error(off.act(left, "takeover"), 409, "CHAT_AGENT_OFFLINE");
        // 暂离不能接起
        ok(spare.presence("AWAY"));
        error(spare.act(left, "accept"), 409, "CHAT_AGENT_OFFLINE");
        ok(a.act(left, "takeover"));

        // 转交：目标离线、满、给自己、不是数字
        String transfer = SESSIONS + "/" + left + "/transfer";
        error(a.post(transfer, Map.of("agentId", Long.toString(off.id))), 409, "CHAT_TARGET_OFFLINE");
        error(a.post(transfer, Map.of("agentId", Long.toString(spare.id))), 409, "CHAT_TARGET_OFFLINE");
        error(a.post(transfer, Map.of("agentId", Long.toString(a.id))), 409, "CHAT_CONFLICT");
        error(a.post(transfer, Map.of("agentId", "x")), 400, "COMMON_INVALID_ARGUMENT");
        error(a.post(transfer, new HashMap<>()), 400, "COMMON_INVALID_ARGUMENT");
        ok(spare.online().get(CHAT + "/desk"));
        JsonNode list = ok(a.get(CHAT + "/agents"));
        assertThat(StreamSupport.stream(list.spliterator(), false)
                        .filter(n -> n.get("agentId").asString().equals(Long.toString(spare.id)))
                        .map(n -> n.get("name").asString() + n.get("available").asBoolean())
                        .toList())
                .containsExactly("Sparetrue");
        JsonNode moved = ok(a.post(transfer, Map.of("agentId", Long.toString(spare.id))));
        assertThat(moved.get("agentName").asString()).isEqualTo("Spare");
        assertThat(audits("chat:session-transfer", left, a.id)).isEqualTo(1);
        error(a.say(left, "client-0009", "still me?"), 409, "CHAT_CONFLICT");
        Visitor z = visitor();
        say(z, "z");
        ok(spare.act(z.session(), "accept"));
        error(
                spare.post(SESSIONS + "/" + z.session() + "/transfer", Map.of("agentId", Long.toString(a.id))),
                409,
                "CHAT_TARGET_FULL");
    }

    @Test
    void writesReplayUnderTheSameIdempotencyKey() throws Exception {
        Staff a = agent("A").online();
        Visitor v = visitor();
        say(v, "hello");
        String key = UUID.randomUUID().toString();
        String path = SESSIONS + "/" + v.session() + "/accept";
        JsonNode first = ok(a.post(path, null, "Idempotency-Key", key));
        ok(a.act(v.session(), "end"));
        // 重放返回首次结果，不会再接起、不再记审计
        assertThat(ok(a.post(path, null, "Idempotency-Key", key))).isEqualTo(first);
        assertThat(ok(a.get(SESSIONS + "/" + v.session()))
                        .get("session")
                        .get("status")
                        .asString())
                .isEqualTo("CLOSED");
        assertThat(audits("chat:session-accept", v.session(), a.id)).isEqualTo(1);
        // 同一个键换会话
        Visitor w = visitor();
        say(w, "hello");
        assertThat(a.post(SESSIONS + "/" + w.session() + "/accept", null, "Idempotency-Key", key)
                        .statusCode())
                .isEqualTo(422);
    }

    @Test
    void followupIsListedAndCleared() throws Exception {
        Staff a = agent("A");
        Visitor v = visitor();
        // 没有人在线：留言并置待跟进
        say(v, "please call me");
        JsonNode desk = ok(a.get(CHAT + "/desk"));
        assertThat(ids(desk.get("followup").get("items"))).contains(Long.toString(v.session()));
        assertThat(ids(desk.get("message").get("items"))).contains(Long.toString(v.session()));
        JsonNode cleared = ok(a.act(v.session(), "followup/clear"));
        assertThat(cleared.get("needsFollowup").asBoolean()).isFalse();
        assertThat(texts(cleared.get("actions"))).doesNotContain("CLEAR_FOLLOWUP");
        assertThat(audits("chat:followup-clear", v.session(), a.id)).isEqualTo(1);
        assertThat(ids(ok(a.get(CHAT + "/desk")).get("followup").get("items")))
                .doesNotContain(Long.toString(v.session()));
    }

    // ---------------------------------------------------------------- 历史

    @Test
    void historyIsLimitedToOwnSessionsWithoutManage() throws Exception {
        Staff a = agent("A").online();
        Staff b = agent("B");
        Staff manager = manager();
        String word = "zeta" + UUID.randomUUID().toString().substring(0, 8);
        Visitor v = visitor();
        say(v, "about " + word + " and bob@corp.example");
        ok(a.act(v.session(), "accept"));
        ok(a.say(v.session(), "client-0001", "sure"));
        String id = Long.toString(v.session());
        assertThat(ids(ok(a.get(SESSIONS + "?keyword=" + word)).get("items"))).containsExactly(id);
        assertThat(ids(ok(b.get(SESSIONS + "?keyword=" + word)).get("items"))).isEmpty();
        assertThat(ids(ok(manager.get(SESSIONS + "?keyword=" + word)).get("items")))
                .containsExactly(id);
        assertThat(ids(ok(manager.get(SESSIONS + "?mine=true&keyword=" + word)).get("items")))
                .isEmpty();
        // 只搜掩码文；列表不含正文
        assertThat(ok(manager.get(SESSIONS + "?keyword=bob@corp")).get("total").asInt())
                .isZero();
        assertThat(manager.get(SESSIONS + "?keyword=" + word).body()).doesNotContain(word);
        assertThat(ids(ok(manager.get(SESSIONS + "?status=HUMAN_ACTIVE&keyword=" + word))
                        .get("items")))
                .containsExactly(id);
        assertThat(ids(ok(manager.get(SESSIONS + "?status=CLOSED&keyword=" + word))
                        .get("items")))
                .isEmpty();
        Instant now = Instant.now();
        assertThat(ids(ok(manager.get(SESSIONS + "?keyword=" + word + "&from=" + now.minusSeconds(3600) + "&to="
                                + now.plusSeconds(60)))
                        .get("items")))
                .containsExactly(id);
        assertThat(ids(ok(manager.get(SESSIONS + "?keyword=" + word + "&to=" + now.minusSeconds(3600)))
                        .get("items")))
                .isEmpty();
        assertThat(ids(ok(manager.get(SESSIONS + "?keyword=" + word + "&from=" + now.plusSeconds(3600)))
                        .get("items")))
                .isEmpty();
        error(manager.get(SESSIONS + "?keyword=" + "k".repeat(101)), 400, "COMMON_INVALID_ARGUMENT");
        assertThat(manager.get(SESSIONS + "?status=NOPE").statusCode()).isEqualTo(400);
    }

    // ---------------------------------------------------------------- 连接复核与开关

    @Test
    void streamsEndWhenTheStaffSessionOrTheAccountGoesAway() throws Exception {
        Visitor v = visitor();
        say(v, "hello");
        // 登出
        Staff out = agent("Out");
        SseClient s1 = out.stream(v.session(), 0);
        assertThat(s1.next("message").name()).isEqualTo("message");
        assertThat(out.post("/api/admin/v1/it-desk-probe/logout", null).statusCode())
                .isEqualTo(200);
        assertThat(s1.next("(end)")).isEqualTo(SseClient.END);
        // 停用账号（删掉全部会话）
        Staff fired = agent("Fired");
        SseClient s2 = fired.stream(v.session(), 0);
        assertThat(s2.next("message").name()).isEqualTo("message");
        accounts.disable(fired.id, 1L);
        assertThat(s2.next("(end)")).isEqualTo(SseClient.END);
        assertThat(fired.get(SESSIONS + "/" + v.session() + "/events").statusCode())
                .isEqualTo(401);
        // 权限被撤销而会话还在
        Staff demoted = agent("Demoted");
        SseClient s4 = demoted.stream(v.session(), 0);
        assertThat(s4.next("message").name()).isEqualTo("message");
        assertThat(demoted.post("/api/admin/v1/it-desk-probe/permissions?permissions=b2b:listing", null)
                        .statusCode())
                .isEqualTo(200);
        assertThat(s4.next("(end)")).isEqualTo(SseClient.END);
        error(demoted.get(SESSIONS + "/" + v.session() + "/transcript"), 403, "COMMON_FORBIDDEN");
        // 没有变化的照常活着：多次复核之后还能收到新消息
        Staff stays = agent("Stays");
        SseClient s3 = stays.stream(v.session(), 0);
        for (int i = 0; i < 6; i++) {
            assertThat(s3.next("ping").name()).isEqualTo("ping");
        }
        int seq = say(v, "still there?");
        for (SseClient.Event e = s3.next("message"); ; e = s3.next("message")) {
            assertThat(e.name()).isEqualTo("message");
            if (e.id().equals(Integer.toString(seq))) {
                break;
            }
        }
    }

    @Test
    void withTheSwitchOffServingStopsWhileHistoryAndSettingsWork() throws Exception {
        Staff a = agent("A").online();
        Visitor v = visitor();
        say(v, "hello");
        ok(a.act(v.session(), "accept"));
        SseClient live = a.stream(v.session(), 0);
        assertThat(live.next("message").name()).isEqualTo("message");
        flag(false);
        assertThat(live.next("(end)")).isEqualTo(SseClient.END);
        error(a.get(SESSIONS + "/" + v.session() + "/events"), 503, "CHAT_DISABLED");
        error(a.act(v.session(), "accept"), 503, "CHAT_DISABLED");
        error(a.act(v.session(), "takeover"), 503, "CHAT_DISABLED");
        error(a.say(v.session(), "client-0001", "x"), 503, "CHAT_DISABLED");
        error(a.post(SESSIONS + "/" + v.session() + "/transfer", Map.of("agentId", "1")), 503, "CHAT_DISABLED");
        error(a.presence("ONLINE"), 503, "CHAT_DISABLED");
        assertThat(ok(a.post(CHAT + "/presence/heartbeat", null)).get("enabled").asBoolean())
                .isFalse();
        ok(a.presence("OFFLINE"));
        assertThat(ok(a.get(CHAT + "/desk")).get("enabled").asBoolean()).isFalse();
        ok(a.get(SESSIONS + "/" + v.session() + "/transcript"));
        ok(a.act(v.session(), "end"));
        ok(manager().get(CHAT + "/settings"));
    }

    // ---------------------------------------------------------------- 设置

    @Test
    void settingsAreValidatedVersionedAndAudited() throws Exception {
        Staff m = manager();
        JsonNode before = ok(m.get(CHAT + "/settings"));
        int version = before.get("version").asInt();
        Map<String, Object> hours = Map.of(
                "timezone",
                "Asia/Shanghai",
                "days",
                List.of(Map.of("day", "MON", "open", "09:00", "close", "18:00")),
                "holidays",
                List.of("2027-01-01"));
        JsonNode saved = ok(m.send("PUT", CHAT + "/settings", Map.of("hours", hours, "version", version)));
        assertThat(saved.get("version").asInt()).isEqualTo(version + 1);
        assertThat(ok(m.get(CHAT + "/settings"))).isEqualTo(saved);
        error(m.send("PUT", CHAT + "/settings", Map.of("hours", hours, "version", version)), 409, "CHAT_CONFLICT");
        for (Object bad : List.of(
                Map.of("timezone", "Nowhere/Land", "days", hours.get("days")),
                Map.of("timezone", "Asia/Shanghai", "days", List.of()),
                Map.of("timezone", "Asia/Shanghai", "days", java.util.Collections.singletonList(null)),
                Map.of(
                        "timezone",
                        "Asia/Shanghai",
                        "days",
                        hours.get("days"),
                        "holidays",
                        java.util.Collections.singletonList(null)),
                Map.of(
                        "timezone",
                        "Asia/Shanghai",
                        "days",
                        List.of(Map.of("day", "MON", "open", "18:00", "close", "09:00"))))) {
            error(
                    m.send("PUT", CHAT + "/settings", Map.of("hours", bad, "version", version + 1)),
                    400,
                    "COMMON_INVALID_ARGUMENT");
        }
        error(m.send("PUT", CHAT + "/settings", Map.of("hours", hours)), 400, "COMMON_INVALID_ARGUMENT");
        JsonNode hidden = ok(m.send("PUT", CHAT + "/settings", Map.of("version", version + 1)));
        assertThat(hidden.get("hours").isNull()).isTrue();
        assertThat(jdbc.sql("SELECT COUNT(*) FROM operation_log WHERE action = 'chat:settings-save' AND account_id = ?")
                        .param(m.id)
                        .query(Long.class)
                        .single())
                .isEqualTo(2);
    }

    @Test
    void todoCardLinksToTheDesk() throws Exception {
        Staff a = agent("A");
        visitorWaiting();
        HttpResponse<String> r = a.get("/api/admin/v1/dashboard");
        assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
        assertThat(r.body()).contains("/chat/desk");
    }

    void visitorWaiting() {
        say(visitor(), "anyone?");
    }
}
