package com.yuanyuan.spi.cutover;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;

/**
 * 录制反向代理（平台 SPI 计划 M5 的线格式对比与切换测试）：放在 stripe-mock / paypal-mock 前面，响应来自真实模拟服务，请求逐个记下
 * （方法、路径加查询串、请求头、请求体、应答状态）。{@link #fault} 非空时可以对某些请求直接应答（模拟渠道故障），不转发。
 */
final class RecordingProxy implements AutoCloseable {

    record Hit(String method, String path, Map<String, String> headers, String body, int status) {

        String header(String name) {
            return headers.get(name.toLowerCase(Locale.ROOT));
        }

        String pathOnly() {
            int q = path.indexOf('?');
            return q < 0 ? path : path.substring(0, q);
        }
    }

    private static final Set<String> HOP = Set.of(
            "host",
            "content-length",
            "connection",
            "transfer-encoding",
            "expect",
            "upgrade",
            "http2-settings",
            "keep-alive");

    private final HttpServer server;
    private final HttpClient client =
            HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
    private final List<Hit> hits = new CopyOnWriteArrayList<>();
    volatile String target;
    volatile Function<Hit, Integer> fault;

    RecordingProxy() {
        try {
            server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        server.createContext("/", ex -> {
            Map<String, String> headers = new LinkedHashMap<>();
            ex.getRequestHeaders()
                    .forEach((k, v) -> headers.put(k.toLowerCase(Locale.ROOT), v.isEmpty() ? "" : v.getFirst()));
            byte[] body = ex.getRequestBody().readAllBytes();
            String q = ex.getRequestURI().getRawQuery();
            String path = ex.getRequestURI().getRawPath() + (q == null ? "" : "?" + q);
            Hit probe = new Hit(ex.getRequestMethod(), path, headers, new String(body, StandardCharsets.UTF_8), 0);
            Function<Hit, Integer> f = fault;
            Integer injected = f == null ? null : f.apply(probe);
            int status;
            byte[] out;
            Map<String, List<String>> resHeaders = Map.of();
            if (injected != null) {
                status = injected;
                out = "{\"error\":{\"type\":\"api_error\",\"message\":\"injected\"}}".getBytes(StandardCharsets.UTF_8);
            } else {
                HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(target + path));
                headers.forEach((k, v) -> {
                    if (!HOP.contains(k)) {
                        b.header(k, v);
                    }
                });
                b.method(ex.getRequestMethod(), HttpRequest.BodyPublishers.ofByteArray(body));
                try {
                    HttpResponse<byte[]> res = client.send(b.build(), HttpResponse.BodyHandlers.ofByteArray());
                    status = res.statusCode();
                    out = res.body();
                    resHeaders = res.headers().map();
                } catch (IOException | InterruptedException e) {
                    status = 502;
                    out = new byte[0];
                }
            }
            hits.add(new Hit(probe.method(), probe.path(), probe.headers(), probe.body(), status));
            resHeaders.forEach((k, v) -> {
                if (!HOP.contains(k.toLowerCase(Locale.ROOT))) {
                    v.forEach(val -> ex.getResponseHeaders().add(k, val));
                }
            });
            if (injected != null) {
                ex.getResponseHeaders().add("Content-Type", "application/json");
            }
            ex.sendResponseHeaders(status, out.length == 0 ? -1 : out.length);
            if (out.length > 0) {
                ex.getResponseBody().write(out);
            }
            ex.close();
        });
        server.start();
    }

    String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    List<Hit> hits() {
        return List.copyOf(hits);
    }

    void clear() {
        hits.clear();
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
