package com.yuanyuan.web.admin.growth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.yuanyuan.common.BizException;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** 小程序码（cn-#167）：请求内容、微信以 200 返回 errcode、取不到凭据、没配置。 */
class MiniProgramCodeClientTest {

    HttpServer server;
    volatile String tokenReply = "{\"access_token\":\"A+T\",\"expires_in\":7200}";
    volatile byte[] codeReply = {(byte) 0xFF, (byte) 0xD8, 1};
    volatile String codeRequest;

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/cgi-bin/stable_token", ex -> reply(ex, tokenReply.getBytes(StandardCharsets.UTF_8)));
        server.createContext("/wxa/getwxacodeunlimit", ex -> {
            codeRequest = ex.getRequestURI().getRawQuery() + " "
                    + new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            reply(ex, codeReply);
        });
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    static void reply(HttpExchange ex, byte[] body) throws IOException {
        ex.sendResponseHeaders(200, body.length);
        ex.getResponseBody().write(body);
        ex.close();
    }

    MiniProgramCodeClient client(String appId) {
        return new MiniProgramCodeClient(
                JsonMapper.builder().build(),
                "http://127.0.0.1:" + server.getAddress().getPort() + "/",
                appId,
                "secret");
    }

    @Test
    void returnsTheImage() {
        assertThat(client("wxA").unlimited("abc", "pages/x/index", "trial")).isEqualTo(codeReply);
        assertThat(codeRequest)
                .startsWith("access_token=A%2BT ")
                .contains("\"scene\":\"abc\"")
                .contains("\"page\":\"pages/x/index\"")
                .contains("\"env_version\":\"trial\"")
                .contains("\"check_path\":false");
    }

    @Test
    void failuresBecomeUnavailable() {
        codeReply = "{\"errcode\":41030,\"errmsg\":\"invalid page\"}".getBytes(StandardCharsets.UTF_8);
        unavailable(client("wxA"));
        codeReply = new byte[0];
        unavailable(client("wxA"));
        tokenReply = "{\"errcode\":40164}";
        unavailable(client("wxA"));
        unavailable(client(""));
        server.stop(0);
        unavailable(client("wxA"));
    }

    static void unavailable(MiniProgramCodeClient c) {
        assertThatThrownBy(() -> c.unlimited("abc", "p", "release"))
                .isInstanceOfSatisfying(
                        BizException.class, e -> assertThat(e.code()).isEqualTo("GRW_GROUP_SALE_QR_UNAVAILABLE"));
    }
}
