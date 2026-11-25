package com.yuanyuan.app.b2b;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.SharedContainers;
import com.yuanyuan.SharedMySql;
import com.yuanyuan.config.application.DbFeatureFlags;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 步 3 T11（Review Focus 4）：Redis 在会话进行中停掉，匿名买家照样能发、能经 SSE 收到、断线能续，不丢不重。用自己的 Redis 容器。 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.flyway.enabled=true",
            "management.server.port=0",
            "shop.b2b.edge-keys=" + B2bChatRedisDownIntegrationTest.EDGE,
            "shop.b2b.allowed-origins=" + B2bChatRedisDownIntegrationTest.SITE,
            "shop.chat.stream.poll=PT1S"
        })
@ActiveProfiles({"web", "test"})
@DirtiesContext
class B2bChatRedisDownIntegrationTest {

    static final String EDGE = "edge-down-edge-down-edge-down-edge-down";
    static final String SITE = "https://site.example.test";
    static final String CHAT = "/api/b2b/v1/chat/sessions";

    @SuppressWarnings("resource")
    static final GenericContainer<?> REDIS =
            new GenericContainer<>(DockerImageName.parse(SharedContainers.REDIS_IMAGE)).withExposedPorts(6379);

    @DynamicPropertySource
    static void redis(DynamicPropertyRegistry r) {
        REDIS.start();
        r.add("spring.data.redis.host", REDIS::getHost);
        r.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Infra {
        @Bean
        @ServiceConnection
        MySQLContainer mysql() {
            return SharedMySql.database();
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

    final HttpClient http = HttpClient.newHttpClient();
    String vid;

    HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("X-Edge-Key", EDGE)
                .header("Origin", SITE)
                .header("X-XSRF-TOKEN", "t")
                .header("Content-Type", "application/json")
                .header("Cookie", "XSRF-TOKEN=t" + (vid == null ? "" : "; SHOP_B2B_VID=" + vid));
    }

    HttpResponse<String> post(String path, String body) throws Exception {
        return http.send(
                request(path).POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    void say(String id, int n) throws Exception {
        HttpResponse<String> r = post(
                CHAT + "/" + id + "/messages",
                "{\"clientMessageId\":\"client-msg-" + n + "\",\"text\":\"m" + n + "\"}");
        assertThat(r.statusCode()).as(r.body()).isEqualTo(201);
    }

    SseClient stream(String id, int after) throws Exception {
        return SseClient.open(
                http,
                request(CHAT + "/" + id + "/events?after=" + after)
                        .header("Accept", "text/event-stream")
                        .build());
    }

    @Test
    void buyersKeepReceivingWhileRedisIsDown() throws Exception {
        jdbc.sql("UPDATE feature_flag SET enabled = 1 WHERE flag_key = 'chat.enabled'")
                .update();
        flags.invalidate();
        HttpResponse<String> opened = post(CHAT, "{\"language\":\"en\",\"page\":\"/\"}");
        assertThat(opened.statusCode()).as(opened.body()).isEqualTo(201);
        String cookie = opened.headers().allValues("Set-Cookie").stream()
                .filter(c -> c.startsWith("SHOP_B2B_VID="))
                .findFirst()
                .orElseThrow();
        vid = cookie.substring(cookie.indexOf('=') + 1, cookie.indexOf(';'));
        String id = json.readTree(opened.body()).get("id").asString();

        try (SseClient s = stream(id, 0)) {
            say(id, 1);
            assertThat(s.next("message").id()).isEqualTo("1");
            REDIS.stop();
            say(id, 2);
            int last = 1;
            // 1 为买家消息，2、3 为系统消息（首条留言），4 为停掉 Redis 之后发的
            while (last < 4) {
                SseClient.Event e = s.next("message");
                assertThat(Integer.parseInt(e.id())).isEqualTo(last + 1);
                last++;
            }
            // 别的实例写入（没有本机唤醒，Redis 也不在）：靠轮询补齐
            jdbc.sql("INSERT INTO chat_message (id, session_id, seq, sender, system_code, language, created_at)"
                            + " VALUES (?, ?, 5, 'SYSTEM', 'WAITING', 'en', UTC_TIMESTAMP(3))")
                    .params(System.nanoTime(), Long.parseLong(id))
                    .update();
            jdbc.sql("UPDATE chat_session SET last_seq = 5, version = version + 1 WHERE id = ?")
                    .param(Long.parseLong(id))
                    .update();
            SseClient.Event e = s.next("message");
            assertThat(e.id()).isEqualTo("5");
        }
        // 断线后重连仍能续；轮询接口也可用
        try (SseClient s = stream(id, 3)) {
            assertThat(s.next("message").id()).isEqualTo("4");
            assertThat(s.next("message").id()).isEqualTo("5");
        }
        HttpResponse<String> polled =
                http.send(request(CHAT + "/" + id + "/messages?after=4").build(), HttpResponse.BodyHandlers.ofString());
        assertThat(polled.statusCode()).isEqualTo(200);
        JsonNode items = json.readTree(polled.body()).get("items");
        assertThat(items.size()).isEqualTo(1);
        assertThat(items.get(0).get("seq").asInt()).isEqualTo(5);
    }
}
