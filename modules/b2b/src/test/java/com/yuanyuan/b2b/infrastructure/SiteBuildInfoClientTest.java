package com.yuanyuan.b2b.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class SiteBuildInfoClientTest {

    HttpServer server;
    volatile int status = 200;
    volatile String body = "{\"catalogVersion\":\"20261124T153000Z-ab12cd34\",\"commit\":\"x\",\"builtAt\":\"y\"}";
    volatile long delayMs;
    volatile long stallBodyMs;
    final List<String> queries = new CopyOnWriteArrayList<>();
    String base;

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/build-info.json", ex -> {
            queries.add(String.valueOf(ex.getRequestURI().getQuery()));
            try {
                Thread.sleep(delayMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            byte[] b = body.getBytes();
            ex.sendResponseHeaders(status, b.length);
            ex.getResponseBody().write(b, 0, b.length / 2);
            ex.getResponseBody().flush();
            try {
                Thread.sleep(stallBodyMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            ex.getResponseBody().write(b, b.length / 2, b.length - b.length / 2);
            ex.close();
        });
        server.start();
        base = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private SiteBuildInfoClient client(String url) {
        return new SiteBuildInfoClient(url, Duration.ofMillis(800));
    }

    @Test
    void readsCatalogVersionWithCacheBusting() throws Exception {
        SiteBuildInfoClient c = client(base + "/");
        assertThat(c.configured()).isTrue();
        assertThat(c.catalogVersion()).hasValue("20261124T153000Z-ab12cd34");
        Thread.sleep(5);
        c.catalogVersion();
        assertThat(queries).hasSize(2).doesNotHaveDuplicates().allMatch(q -> q.startsWith("t="));
    }

    @Test
    void stalledBodyTimesOut() {
        stallBodyMs = 4000;
        long start = System.nanoTime();
        assertThat(client(base).catalogVersion()).isEmpty();
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(3));
    }

    @Test
    void anythingElseIsUnknown() {
        status = 404;
        assertThat(client(base).catalogVersion()).isEmpty();
        status = 200;
        for (String b : List.of(
                "", "<html>", "[]", "{\"catalogVersion\":7}", "{\"catalogVersion\":\"" + "x".repeat(70_000) + "\"}")) {
            body = b;
            assertThat(client(base).catalogVersion()).isEmpty();
        }
        delayMs = 2000;
        assertThat(client(base).catalogVersion()).isEmpty();
        assertThat(client("http://127.0.0.1:1").catalogVersion()).isEmpty();
        for (String bad : new String[] {null, "", "not a url", "ftp://x"}) {
            assertThat(client(bad).configured()).isFalse();
            assertThat(client(bad).catalogVersion()).isEmpty();
        }
    }
}
