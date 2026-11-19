package com.yuanyuan;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 进程内的 Claude API 本地桩（平台 SPI 计划 N1；与 deploy/docker/claude-mock、包测试的样例同形）：Messages 与 Message Batches，记下每个请求。
 * 不调用真实接口，不需要 key。用量固定：输入 1200、输出 300 token（批量每条输入 100、输出 20），作答模型 = 请求里的模型。
 */
final class ClaudeApiStub implements AutoCloseable {

    enum Mode {
        /** 正常：正文 {"label":"refund","score":1}。 */
        OK,
        /** 拒答。 */
        REFUSAL,
        /** 正文不符合 schema。 */
        INVALID,
        /** 500。 */
        SERVER_ERROR
    }

    record Request(String method, String path, Map<String, String> headers, String body) {}

    static final String OK_TEXT = "{\"label\":\"refund\",\"score\":1}";

    private static final Pattern MODEL = Pattern.compile("\"model\"\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern CUSTOM_ID = Pattern.compile("\"custom_id\"\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern BATCH_PATH = Pattern.compile("^/v1/messages/batches/([^/]+)(/results)?$");

    private final HttpServer server;
    private final ExecutorService executor = Executors.newCachedThreadPool();
    private final List<Request> requests = new CopyOnWriteArrayList<>();
    private final Map<String, List<String>> batches = new ConcurrentHashMap<>();
    private final Map<String, String> batchModels = new ConcurrentHashMap<>();
    private final Map<String, AtomicInteger> polls = new ConcurrentHashMap<>();
    private final AtomicInteger seq = new AtomicInteger();
    private volatile Mode mode = Mode.OK;
    /** 带服务端网页搜索的请求（X1-1）应答的正文（结构化输出时须是合法 JSON）。 */
    private volatile String webSearchText = OK_TEXT;

    /**
     * 按请求体给正文（X2 选品流水线：聚类、重排、品牌初筛、分析报告各有各的应答）；返回 null 时按 {@link #mode} 的缺省应答。批量请求按整个批次请求体给每一条。
     */
    private volatile java.util.function.Function<String, String> responder;

    private final Map<String, String> batchBodies = new ConcurrentHashMap<>();

    /** 网页搜索应答里引用的链接。 */
    static final String WEB_SEARCH_URL = "https://news.example.com/gift-guide-2026";

    ClaudeApiStub() {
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
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    void mode(Mode m) {
        this.mode = m;
    }

    void webSearchText(String text) {
        this.webSearchText = text;
    }

    void responder(java.util.function.Function<String, String> f) {
        this.responder = f;
    }

    List<Request> requests() {
        return List.copyOf(requests);
    }

    List<Request> messageRequests() {
        return requests.stream().filter(r -> r.path().equals("/v1/messages")).toList();
    }

    private void handle(HttpExchange ex) throws IOException {
        Map<String, String> headers = new LinkedHashMap<>();
        ex.getRequestHeaders()
                .forEach((k, v) -> headers.put(k.toLowerCase(Locale.ROOT), v.isEmpty() ? "" : v.getFirst()));
        String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        String path = ex.getRequestURI().getRawPath();
        requests.add(new Request(ex.getRequestMethod(), path, headers, body));
        int status = 200;
        String out;
        String type = "application/json";
        if (mode == Mode.SERVER_ERROR) {
            status = 500;
            out =
                    "{\"type\":\"error\",\"error\":{\"type\":\"api_error\",\"message\":\"stub\"},\"request_id\":\"req_stub\"}";
        } else if (path.equals("/v1/messages")) {
            String model = group(MODEL, body, "claude-opus-5-5");
            String custom = mode == Mode.OK && responder != null ? responder.apply(body) : null;
            out = switch (mode) {
                case OK ->
                    custom != null
                            ? (body.contains("\"web_search")
                                    ? webSearchMessage(model, custom)
                                    : message(model, custom, "end_turn", 1200, 300))
                            : body.contains("\"web_search")
                                    ? webSearchMessage(model, webSearchText)
                                    : message(model, OK_TEXT, "end_turn", 1200, 300);
                case REFUSAL -> message(model, "", "refusal", 50, 1);
                case INVALID -> message(model, "{\"label\":\"oops\"}", "end_turn", 1200, 300);
                default -> message(model, OK_TEXT, "end_turn", 1200, 300);
            };
        } else if (path.equals("/v1/messages/batches")) {
            List<String> ids = new ArrayList<>();
            Matcher m = CUSTOM_ID.matcher(body);
            while (m.find()) {
                ids.add(m.group(1));
            }
            String id = "msgbatch_stub" + seq.incrementAndGet();
            batches.put(id, ids);
            batchBodies.put(id, body);
            batchModels.put(id, group(MODEL, body, "claude-haiku-5-5"));
            polls.put(id, new AtomicInteger());
            out = batch(id, false);
        } else {
            Matcher bm = BATCH_PATH.matcher(path);
            if (bm.matches() && batches.containsKey(bm.group(1))) {
                String id = bm.group(1);
                if (bm.group(2) == null) {
                    out = batch(id, polls.get(id).incrementAndGet() > 1);
                } else {
                    List<String> ids = new ArrayList<>(batches.get(id));
                    Collections.reverse(ids);
                    StringBuilder sb = new StringBuilder();
                    String custom = responder != null ? responder.apply(batchBodies.get(id)) : null;
                    for (String cid : ids) {
                        sb.append("{\"custom_id\":\"")
                                .append(cid)
                                .append("\",\"result\":{\"type\":\"succeeded\",\"message\":")
                                .append(message(
                                        batchModels.get(id), custom != null ? custom : OK_TEXT, "end_turn", 100, 20))
                                .append("}}\n");
                    }
                    out = sb.toString();
                    type = "application/binary";
                }
            } else {
                status = 404;
                out = "{\"type\":\"error\",\"error\":{\"type\":\"not_found_error\",\"message\":\"stub\"}}";
            }
        }
        byte[] bytes = out.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", type);
        ex.getResponseHeaders().add("request-id", "req_stub");
        ex.sendResponseHeaders(status, bytes.length);
        ex.getResponseBody().write(bytes);
        ex.close();
    }

    private static String group(Pattern p, String s, String fallback) {
        Matcher m = p.matcher(s);
        return m.find() ? m.group(1) : fallback;
    }

    static String message(String model, String text, String stop, int in, int out) {
        String content = text.isEmpty() ? "[]" : "[{\"type\":\"text\",\"text\":" + quote(text) + "}]";
        return "{\"id\":\"msg_stub\",\"type\":\"message\",\"role\":\"assistant\",\"model\":\"" + model
                + "\",\"content\":"
                + content + ",\"stop_reason\":\"" + stop + "\",\"stop_sequence\":null,\"usage\":{\"input_tokens\":" + in
                + ",\"output_tokens\":" + out + ",\"cache_creation_input_tokens\":0,\"cache_read_input_tokens\":0}}";
    }

    /** 一次服务端网页搜索 + 带引用的正文；usage.server_tool_use.web_search_requests = 1。 */
    static String webSearchMessage(String model, String text) {
        return "{\"id\":\"msg_stub_ws\",\"type\":\"message\",\"role\":\"assistant\",\"model\":\"" + model
                + "\",\"content\":["
                + "{\"type\":\"server_tool_use\",\"id\":\"srvtoolu_stub\",\"name\":\"web_search\",\"input\":{\"query\":\"gift guide\"}},"
                + "{\"type\":\"web_search_tool_result\",\"tool_use_id\":\"srvtoolu_stub\",\"content\":[{\"type\":\"web_search_result\","
                + "\"url\":\"" + WEB_SEARCH_URL
                + "\",\"title\":\"Gift guide 2026\",\"encrypted_content\":\"ZW5j\",\"page_age\":null}]},"
                + "{\"type\":\"text\",\"text\":" + quote(text)
                + ",\"citations\":[{\"type\":\"web_search_result_location\",\"url\":\""
                + WEB_SEARCH_URL
                + "\",\"title\":\"Gift guide 2026\",\"cited_text\":\"Neck fans top the list.\",\"encrypted_index\":\"ZW5j\"}]}],"
                + "\"stop_reason\":\"end_turn\",\"stop_sequence\":null,\"usage\":{\"input_tokens\":2100,\"output_tokens\":180,"
                + "\"cache_creation_input_tokens\":0,\"cache_read_input_tokens\":0,\"server_tool_use\":{\"web_search_requests\":1,\"web_fetch_requests\":0}}}";
    }

    private static String quote(String s) {
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    private String batch(String id, boolean ended) {
        int n = batches.get(id).size();
        return "{\"id\":\"" + id + "\",\"type\":\"message_batch\",\"processing_status\":\""
                + (ended ? "ended" : "in_progress") + "\",\"request_counts\":{\"processing\":" + (ended ? 0 : n)
                + ",\"succeeded\":" + (ended ? n : 0) + ",\"errored\":0,\"canceled\":0,\"expired\":0},"
                + "\"created_at\":\"2026-11-18T00:00:00Z\",\"expires_at\":\"2026-11-19T00:00:00Z\",\"ended_at\":"
                + (ended ? "\"2026-11-18T00:05:00Z\"" : "null") + ",\"cancel_initiated_at\":null,\"archived_at\":null,"
                + "\"results_url\":" + (ended ? "\"" + baseUrl() + "/v1/messages/batches/" + id + "/results\"" : "null")
                + "}";
    }

    @Override
    public void close() {
        server.stop(0);
        executor.shutdownNow();
    }
}
