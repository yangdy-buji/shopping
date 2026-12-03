package com.yuanyuan.web.buyer.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

/** 模拟微信服务端（变更 cn-#28）：换码、errcode 映射、text/plain 正文、手机号只收 86、凭据失效刷新重试一次、凭据缓存。 */
class WechatClientTest {

    HttpServer server;
    WechatClient client;
    final List<String> requests = new ArrayList<>();
    final ConcurrentLinkedQueue<String> phoneReplies = new ConcurrentLinkedQueue<>();
    final AtomicInteger tokenCalls = new AtomicInteger();
    volatile String sessionReply;

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/sns/jscode2session", ex -> respond(ex, "text/plain", sessionReply));
        server.createContext("/sns/oauth2/access_token", ex -> respond(ex, "application/json", sessionReply));
        server.createContext("/cgi-bin/stable_token", ex -> {
            int n = tokenCalls.incrementAndGet();
            respond(ex, "application/json", "{\"access_token\":\"AT" + n + "\",\"expires_in\":7200}");
        });
        server.createContext("/wxa/business/getuserphonenumber", ex -> {
            String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            requests.add(ex.getRequestURI().getRawQuery() + " " + body);
            respond(ex, "application/json", phoneReplies.poll());
        });
        server.start();
        client = new WechatClient(
                RestClient.create(),
                JsonMapper.builder().build(),
                "http://127.0.0.1:" + server.getAddress().getPort() + "/",
                Clock.systemUTC());
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    static void respond(HttpExchange ex, String type, String body) throws IOException {
        byte[] b = (body == null ? "" : body).getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", type);
        ex.sendResponseHeaders(200, b.length);
        ex.getResponseBody().write(b);
        ex.close();
    }

    @Test
    void code2SessionReadsTheTextPlainBody() {
        sessionReply = "{\"openid\":\"oX\",\"session_key\":\"SK\",\"unionid\":\"uY\"}";
        WechatClient.Identity id = client.code2Session("wxA", "sec", "c+1");
        assertThat(id.openid()).isEqualTo("oX");
        assertThat(id.unionid()).isEqualTo("uY");
        assertThat(id.toString()).doesNotContain("oX").doesNotContain("uY");
    }

    @Test
    void missingUnionidIsNull() {
        sessionReply = "{\"openid\":\"oX\",\"access_token\":\"T\"}";
        assertThat(client.oauth("wxA", "sec", "c").unionid()).isNull();
    }

    @Test
    void errcodeBecomesAWechatException() {
        sessionReply = "{\"errcode\":40029,\"errmsg\":\"invalid code\"}";
        assertThatThrownBy(() -> client.code2Session("wxA", "sec", "bad"))
                .isInstanceOfSatisfying(
                        WechatClient.WechatException.class,
                        e -> assertThat(e.errcode()).isEqualTo(40029));
    }

    @Test
    void unparsableBodyIsMinusTwo() {
        sessionReply = "<html>";
        assertThatThrownBy(() -> client.code2Session("wxA", "sec", "c"))
                .isInstanceOfSatisfying(
                        WechatClient.WechatException.class,
                        e -> assertThat(e.errcode()).isEqualTo(-2));
    }

    @Test
    void phoneNumberReturnsTheMainlandNumberAndCachesTheToken() {
        phoneReplies.add("{\"errcode\":0,\"phone_info\":{\"purePhoneNumber\":\"13800138000\",\"countryCode\":\"86\"}}");
        phoneReplies.add("{\"errcode\":0,\"phone_info\":{\"purePhoneNumber\":\"13800138001\",\"countryCode\":\"86\"}}");
        assertThat(client.phoneNumber("wxA", "sec", "pc1")).isEqualTo("13800138000");
        assertThat(client.phoneNumber("wxA", "sec", "pc2")).isEqualTo("13800138001");
        assertThat(tokenCalls).hasValue(1);
        assertThat(requests.get(0)).startsWith("access_token=AT1 ").contains("\"code\":\"pc1\"");
    }

    @Test
    void nonMainlandNumberIsNull() {
        phoneReplies.add("{\"errcode\":0,\"phone_info\":{\"purePhoneNumber\":\"91234567\",\"countryCode\":\"852\"}}");
        assertThat(client.phoneNumber("wxA", "sec", "pc")).isNull();
    }

    @Test
    void expiredTokenIsRefreshedOnce() {
        phoneReplies.add("{\"errcode\":40001,\"errmsg\":\"invalid credential\"}");
        phoneReplies.add("{\"errcode\":0,\"phone_info\":{\"purePhoneNumber\":\"13800138000\",\"countryCode\":\"86\"}}");
        assertThat(client.phoneNumber("wxA", "sec", "pc")).isEqualTo("13800138000");
        assertThat(tokenCalls).hasValue(2);
        assertThat(requests.get(1)).startsWith("access_token=AT2 ");
    }

    @Test
    void secondExpiredTokenFails() {
        phoneReplies.add("{\"errcode\":40001}");
        phoneReplies.add("{\"errcode\":42001}");
        assertThatThrownBy(() -> client.phoneNumber("wxA", "sec", "pc"))
                .isInstanceOfSatisfying(
                        WechatClient.WechatException.class,
                        e -> assertThat(e.errcode()).isEqualTo(42001));
    }
}
