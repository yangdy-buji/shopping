package com.yuanyuan.app.b2b;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.yuanyuan.SharedContainers;
import com.yuanyuan.SharedMySql;
import com.yuanyuan.chat.api.ChatAgentApi;
import com.yuanyuan.chat.api.ChatPresenceApi;
import com.yuanyuan.chat.api.ChatPresenceStatus;
import com.yuanyuan.chat.api.ChatSender;
import com.yuanyuan.chat.api.ChatSessionQueryApi;
import com.yuanyuan.chat.application.ChatTestAccess;
import com.yuanyuan.common.web.auth.B2bContactOnly;
import com.yuanyuan.common.web.auth.SessionLogin;
import com.yuanyuan.common.web.auth.SessionPrincipal;
import com.yuanyuan.config.application.DbFeatureFlags;
import com.yuanyuan.user.api.AdminAccountApi;
import com.yuanyuan.user.api.AdminAccountApi.CreateAccountCommand;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.redis.autoconfigure.DataRedisConnectionDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** B2B 步 3 T11：站点聊天接口（真实 HTTP）——开关、Cookie、越权、幂等、SSE 续传与结束、连接上限、会话失效后的异步分发。 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.flyway.enabled=true",
            "management.server.port=0",
            "shop.b2b.edge-keys=" + B2bChatHttpIntegrationTest.EDGE,
            "shop.b2b.allowed-origins=" + B2bChatHttpIntegrationTest.SITE,
            // 轮询设得很长：能及时收到说明唤醒有效
            "shop.chat.stream.poll=PT1M",
            "shop.chat.stream.ping=PT0.3S",
            "shop.chat.stream.check-every=PT0.5S",
            "shop.chat.stream.max-life=PT4S",
            // 配置里的人工状态不缓存
            "shop.b2b.config-cache=PT0S"
        })
@ActiveProfiles({"web", "test"})
@ExtendWith(OutputCaptureExtension.class)
class B2bChatHttpIntegrationTest {

    static final String EDGE = "edge-chat-edge-chat-edge-chat-edge-chat";
    static final String SITE = "https://site.example.test";
    static final String CHAT = "/api/b2b/v1/chat/sessions";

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
        Probe chatProbe() {
            return new Probe();
        }
    }

    /** 登录、登出与一个须登录的 SSE（异步分发时身份已失效）。 */
    @TestComponent
    @RestController
    static class Probe {

        @PostMapping("/api/b2b/v1/it-chat-probe/login")
        String login(@RequestParam long contactId, @RequestParam long seconds, HttpServletRequest http) {
            SessionLogin.rotate(http, Duration.ofMinutes(5));
            Instant now = Instant.now();
            SessionLogin.bind(
                    http,
                    new SessionPrincipal(
                            SessionPrincipal.B2B_CONTACT,
                            contactId,
                            null,
                            "Probe",
                            Set.of(),
                            now,
                            now.plusSeconds(seconds),
                            987654321L));
            return "ok";
        }

        @PostMapping("/api/b2b/v1/it-chat-probe/logout")
        String logout(HttpServletRequest http) {
            http.getSession(false).invalidate();
            return "ok";
        }

        @B2bContactOnly
        @GetMapping("/api/b2b/v1/it-chat-probe/sse")
        SseEmitter sse() {
            SseEmitter e = new SseEmitter(60_000L);
            Thread.ofVirtual().start(() -> {
                try {
                    e.send(SseEmitter.event().name("hello").data("1"));
                    TimeUnit.MILLISECONDS.sleep(1500);
                    e.complete();
                } catch (Exception x) {
                    e.completeWithError(x);
                }
            });
            return e;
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
    ChatAgentApi agents;

    @Autowired
    ChatSessionQueryApi queries;

    @Autowired
    ApplicationContext ctx;

    @Autowired
    ChatPresenceApi presence;

    @Autowired
    AdminAccountApi accounts;

    @Autowired
    StringRedisTemplate redis;

    final HttpClient http = HttpClient.newHttpClient();
    final List<SseClient> streams = new ArrayList<>();

    @BeforeEach
    void on() {
        flag(true);
        jdbc.sql("UPDATE feature_flag SET enabled = 1 WHERE flag_key = 'b2b.account'")
                .update();
        flags.invalidate();
        jdbc.sql("DELETE FROM chat_agent_presence").update();
        // 限频计数从头来
        redis.delete(redis.keys("b2b:rl:*"));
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

    /** 一个浏览器：访客 Cookie 与登录会话。 */
    static class Browser {
        String vid;
        String sid;

        String cookies() {
            return "XSRF-TOKEN=t"
                    + (vid == null ? "" : "; SHOP_B2B_VID=" + vid)
                    + (sid == null ? "" : "; SHOP_B2B_SID=" + sid);
        }
    }

    HttpRequest.Builder request(Browser b, String path) {
        return HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("X-Edge-Key", EDGE)
                .header("Origin", SITE)
                .header("X-XSRF-TOKEN", "t")
                .header("Cookie", b.cookies());
    }

    HttpResponse<String> get(Browser b, String path, String... headers) throws Exception {
        HttpRequest.Builder r = request(b, path);
        for (int i = 0; i + 1 < headers.length; i += 2) {
            r.header(headers[i], headers[i + 1]);
        }
        return keep(b, http.send(r.build(), HttpResponse.BodyHandlers.ofString()));
    }

    HttpResponse<String> post(Browser b, String path, Object body) throws Exception {
        HttpResponse<String> r = http.send(
                request(b, path)
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(body == null ? "" : json.writeValueAsString(body)))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        return keep(b, r);
    }

    /** 像浏览器一样收下 Cookie（Max-Age=0 即删除）。 */
    static <T> HttpResponse<T> keep(Browser b, HttpResponse<T> r) {
        for (String c : r.headers().allValues("Set-Cookie")) {
            String value = c.contains("Max-Age=0;") ? null : c.substring(c.indexOf('=') + 1, c.indexOf(';'));
            if (c.startsWith("SHOP_B2B_VID=")) {
                b.vid = value;
            } else if (c.startsWith("SHOP_B2B_SID=")) {
                b.sid = value;
            }
        }
        return r;
    }

    record OpenBody(String language, String page, String listingSlug, List<String> listSlugs) {}

    record SendBody(String clientMessageId, String text) {}

    String open(Browser b) throws Exception {
        HttpResponse<String> r = post(b, CHAT, new OpenBody("en", "/products/x", "x", List.of("x")));
        assertThat(r.statusCode()).as(r.body()).isEqualTo(201);
        return body(r).get("id").asString();
    }

    HttpResponse<String> say(Browser b, String id, String text) throws Exception {
        return post(
                b, CHAT + "/" + id + "/messages", new SendBody(UUID.randomUUID().toString(), text));
    }

    SseClient stream(Browser b, String id, int after, String... headers) throws Exception {
        HttpRequest.Builder r =
                request(b, CHAT + "/" + id + "/events?after=" + after).header("Accept", "text/event-stream");
        for (int i = 0; i + 1 < headers.length; i += 2) {
            r.header(headers[i], headers[i + 1]);
        }
        SseClient c = SseClient.open(http, r.build());
        keep(b, c.response);
        streams.add(c);
        return c;
    }

    JsonNode body(HttpResponse<String> r) {
        return json.readTree(r.body());
    }

    long agent() {
        long id = accounts.createAccount(new CreateAccountCommand(
                        "chat.http." + UUID.randomUUID().toString().substring(0, 8) + "@staff.example.test",
                        "Li Lei",
                        Set.of(32L),
                        1L))
                .accountId();
        presence.setStatus(id, ChatPresenceStatus.ONLINE);
        return id;
    }

    // ---------------------------------------------------------------- 开关

    @Test
    void everythingIs404WhileTheSwitchIsOff() throws Exception {
        Browser b = new Browser();
        String id = open(b);
        SseClient live = stream(b, id, 0);
        assertThat(live.next().name()).isEqualTo("session");
        flag(false);
        for (HttpResponse<String> r : List.of(
                post(b, CHAT, new OpenBody("en", null, null, null)),
                get(b, CHAT + "/current"),
                say(b, id, "x"),
                get(b, CHAT + "/" + id + "/messages?after=0"),
                get(b, CHAT + "/" + id + "/events?after=0", "Accept", "text/event-stream"),
                post(b, CHAT + "/" + id + "/handoff", null),
                post(b, CHAT + "/" + id + "/close", null))) {
            assertThat(r.statusCode()).as(r.uri().getPath()).isEqualTo(404);
            assertThat(body(r).get("code").asString()).isEqualTo("COMMON_NOT_FOUND");
        }
        // 已建立的连接到下一次读时正常结束
        redis.convertAndSend("shop:chat:wake", id);
        assertThat(live.next("(end)")).isEqualTo(SseClient.END);
        // 开着的时候重新连上，再中途关：连接随即结束，远早于单连接时长（4 秒）
        flag(true);
        SseClient second = stream(b, id, 0);
        assertThat(second.next().name()).isEqualTo("session");
        long at = System.nanoTime();
        flag(false);
        redis.convertAndSend("shop:chat:wake", id);
        assertThat(second.next("(end)")).isEqualTo(SseClient.END);
        assertThat(Duration.ofNanos(System.nanoTime() - at)).isLessThan(Duration.ofSeconds(2));
    }

    // ---------------------------------------------------------------- 会话与 Cookie

    @Test
    void openingIssuesAnUnpredictableHttpOnlyCookieAndReusesTheOpenSession() throws Exception {
        Browser b = new Browser();
        assertThat(get(b, CHAT + "/current").statusCode()).isEqualTo(204);
        HttpResponse<String> r =
                post(b, CHAT, new OpenBody("zh", "/zh/products/x?email=a@b.com", "x", List.of("x", "y")));
        assertThat(r.statusCode()).isEqualTo(201);
        assertThat(r.headers().firstValue("Cache-Control")).contains("no-store");
        String cookie = r.headers().allValues("Set-Cookie").stream()
                .filter(c -> c.startsWith("SHOP_B2B_VID="))
                .findFirst()
                .orElseThrow();
        assertThat(cookie)
                .contains("HttpOnly")
                .contains("SameSite=Lax")
                .contains("Path=/")
                .contains("Max-Age=7776000")
                .doesNotContain("Domain");
        assertThat(b.vid).hasSize(43);
        JsonNode s = body(r);
        assertThat(s.get("id").isString()).isTrue();
        assertThat(s.get("status").asString()).isEqualTo("NEW");
        assertThat(s.get("language").asString()).isEqualTo("zh");
        assertThat(s.get("aiPending").asBoolean()).isFalse();
        assertThat(s.get("agentName").isNull()).isTrue();
        assertThat(s.get("reopenUntil").isNull()).isTrue();
        assertThat(s.get("lastSeq").asInt()).isZero();

        HttpResponse<String> again = post(b, CHAT, new OpenBody("zh", null, null, null));
        assertThat(again.statusCode()).isEqualTo(200);
        assertThat(body(again).get("id")).isEqualTo(s.get("id"));
        assertThat(body(get(b, CHAT + "/current")).get("id")).isEqualTo(s.get("id"));
        // 写接口要令牌与来源
        HttpRequest bare = HttpRequest.newBuilder(URI.create("http://localhost:" + port + CHAT))
                .header("X-Edge-Key", EDGE)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"language\":\"en\"}"))
                .build();
        assertThat(http.send(bare, HttpResponse.BodyHandlers.ofString()).statusCode())
                .isEqualTo(403);
    }

    @Test
    void messagesAreIdempotentValidatedAndPaged() throws Exception {
        Browser b = new Browser();
        String id = open(b);
        SendBody body = new SendBody("client-msg-1", "Hello 你好");
        JsonNode first = body(post(b, CHAT + "/" + id + "/messages", body));
        HttpResponse<String> replay = post(b, CHAT + "/" + id + "/messages", body);
        assertThat(replay.statusCode()).isEqualTo(201);
        assertThat(body(replay)).isEqualTo(first);
        assertThat(first.get("seq").asInt()).isEqualTo(1);
        assertThat(first.get("sender").asString()).isEqualTo("BUYER");
        assertThat(first.get("text").asString()).isEqualTo("Hello 你好");
        assertThat(first.get("systemCode").isNull()).isTrue();
        assertThat(first.get("originalText").isNull()).isTrue();
        assertThat(first.get("translations").isObject()).isTrue();
        assertThat(first.get("citations").isEmpty()).isTrue();
        assertThat(first.get("clientMessageId").asString()).isEqualTo("client-msg-1");
        assertThat(Instant.parse(first.get("createdAt").asString())).isBeforeOrEqualTo(Instant.now());

        JsonNode page = body(get(b, CHAT + "/" + id + "/messages?after=1&limit=1"));
        assertThat(page.get("items").size()).isEqualTo(1);
        assertThat(page.get("items").get(0).get("systemCode").asString()).isEqualTo("NO_AGENT");
        assertThat(page.get("session").get("status").asString()).isEqualTo("MESSAGE_ONLY");
        assertThat(page.get("session").get("showContactCard").asBoolean()).isTrue();

        HttpResponse<String> tooLong =
                post(b, CHAT + "/" + id + "/messages", new SendBody("client-msg-2", "x".repeat(4001)));
        assertThat(tooLong.statusCode()).isEqualTo(400);
        assertThat(body(tooLong).get("details").get("field").asString()).isEqualTo("text");
    }

    /** 给坐席补的中文译文没有过检查，买家接口（取消息、下行）一律不带；坐席消息自己的译文照带。 */
    @Test
    void buyersOnlyGetTranslationsOfStaffMessages() throws Exception {
        Browser b = new Browser();
        String id = open(b);
        long session = Long.parseLong(id);
        ChatTestAccess.seed(
                ctx,
                session,
                List.of(
                        new ChatTestAccess.Said(ChatSender.BUYER, "Hello"),
                        new ChatTestAccess.Said(ChatSender.AI, "Our team will confirm.")),
                false);
        long agent = agent();
        agents.takeOver(session, agent);
        agents.send(session, agent, "agent-0001", "您好", "Hello there");
        List<JsonNode> before = items(b, id);
        int buyerSeq = seq(before, "BUYER");
        int aiSeq = seq(before, "AI");
        SseClient s = stream(b, id, 0);
        ChatTestAccess.translated(ctx, session, buyerSeq, "你好（译）");
        ChatTestAccess.translated(ctx, session, aiSeq, "我们保证（译）");
        // 坐席看得到
        assertThat(queries.messages(session, 0, 50))
                .filteredOn(m -> m.seq() == aiSeq)
                .singleElement()
                .satisfies(m -> assertThat(m.translations()).containsEntry("zh", "我们保证（译）"));
        for (JsonNode m : items(b, id)) {
            if (m.get("sender").asString().equals("AGENT")) {
                assertThat(m.get("translations").get("en").asString()).isEqualTo("Hello there");
            } else {
                assertThat(m.get("translations").isEmpty()).as(m.toString()).isTrue();
            }
        }
        assertThat(get(b, CHAT + "/" + id + "/messages?after=0").body()).doesNotContain("（译）");
        for (String data = ""; !data.contains("Hello there"); ) {
            data = s.next("message").data();
            assertThat(data).doesNotContain("（译）");
        }
    }

    List<JsonNode> items(Browser b, String id) throws Exception {
        return body(get(b, CHAT + "/" + id + "/messages?after=0"))
                .get("items")
                .valueStream()
                .toList();
    }

    static int seq(List<JsonNode> items, String sender) {
        return items.stream()
                .filter(m -> m.get("sender").asString().equals(sender))
                .findFirst()
                .orElseThrow()
                .get("seq")
                .asInt();
    }

    /** 会话桶在核对归属之后：别人拿会话号刷不掉本人的额度；前导零等写法算同一个会话。 */
    @Test
    void strangersCannotUseUpTheOwnersAllowance() throws Exception {
        Browser mine = new Browser();
        String id = open(mine);
        Browser other = new Browser();
        for (int i = 0; i < 25; i++) {
            assertThat(say(other, id, "x").statusCode()).isEqualTo(404);
        }
        assertThat(say(mine, id, "x").statusCode()).isEqualTo(201);
        assertThat(say(mine, "0" + id, "x").statusCode()).isIn(201, 404);
        redis.delete(redis.keys("b2b:rl:chat-read:ip:*"));
        int limited = 0;
        for (int i = 0; i < 65; i++) {
            if (get(mine, CHAT + "/" + id + "/messages?after=1").statusCode() == 429) {
                limited++;
            }
        }
        assertThat(limited).isBetween(1, 10);
    }

    @Test
    void sendingTooFastIsLimited() throws Exception {
        Browser b = new Browser();
        String id = open(b);
        int limited = 0;
        for (int i = 0; i < 25; i++) {
            HttpResponse<String> r = say(b, id, "m" + i);
            if (r.statusCode() == 429) {
                limited++;
                assertThat(r.headers().firstValue("Retry-After")).isPresent();
            }
        }
        assertThat(limited).isPositive();
    }

    @Test
    void anotherVisitorsSessionIs404EverywhereIncludingTheStream() throws Exception {
        Browser mine = new Browser();
        String id = open(mine);
        Browser other = new Browser();
        open(other);
        Browser stranger = new Browser();
        for (Browser b : List.of(other, stranger)) {
            for (String target : List.of(id, "1", "999999999999999999", "abc", "-1")) {
                for (HttpResponse<String> r : List.of(
                        say(b, target, "x"),
                        get(b, CHAT + "/" + target + "/messages"),
                        // EventSource 的 Accept：错误仍是 JSON 404，不是 406 / 500
                        get(b, CHAT + "/" + target + "/events", "Accept", "text/event-stream"),
                        post(b, CHAT + "/" + target + "/handoff", null),
                        post(b, CHAT + "/" + target + "/close", null))) {
                    assertThat(r.statusCode()).as(r.uri() + " " + r.body()).isEqualTo(404);
                    assertThat(body(r).get("code").asString()).isEqualTo("CHAT_NOT_FOUND");
                }
            }
        }
        assertThat(body(get(mine, CHAT + "/current")).get("status").asString()).isEqualTo("NEW");
    }

    // ---------------------------------------------------------------- SSE

    @Test
    void theStreamCarriesMessagesStateAndPingsAndResumesWithoutGapsOrRepeats() throws Exception {
        long agent = agent();
        Browser b = new Browser();
        String id = open(b);
        SseClient s = stream(b, id, 0);
        assertThat(s.response.statusCode()).isEqualTo(200);
        assertThat(s.response.headers().firstValue("Content-Type").orElse("")).startsWith("text/event-stream");
        assertThat(s.response.headers().firstValue("X-Accel-Buffering")).contains("no");
        assertThat(s.response.headers().firstValue("Cache-Control")).contains("no-store");
        SseClient.Event first = s.next();
        assertThat(first.name()).isEqualTo("session");
        assertThat(json.readTree(first.data()).get("status").asString()).isEqualTo("NEW");

        say(b, id, "line one\nline two");
        SseClient.Event m1 = s.next("message");
        assertThat(m1.id()).isEqualTo("1");
        assertThat(json.readTree(m1.data()).get("text").asString()).isEqualTo("line one\nline two");
        agents.accept(Long.parseLong(id), agent);
        agents.send(Long.parseLong(id), agent, "agent-msg-1", "hi");
        List<Integer> seqs = new ArrayList<>(List.of(1));
        while (seqs.getLast() < 4) {
            SseClient.Event e = s.next("message");
            assertThat(e.id()).as("在轮询间隔（1 分钟）之内收到，说明是唤醒的").isNotNull();
            seqs.add(Integer.parseInt(e.id()));
        }
        assertThat(seqs).containsExactly(1, 2, 3, 4);
        assertThat(s.next("ping").name()).isEqualTo("ping");
        // 到时长上限正常结束
        assertThat(s.next("(end)")).isEqualTo(SseClient.END);

        // 断开期间的消息：按 after 续；EventSource 自动重连带旧 after 加 Last-Event-ID，取大的
        agents.send(Long.parseLong(id), agent, "agent-msg-2", "while away");
        SseClient resumed = stream(b, id, 2);
        assertThat(resumed.next("message").id()).isEqualTo("3");
        assertThat(resumed.next("message").id()).isEqualTo("4");
        assertThat(resumed.next("message").id()).isEqualTo("5");
        SseClient auto = stream(b, id, 0, "Last-Event-ID", "4");
        assertThat(auto.next("message").id()).isEqualTo("5");
        // 会话状态随 session 事件推送
        agents.end(Long.parseLong(id), agent);
        SseClient.Event state = auto.next("session");
        while (!"CLOSED".equals(json.readTree(state.data()).get("status").asString())) {
            state = auto.next("session");
            assertThat(state.data()).isNotNull();
        }
    }

    @Test
    void severalTabsGetTheSameMessagesAndAtMostFiveStreamsAreOpen(CapturedOutput output) throws Exception {
        Browser b = new Browser();
        String id = open(b);
        List<SseClient> tabs = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            SseClient s = stream(b, id, 0);
            assertThat(s.next().name()).isEqualTo("session");
            tabs.add(s);
        }
        HttpResponse<String> sixth = get(b, CHAT + "/" + id + "/events", "Accept", "text/event-stream");
        assertThat(sixth.statusCode()).isEqualTo(429);
        assertThat(body(sixth).get("code").asString()).isEqualTo("COMMON_RATE_LIMITED");
        say(b, id, "to all tabs");
        for (SseClient s : tabs) {
            assertThat(s.next("message").id()).isEqualTo("1");
        }
        // 断开的连接下一次心跳即释放名额
        tabs.forEach(SseClient::close);
        await().atMost(Duration.ofSeconds(10))
                .pollInterval(Duration.ofMillis(500))
                .until(() -> {
                    SseClient s = stream(b, id, 0);
                    return s.response.statusCode() == 200;
                });
        // 买家断开不是故障，不打 ERROR
        assertThat(output.getAll()).doesNotContain("unexpected error").doesNotContain("Failure in @ExceptionHandler");
    }

    @Test
    void wakeUpsTravelThroughRedisBetweenInstances() throws Exception {
        Browser b = new Browser();
        String id = open(b);
        SseClient s = stream(b, id, 0);
        assertThat(s.next().name()).isEqualTo("session");
        // 模拟别的实例写入：只改库并在频道上发会话号
        jdbc.sql("UPDATE chat_session SET status = 'CLOSED', version = version + 1 WHERE id = ?")
                .param(Long.parseLong(id))
                .update();
        await().atMost(Duration.ofSeconds(3)).until(() -> {
            redis.convertAndSend("shop:chat:wake", "not-a-number");
            redis.convertAndSend("shop:chat:wake", id);
            SseClient.Event e = s.next("session");
            return e.data() != null
                    && "CLOSED".equals(json.readTree(e.data()).get("status").asString());
        });
    }

    // ---------------------------------------------------------------- 登录与异步分发

    @Test
    void signingInReplacesTheCookieAndSigningOutLeavesNothingReadable() throws Exception {
        Browser b = new Browser();
        String id = open(b);
        String old = b.vid;
        SseClient anonymousTab = stream(b, id, 0);
        assertThat(anonymousTab.next().name()).isEqualTo("session");
        login(b, 4242001L, 3600);
        long at = System.nanoTime();
        HttpResponse<String> first = get(b, CHAT + "/" + id + "/messages");
        assertThat(first.statusCode()).isEqualTo(200);
        // 绑定前的匿名连接在下一次复核时结束（远早于单连接时长），由客户端带新凭证重连
        assertThat(anonymousTab.next("(end)")).isEqualTo(SseClient.END);
        assertThat(Duration.ofNanos(System.nanoTime() - at)).isLessThan(Duration.ofMillis(2500));
        assertThat(first.headers().allValues("Set-Cookie"))
                .anySatisfy(c -> assertThat(c).startsWith("SHOP_B2B_VID=").contains("HttpOnly"));
        assertThat(b.vid).hasSize(43).isNotEqualTo(old);
        assertThat(get(b, CHAT + "/current").headers().allValues("Set-Cookie"))
                .as("只换发一次")
                .noneMatch(c -> c.startsWith("SHOP_B2B_VID="));
        assertThat(jdbc.sql("SELECT contact_id FROM chat_session WHERE id = ?")
                        .param(Long.parseLong(id))
                        .query(Long.class)
                        .single())
                .isEqualTo(4242001L);
        Browser phone = new Browser();
        login(phone, 4242001L, 3600);
        assertThat(get(phone, CHAT + "/" + id + "/messages").statusCode()).isEqualTo(200);

        // 旧凭证匿名 404
        Browser thief = new Browser();
        thief.vid = old;
        assertThat(get(thief, CHAT + "/" + id + "/messages").statusCode()).isEqualTo(404);
        // 登出后当前会话 204，带着换发后的凭证也读不到；匿名新会话不归前一人
        post(b, "/api/b2b/v1/it-chat-probe/logout", null);
        b.sid = null;
        assertThat(get(b, CHAT + "/current").statusCode()).isEqualTo(204);
        assertThat(get(b, CHAT + "/" + id + "/messages").statusCode()).isEqualTo(404);
        String replaced = b.vid;
        String fresh = open(b);
        assertThat(b.vid).isNotEqualTo(replaced);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM chat_session WHERE id = ? AND contact_id IS NULL")
                        .param(Long.parseLong(fresh))
                        .query(Long.class)
                        .single())
                .isEqualTo(1L);
        assertThat(get(phone, CHAT + "/" + fresh + "/messages").statusCode()).isEqualTo(404);
        // 换人登录
        Browser shared = new Browser();
        shared.vid = replaced;
        login(shared, 4242002L, 3600);
        assertThat(get(shared, CHAT + "/" + id + "/messages").statusCode()).isEqualTo(404);
        assertThat(get(shared, CHAT + "/current").statusCode()).isEqualTo(204);
    }

    void login(Browser b, long contactId, long seconds) throws Exception {
        // 每个带会话的请求都核对联系人 ACTIVE
        jdbc.sql(
                        "INSERT IGNORE INTO b2b_contact (id, company_id, status, language, last_activity_at, version, created_at,"
                                + " updated_at) VALUES (?, 1, 'ACTIVE', 'en', UTC_TIMESTAMP(3), 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))")
                .param(contactId)
                .update();
        assertThat(post(b, "/api/b2b/v1/it-chat-probe/login?contactId=" + contactId + "&seconds=" + seconds, null)
                        .statusCode())
                .isEqualTo(200);
    }

    /** 连接存续期间登出或会话到期：已建立的流照常收尾（异步分发再过一次拦截器与过滤器），不报 500、不打 ERROR。 */
    @Test
    void streamsEndCleanlyWhenTheSignInEndsMeanwhile(CapturedOutput output) throws Exception {
        for (boolean logout : List.of(true, false)) {
            Browser b = new Browser();
            String id = open(b);
            login(b, 4242100L, logout ? 3600 : 2);
            SseClient chat = stream(b, id, 0);
            assertThat(chat.next().name()).isEqualTo("session");
            SseClient guarded = SseClient.open(
                    http,
                    request(b, "/api/b2b/v1/it-chat-probe/sse")
                            .header("Accept", "text/event-stream")
                            .build());
            streams.add(guarded);
            assertThat(guarded.response.statusCode()).isEqualTo(200);
            assertThat(guarded.next().name()).isEqualTo("hello");
            if (logout) {
                assertThat(post(b, "/api/b2b/v1/it-chat-probe/logout", null).statusCode())
                        .isEqualTo(200);
            }
            assertThat(guarded.next()).isEqualTo(SseClient.END);
            assertThat(chat.next("(end)")).isEqualTo(SseClient.END);
            // 失效之后新的请求按匿名处理：须登录的 401；会话已绑定联系人，匿名读不到
            assertThat(get(b, "/api/b2b/v1/it-chat-probe/sse", "Accept", "text/event-stream")
                            .statusCode())
                    .isEqualTo(401);
            assertThat(get(b, CHAT + "/" + id + "/messages").statusCode()).isEqualTo(404);
        }
        assertThat(output.getAll()).doesNotContain("unexpected error").doesNotContain("Failure in @ExceptionHandler");
        assertThat(output.getAll().lines().filter(l -> l.contains("\"ERROR\"") || l.contains(" ERROR ")))
                .isEmpty();
    }

    /** 只接受 JSON 的客户端要不到事件流：406，错误体仍是 JSON。 */
    /** 后台更正邮箱：联系人即使又是 ACTIVE，之前登录的连接在下一次复核（线上每 30 秒）也结束，之后按匿名。 */
    @Test
    void streamsOfSessionsFromBeforeAnEmailCorrectionEnd() throws Exception {
        Browser b = new Browser();
        String id = open(b);
        login(b, 4242300L, 3600);
        SseClient chat = stream(b, id, 0);
        assertThat(chat.next().name()).isEqualTo("session");
        // 状态不变，只有会话代次变了
        jdbc.sql("UPDATE b2b_contact SET session_epoch = session_epoch + 1 WHERE id = ?")
                .param(4242300L)
                .update();
        assertThat(chat.next("(end)")).isEqualTo(SseClient.END);
        assertThat(get(b, CHAT + "/" + id + "/messages").statusCode()).isEqualTo(404);
        assertThat(get(b, CHAT + "/" + id + "/events", "Accept", "text/event-stream")
                        .statusCode())
                .isEqualTo(404);
    }

    /** 按来源计 AI 轮数只认边缘转来的 IP；没有就不计（直连 IP 很多买家共用），打限频告警。 */
    @Test
    void onlyATrustedClientAddressIsCounted(CapturedOutput output) throws Exception {
        jdbc.sql("UPDATE feature_flag SET enabled = 1 WHERE flag_key = 'chat.ai'")
                .update();
        flags.invalidate();
        try {
            Browser none = new Browser();
            String anonymous = open(none);
            for (int i = 0; i < 3; i++) {
                assertThat(say(none, anonymous, "hello").statusCode()).isEqualTo(201);
            }
            assertThat(redis.hasKey("shop:chat:ai-ip:session:" + anonymous)).isFalse();
            // 整个实例 10 分钟一条；前面的用例可能已打过
            assertThat(output.getAll().lines().filter(l -> l.contains("CHAT_AI_SOURCE_UNKNOWN")))
                    .hasSizeLessThanOrEqualTo(1);
            Browser known = new Browser();
            String id = open(known);
            HttpRequest send = request(known, CHAT + "/" + id + "/messages")
                    .header("Content-Type", "application/json")
                    .header("X-Edge-Client-IP", "203.0.113.50")
                    .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(
                            new SendBody(UUID.randomUUID().toString(), "hello"))))
                    .build();
            assertThat(http.send(send, HttpResponse.BodyHandlers.ofString()).statusCode())
                    .isEqualTo(201);
            assertThat(redis.opsForValue().get("shop:chat:ai-ip:session:" + id)).hasSize(64);
        } finally {
            jdbc.sql("UPDATE feature_flag SET enabled = 0 WHERE flag_key = 'chat.ai'")
                    .update();
            flags.invalidate();
        }
    }

    @Test
    void askingForJsonFromTheStreamIs406() throws Exception {
        Browser b = new Browser();
        String id = open(b);
        HttpResponse<String> r = get(b, CHAT + "/" + id + "/events", "Accept", "application/json");
        assertThat(r.statusCode()).isEqualTo(406);
        assertThat(r.headers().firstValue("Content-Type").orElse("")).startsWith("application/json");
        assertThat(body(r).get("code").asString()).isEqualTo("COMMON_INVALID_ARGUMENT");
    }

    @Test
    void aStreamNeedsTheEdgeKeyToo() throws Exception {
        Browser b = new Browser();
        String id = open(b);
        HttpRequest noKey = HttpRequest.newBuilder(URI.create("http://localhost:" + port + CHAT + "/" + id + "/events"))
                .header("Cookie", b.cookies())
                .header("Accept", "text/event-stream")
                .build();
        assertThat(http.send(noKey, HttpResponse.BodyHandlers.ofString()).statusCode())
                .isEqualTo(404);
    }

    // ---------------------------------------------------------------- 配置

    @Test
    void configReportsRealAgentsAndHours() throws Exception {
        Browser b = new Browser();
        JsonNode off = body(get(b, "/api/b2b/v1/config"));
        assertThat(off.get("chatEnabled").asBoolean()).isTrue();
        assertThat(off.get("humanOnline").asBoolean()).isFalse();
        assertThat(off.get("businessHours").isNull()).isTrue();
        agent();
        assertThat(body(get(b, "/api/b2b/v1/config")).get("humanOnline").asBoolean())
                .isTrue();
    }
}
