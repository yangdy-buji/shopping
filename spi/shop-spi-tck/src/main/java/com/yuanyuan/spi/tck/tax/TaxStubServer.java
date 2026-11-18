package com.yuanyuan.spi.tck.tax;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Function;

/**
 * 税务、AI（N1）TCK 与包测试用的录制服务器（JDK HttpServer，只绑回环地址）：按给定的应答函数回应，记下每个请求（方法、路径加查询串、请求头小写、请求体）。
 *
 * <p>设了线程池：有慢响应（超时用例）时，单线程分发会让后面的请求排在慢请求之后，偶发超时失败（M5 {@code StripePluginStubTest} 的教训）。
 * 应答可以是「不回应直接断开」（{@link Response#drop()}，网络错误）或「先等再回应」（{@link Response#delayed}，超时）。
 */
public final class TaxStubServer implements AutoCloseable {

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

    /**
     * 应答。
     *
     * @param status HTTP 状态；{@code 0} 表示不回应、直接断开连接
     * @param delay 回应前等待的时间
     */
    public record Response(int status, String contentType, String body, Duration delay, Map<String, String> headers) {

        public Response {
            headers = headers == null ? Map.of() : Map.copyOf(headers);
        }

        public Response(int status, String contentType, String body, Duration delay) {
            this(status, contentType, body, delay, Map.of());
        }

        public static Response json(int status, String body) {
            return new Response(status, "application/json", body, Duration.ZERO);
        }

        public static Response json(String body) {
            return json(200, body);
        }

        /** 不回应、直接断开（客户端看到网络错误）。 */
        public static Response drop() {
            return new Response(0, null, null, Duration.ZERO);
        }

        public Response delayed(Duration d) {
            return new Response(status, contentType, body, d, headers);
        }

        /** 加一个响应头（AI TCK 的 429 带 retry-after）。 */
        public Response withHeader(String name, String value) {
            Map<String, String> h = new LinkedHashMap<>(headers);
            h.put(name, value);
            return new Response(status, contentType, body, delay, h);
        }
    }

    private final HttpServer server;
    private final ExecutorService executor = Executors.newCachedThreadPool();
    private final List<Request> requests = new CopyOnWriteArrayList<>();
    private volatile Function<Request, Response> responder = r -> Response.json(404, "{}");

    public TaxStubServer() {
        try {
            server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        server.setExecutor(executor);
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
            res = Response.json(500, "{\"error\":\"stub responder failed\"}");
        }
        if (!res.delay().isZero()) {
            try {
                Thread.sleep(res.delay().toMillis());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        if (res.status() == 0) {
            ex.close();
            return;
        }
        byte[] out = res.body() == null ? new byte[0] : res.body().getBytes(StandardCharsets.UTF_8);
        if (res.contentType() != null) {
            ex.getResponseHeaders().add("Content-Type", res.contentType());
        }
        res.headers().forEach((k, v) -> ex.getResponseHeaders().add(k, v));
        try {
            ex.sendResponseHeaders(res.status(), out.length == 0 ? -1 : out.length);
            if (out.length > 0) {
                ex.getResponseBody().write(out);
            }
        } catch (IOException e) {
            // 客户端已超时断开
        } finally {
            ex.close();
        }
    }

    @Override
    public void close() {
        server.stop(0);
        executor.shutdownNow();
    }
}
