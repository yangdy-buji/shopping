package com.yuanyuan.spi.tck.payment;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;

/**
 * TCK 用的录制服务器（JDK HttpServer，只绑回环地址）：按包测试给的应答函数回应，记下每个请求（方法、路径加查询串、请求头小写、请求体）。
 */
public final class RecordingHttpServer implements AutoCloseable {

    /** 一个收到的请求。 */
    public record Request(String method, String path, Map<String, String> headers, String body) {

        public String header(String name) {
            return headers.get(name.toLowerCase(Locale.ROOT));
        }

        /** 不带查询串的路径。 */
        public String pathOnly() {
            int q = path.indexOf('?');
            return q < 0 ? path : path.substring(0, q);
        }
    }

    /** 应答。 */
    public record Response(int status, String contentType, String body) {

        public static Response json(int status, String body) {
            return new Response(status, "application/json", body);
        }

        public static Response json(String body) {
            return json(200, body);
        }
    }

    private final HttpServer server;
    private final List<Request> requests = new CopyOnWriteArrayList<>();
    private volatile Function<Request, Response> responder = r -> Response.json(404, "{}");

    public RecordingHttpServer() {
        try {
            server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        server.createContext("/", this::handle);
        server.start();
    }

    public String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    public void respondWith(Function<Request, Response> responder) {
        this.responder = responder;
    }

    public List<Request> requests() {
        return List.copyOf(requests);
    }

    public void clear() {
        requests.clear();
    }

    private void handle(HttpExchange ex) throws IOException {
        Map<String, String> headers = new LinkedHashMap<>();
        ex.getRequestHeaders()
                .forEach((k, v) -> headers.put(k.toLowerCase(Locale.ROOT), v.isEmpty() ? "" : v.getFirst()));
        String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        String query = ex.getRequestURI().getRawQuery();
        Request req = new Request(
                ex.getRequestMethod(),
                ex.getRequestURI().getRawPath() + (query == null ? "" : "?" + query),
                headers,
                body);
        requests.add(req);
        Response res;
        try {
            res = responder.apply(req);
        } catch (RuntimeException e) {
            res = Response.json(500, "{\"error\":\"tck responder failed\"}");
        }
        byte[] out = res.body() == null ? new byte[0] : res.body().getBytes(StandardCharsets.UTF_8);
        if (res.contentType() != null) {
            ex.getResponseHeaders().add("Content-Type", res.contentType());
        }
        ex.getResponseHeaders().add("Request-Id", "req_tck");
        ex.sendResponseHeaders(res.status(), out.length == 0 ? -1 : out.length);
        if (out.length > 0) {
            ex.getResponseBody().write(out);
        }
        ex.close();
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
