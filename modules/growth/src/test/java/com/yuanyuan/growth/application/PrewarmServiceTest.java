package com.yuanyuan.growth.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import com.yuanyuan.common.net.PrivateAddresses;
import java.net.InetSocketAddress;
import java.time.Clock;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Predicate;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 发布预热只访问外部地址、逐跳检查跳转目标（全局 review 2026-12-13 M6，iteration-5 #1004）。 */
class PrewarmServiceTest {

    private HttpServer server;
    private final List<String> hits = new CopyOnWriteArrayList<>();
    private String base;

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        int port = server.getAddress().getPort();
        base = "http://127.0.0.1:" + port;
        server.createContext("/", ex -> {
            String path = ex.getRequestURI().getPath();
            hits.add(path);
            switch (path) {
                case "/short" -> {
                    ex.getResponseHeaders().add("Location", "/product");
                    ex.sendResponseHeaders(302, -1);
                }
                case "/to-localhost" -> {
                    ex.getResponseHeaders().add("Location", "http://localhost:" + port + "/product");
                    ex.sendResponseHeaders(301, -1);
                }
                case "/loop" -> {
                    ex.getResponseHeaders().add("Location", "/loop");
                    ex.sendResponseHeaders(302, -1);
                }
                default -> ex.sendResponseHeaders(200, -1);
            }
            ex.close();
        });
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private PrewarmService service(Predicate<String> blocked) {
        return new PrewarmService(null, null, null, Clock.systemUTC(), blocked);
    }

    @Test
    void privateHostsAreNotRequestedByDefault() throws Exception {
        assertThat(service(PrivateAddresses::resolvesToPrivate).warm(base + "/product"))
                .isFalse();
        assertThat(hits).isEmpty();
    }

    @Test
    void redirectsAreFollowedHopByHop() throws Exception {
        assertThat(service(host -> false).warm(base + "/short")).isTrue();
        assertThat(hits).containsExactly("/short", "/product");
    }

    @Test
    void aRedirectToABlockedHostStopsBeforeTheRequest() throws Exception {
        assertThat(service("localhost"::equals).warm(base + "/to-localhost")).isFalse();
        assertThat(hits).containsExactly("/to-localhost");
    }

    @Test
    void redirectLoopsStopAfterTheHopLimit() throws Exception {
        assertThat(service(host -> false).warm(base + "/loop")).isFalse();
        assertThat(hits).hasSize(PrewarmService.MAX_REDIRECTS + 1);
    }

    @Test
    void nonHttpSchemesAreIgnored() throws Exception {
        assertThat(service(host -> false).warm("file:///etc/passwd")).isFalse();
        assertThat(hits).isEmpty();
    }
}
