package com.yuanyuan;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 进程内的 PostHog 本地桩（平台 SPI 计划 K2；与 deploy/docker/posthog-mock 同形）：{@code POST /batch/} 记下每批事件，
 * {@code POST /api/projects/{id}/query/}（FunnelsQuery）按收到的事件算每步的不同 distinct_id 数（不按顺序、不并 $identify，测试只看接通）。
 * 不调用真实接口，不需要 key。
 */
final class PosthogApiStub implements AutoCloseable {

    enum Mode {
        OK,
        /** 503。 */
        DOWN
    }

    record Request(String path, Map<String, String> headers, String body) {}

    static final JsonMapper JSON = JsonMapper.builder().build();

    private final HttpServer server;
    private final ExecutorService executor = Executors.newCachedThreadPool();
    private final List<Request> requests = new CopyOnWriteArrayList<>();
    private final List<JsonNode> events = new CopyOnWriteArrayList<>();
    private volatile Mode mode = Mode.OK;

    PosthogApiStub() {
        try {
            server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        server.setExecutor(executor);
        server.createContext("/", this::handle);
        server.start();
    }

    String baseUrl() {
        return "http://" + server.getAddress().getHostString() + ":"
                + server.getAddress().getPort();
    }

    void mode(Mode m) {
        mode = m;
    }

    List<Request> requests() {
        return List.copyOf(requests);
    }

    List<JsonNode> events() {
        return List.copyOf(events);
    }

    List<JsonNode> events(String name) {
        return events.stream()
                .filter(e -> name.equals(e.path("event").asString()))
                .toList();
    }

    void clear() {
        requests.clear();
        events.clear();
    }

    private void handle(HttpExchange ex) throws IOException {
        String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        Map<String, String> headers = new java.util.LinkedHashMap<>();
        ex.getRequestHeaders()
                .forEach((k, v) -> headers.put(k.toLowerCase(java.util.Locale.ROOT), String.join(",", v)));
        String path = ex.getRequestURI().getPath();
        requests.add(new Request(path, headers, body));
        if (mode == Mode.DOWN) {
            respond(ex, 503, "{\"type\":\"server_error\"}");
            return;
        }
        if (path.equals("/batch/")) {
            JsonNode root = JSON.readTree(body);
            if (!"phc_k2_test_key".equals(root.path("api_key").asString())) {
                respond(ex, 401, "{\"type\":\"authentication_error\"}");
                return;
            }
            root.path("batch").forEach(events::add);
            respond(ex, 200, "{\"status\":1}");
            return;
        }
        if (path.startsWith("/api/projects/") && path.endsWith("/query/")) {
            if (!"Bearer phx_k2_test_key".equals(headers.get("authorization"))) {
                respond(ex, 401, "{\"type\":\"authentication_error\"}");
                return;
            }
            JsonNode series = JSON.readTree(body).path("query").path("series");
            List<String> out = new ArrayList<>();
            for (int i = 0; i < series.size(); i++) {
                String ev = series.get(i).path("event").asString();
                Set<String> people = new LinkedHashSet<>();
                events(ev).forEach(e -> people.add(e.path("distinct_id").asString()));
                out.add("{\"action_id\":\"" + ev + "\",\"name\":\"" + ev + "\",\"order\":" + i + ",\"count\":"
                        + people.size() + "}");
            }
            respond(ex, 200, "{\"results\":[" + String.join(",", out) + "]}");
            return;
        }
        respond(ex, 404, "{}");
    }

    private static void respond(HttpExchange ex, int status, String body) throws IOException {
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/json");
        ex.sendResponseHeaders(status, b.length);
        ex.getResponseBody().write(b);
        ex.close();
    }

    @Override
    public void close() {
        server.stop(0);
        executor.shutdownNow();
    }
}
