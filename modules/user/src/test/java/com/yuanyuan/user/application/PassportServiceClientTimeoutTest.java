package com.yuanyuan.user.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.yuanyuan.user.api.PassportApi.ImportRequest;
import com.yuanyuan.user.api.PassportApi.PassportCallException;
import com.yuanyuan.user.api.PassportProperties;
import com.yuanyuan.user.api.StaffAuthProperties;
import com.yuanyuan.user.api.StaffAuthProperties.StaffMode;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/**
 * 迁移导入用单独的长读取超时（2026-11-27 staging：72 行映射文件时 Passport 处理超过 5 秒，导入报 unavailable）；
 * 其余调用仍是短超时。用慢响应的本地服务器验证两者。
 */
class PassportServiceClientTimeoutTest {

    private static final long SLOW_MILLIS = 800;

    private HttpServer server;
    private PassportServiceClient client;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/oauth2/token", ex -> reply(ex, 0, "{\"access_token\":\"t\",\"expires_in\":300}"));
        server.createContext("/api/service/apps/shopping/import", ex -> reply(ex, SLOW_MILLIS, "{\"wouldCreate\":[]}"));
        server.createContext("/api/service/apps/shopping/members/", ex -> reply(ex, SLOW_MILLIS, "{}"));
        server.start();
        String issuer = "http://127.0.0.1:" + server.getAddress().getPort();
        client = new PassportServiceClient(
                new PassportProperties(issuer, "shopping-admin", "s", null, null, null, false, "shopping"),
                new StaffAuthProperties(StaffMode.LOCAL, new StaffAuthProperties.BreakGlass()),
                JsonMapper.builder().build(),
                Clock.systemUTC(),
                Duration.ofMillis(200),
                Duration.ofSeconds(5));
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    void importUsesTheLongReadTimeoutWhileOtherCallsStayShort() {
        assertThat(client.importStaff(new ImportRequest(List.of(), Map.of(), List.of(), List.of()), true)
                        .wouldCreate())
                .isEmpty();
        assertThatThrownBy(() -> client.member("s-1"))
                .isInstanceOf(PassportCallException.class)
                .satisfies(e -> assertThat(((PassportCallException) e).status()).isZero());
    }

    @Test
    void productionTimeoutsKeepImportLongerThanRegularCalls() {
        assertThat(PassportServiceClient.TIMEOUT).isEqualTo(Duration.ofSeconds(5));
        assertThat(PassportServiceClient.IMPORT_TIMEOUT).isGreaterThanOrEqualTo(Duration.ofMinutes(1));
    }

    private static void reply(HttpExchange ex, long delayMillis, String body) throws IOException {
        try {
            Thread.sleep(delayMillis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/json");
        try {
            ex.sendResponseHeaders(200, b.length);
            ex.getResponseBody().write(b);
        } catch (IOException ignored) {
            // 客户端已因超时断开
        } finally {
            ex.close();
        }
    }
}
