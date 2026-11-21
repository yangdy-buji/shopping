package com.yuanyuan.web.buyer.site;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import com.yuanyuan.events.search.CmsPagePublished;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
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
        return new CmsPagePublished("e1", "refund-timing", occurred, "refund-timing", 2, false, effective, null);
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

    /**
     * 模拟 buyer-web（Next.js）：请求带 Upgrade 头（JDK HttpClient 默认 HTTP_2 对明文 http 发 h2c 升级）就直接断连，
     * 否则回 204。com.sun HttpServer 会静默忽略 Upgrade 头，所以原有用例发现不了（验证修复 iteration-5 #590）。
     */
    static final class RejectsH2cUpgrade implements AutoCloseable {
        final ServerSocket socket;
        final List<String> heads = new CopyOnWriteArrayList<>();
        private final Thread loop;

        RejectsH2cUpgrade() throws IOException {
            socket = new ServerSocket(0, 10, java.net.InetAddress.getLoopbackAddress());
            loop = Thread.ofVirtual().start(() -> {
                while (!socket.isClosed()) {
                    try (Socket c = socket.accept()) {
                        String head = readHead(c.getInputStream());
                        heads.add(head);
                        if (head.toLowerCase(Locale.ROOT).contains("\r\nupgrade:")) {
                            continue; // 断连，不回任何字节（同 Next.js）
                        }
                        drainBody(c.getInputStream(), head);
                        OutputStream out = c.getOutputStream();
                        out.write("HTTP/1.1 204 No Content\r\nConnection: close\r\n\r\n"
                                .getBytes(StandardCharsets.US_ASCII));
                        out.flush();
                    } catch (IOException ignored) {
                        // 关闭或客户端断开
                    }
                }
            });
        }

        String url() {
            return "http://127.0.0.1:" + socket.getLocalPort();
        }

        private static String readHead(InputStream in) throws IOException {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            int matched = 0;
            byte[] end = {'\r', '\n', '\r', '\n'};
            int c;
            while (matched < 4 && (c = in.read()) != -1) {
                b.write(c);
                matched = c == end[matched] ? matched + 1 : (c == '\r' ? 1 : 0);
            }
            return b.toString(StandardCharsets.US_ASCII);
        }

        private static void drainBody(InputStream in, String head) throws IOException {
            // 读完请求体再回写，避免带未读数据关闭连接触发 RST
            String lower = head.toLowerCase(Locale.ROOT);
            for (String line : lower.split("\r\n")) {
                if (line.startsWith("content-length:")) {
                    in.readNBytes(Integer.parseInt(line.substring(15).trim()));
                    return;
                }
            }
            if (lower.contains("\r\ntransfer-encoding: chunked")) {
                // 读到结束块 0\r\n\r\n
                int matched = 0;
                byte[] end = {'0', '\r', '\n', '\r', '\n'};
                int c;
                while (matched < end.length && (c = in.read()) != -1) {
                    matched = c == end[matched] ? matched + 1 : (c == '0' ? 1 : 0);
                }
            }
        }

        @Override
        public void close() throws Exception {
            socket.close();
            loop.join(2000);
        }
    }

    @Test
    void stubReproducesNextJsDroppingH2cUpgradeFromDefaultJdkClient() throws Exception {
        // 反向对照：默认 HttpClient（HTTP_2）对明文地址发 h2c 升级，被桩断连
        try (RejectsH2cUpgrade next = new RejectsH2cUpgrade()) {
            HttpClient defaults = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(3))
                    .build();
            HttpRequest req = HttpRequest.newBuilder(URI.create(next.url() + "/api/internal/revalidate"))
                    .timeout(Duration.ofSeconds(3))
                    .POST(HttpRequest.BodyPublishers.ofString("{}"))
                    .build();
            assertThatThrownBy(() -> defaults.send(req, HttpResponse.BodyHandlers.discarding()))
                    .isInstanceOf(IOException.class);
            assertThat(next.heads.getFirst().toLowerCase(Locale.ROOT)).contains("upgrade: h2c");
        }
    }

    @Test
    void revalidateSucceedsAgainstServerThatDropsH2cUpgrade() throws Exception {
        try (RejectsH2cUpgrade next = new RejectsH2cUpgrade()) {
            SimpleMeterRegistry registry = new SimpleMeterRegistry();
            BuyerCacheRevalidator r = new BuyerCacheRevalidator(
                    next.url(),
                    "s3cret",
                    new StaticListableBeanFactory(Map.of("meters", registry)).getBeanProvider(MeterRegistry.class));
            Instant now = Instant.parse("2026-11-10T00:00:00Z");
            r.on(event(now, now));
            assertThat(next.heads).hasSize(1);
            String head = next.heads.getFirst();
            assertThat(head).startsWith("POST /api/internal/revalidate HTTP/1.1");
            assertThat(head.toLowerCase(Locale.ROOT)).doesNotContain("upgrade").doesNotContain("http2-settings");
            assertThat(registry.counter("shop.buyer.revalidate", "outcome", "ok")
                            .count())
                    .isEqualTo(1.0);
            assertThat(registry.find("shop.buyer.revalidate")
                            .tag("outcome", "failed")
                            .counter())
                    .isNull();
        }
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
