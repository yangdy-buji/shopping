package com.yuanyuan.web.buyer.site;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import com.yuanyuan.events.search.CmsPagePublished;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;

class BuyerCacheRevalidatorTest {

    private HttpServer server;
    private final List<String> bodies = new CopyOnWriteArrayList<>();
    private final List<String> secrets = new CopyOnWriteArrayList<>();
    private int status = 200;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/internal/revalidate", ex -> {
            bodies.add(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            secrets.add(ex.getRequestHeaders().getFirst(BuyerCacheRevalidator.SECRET_HEADER));
            ex.sendResponseHeaders(status, -1);
            ex.close();
        });
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private BuyerCacheRevalidator revalidator(String url, String secret) {
        return new BuyerCacheRevalidator(
                url,
                secret,
                new StaticListableBeanFactory().getBeanProvider(io.micrometer.core.instrument.MeterRegistry.class));
    }

    private String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private static CmsPagePublished event(Instant occurred, Instant effective) {
        return new CmsPagePublished("e1", "refund-timing", occurred, "refund-timing", 2, false, effective);
    }

    @Test
    void postsTagsWithSecret() {
        Instant now = Instant.parse("2026-11-05T00:00:00Z");
        revalidator(url() + "/", "s3cret").on(event(now, now));
        assertThat(secrets).containsExactly("s3cret");
        assertThat(bodies.getFirst())
                .contains("cms:help")
                .contains("cms:help:refund-timing")
                .contains("cms:policy:refund-timing");
    }

    @Test
    void scheduledVersionWaitsUntilEffective() {
        Instant now = Instant.parse("2026-11-05T00:00:00Z");
        revalidator(url(), "s3cret").on(event(now, now.plusSeconds(3600)));
        assertThat(bodies).isEmpty();
    }

    @Test
    void notConfiguredDoesNothing() {
        Instant now = Instant.now();
        revalidator("", "s3cret").on(event(now, now));
        revalidator(url(), "").on(event(now, now));
        assertThat(bodies).isEmpty();
    }

    @Test
    void failureIsSwallowedBecauseTtlIsTheBackstop() {
        status = 500;
        Instant now = Instant.now();
        revalidator(url(), "s3cret").on(event(now, now));
        assertThat(bodies).hasSize(1);
        // 连不上也不抛
        revalidator("http://127.0.0.1:1", "s3cret").on(event(now, now));
    }
}
