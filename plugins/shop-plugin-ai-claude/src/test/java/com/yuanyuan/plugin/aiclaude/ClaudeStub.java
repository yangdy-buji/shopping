package com.yuanyuan.plugin.aiclaude;

import com.yuanyuan.spi.tck.ai.AiModelProviderTck.Scenario;
import com.yuanyuan.spi.tck.tax.TaxStubServer.Request;
import com.yuanyuan.spi.tck.tax.TaxStubServer.Response;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 按 Claude API 的形态应答的「模型服务」（与 deploy/docker/claude-mock 同一套样例）：Messages、Message Batches（提交、查询、结果 JSONL）
 * 与错误体。批量：提交后第一次查询为处理中、第二次起为已结束；结果按提交的倒序返回，正文 {@code result-<customId>}。
 */
final class ClaudeStub {

    private static final Pattern CUSTOM_ID = Pattern.compile("\"custom_id\"\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern BATCH_PATH = Pattern.compile("^/v1/messages/batches/([^/]+)(/results)?$");

    private final Map<String, List<String>> batches = new ConcurrentHashMap<>();
    private final Map<String, AtomicInteger> polls = new ConcurrentHashMap<>();
    private final AtomicInteger seq = new AtomicInteger();
    private final String baseUrl;

    ClaudeStub(String baseUrl) {
        this.baseUrl = baseUrl;
    }

    static String resource(String name) {
        try (InputStream in = ClaudeStub.class.getResourceAsStream("/claude/" + name)) {
            if (in == null) {
                throw new IllegalStateException("missing resource " + name);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static Response error(int status, String type) {
        return Response.json(
                        status,
                        "{\"type\":\"error\",\"error\":{\"type\":\"" + type + "\",\"message\":\"mock " + type
                                + "\"},\"request_id\":\"req_mock\"}")
                .withHeader("request-id", "req_mock");
    }

    Response respond(Request r, Scenario s) {
        switch (s) {
            case AUTH_FAILED -> {
                return error(401, "authentication_error");
            }
            case RATE_LIMITED -> {
                return error(429, "rate_limit_error").withHeader("retry-after", "7");
            }
            case SERVER_ERROR -> {
                return error(500, "api_error");
            }
            case OVERLOADED -> {
                return error(529, "overloaded_error");
            }
            case BAD_REQUEST -> {
                return error(400, "invalid_request_error");
            }
            default -> {
                // OK / REFUSAL
            }
        }
        String path = r.pathOnly();
        if (r.method().equals("POST") && path.equals("/v1/messages")) {
            String file = switch (s) {
                case REFUSAL -> "refusal.json";
                case WEB_SEARCH -> "web_search.json";
                default -> "message.json";
            };
            return Response.json(resource(file));
        }
        if (r.method().equals("POST") && path.equals("/v1/messages/batches")) {
            List<String> ids = new ArrayList<>();
            Matcher m = CUSTOM_ID.matcher(r.body());
            while (m.find()) {
                ids.add(m.group(1));
            }
            String id = "msgbatch_mock" + seq.incrementAndGet();
            batches.put(id, ids);
            polls.put(id, new AtomicInteger());
            return Response.json(batch(id, false));
        }
        Matcher bm = BATCH_PATH.matcher(path);
        if (r.method().equals("GET") && bm.matches() && batches.containsKey(bm.group(1))) {
            String id = bm.group(1);
            if (bm.group(2) == null) {
                return Response.json(batch(id, polls.get(id).incrementAndGet() > 1));
            }
            List<String> ids = new ArrayList<>(batches.get(id));
            java.util.Collections.reverse(ids);
            StringBuilder jsonl = new StringBuilder();
            for (String cid : ids) {
                jsonl.append("{\"custom_id\":\"")
                        .append(cid)
                        .append("\",\"result\":{\"type\":\"succeeded\",\"message\":")
                        .append(message("result-" + cid))
                        .append("}}\n");
            }
            return new Response(200, "application/binary", jsonl.toString(), java.time.Duration.ZERO);
        }
        return error(404, "not_found_error");
    }

    static String message(String text) {
        return "{\"id\":\"msg_mock\",\"type\":\"message\",\"role\":\"assistant\",\"model\":\"claude-haiku-5-5\","
                + "\"content\":[{\"type\":\"text\",\"text\":\"" + text + "\"}],\"stop_reason\":\"end_turn\","
                + "\"stop_sequence\":null,\"usage\":{\"input_tokens\":100,\"output_tokens\":20,"
                + "\"cache_creation_input_tokens\":0,\"cache_read_input_tokens\":0}}";
    }

    private String batch(String id, boolean ended) {
        int n = batches.get(id).size();
        return "{\"id\":\"" + id + "\",\"type\":\"message_batch\",\"processing_status\":\""
                + (ended ? "ended" : "in_progress") + "\",\"request_counts\":{\"processing\":" + (ended ? 0 : n)
                + ",\"succeeded\":" + (ended ? n : 0) + ",\"errored\":0,\"canceled\":0,\"expired\":0},"
                + "\"created_at\":\"2026-11-18T00:00:00Z\",\"expires_at\":\"2026-11-19T00:00:00Z\","
                + "\"ended_at\":" + (ended ? "\"2026-11-18T00:05:00Z\"" : "null") + ",\"cancel_initiated_at\":null,"
                + "\"archived_at\":null,\"results_url\":"
                + (ended ? "\"" + baseUrl + "/v1/messages/batches/" + id + "/results\"" : "null") + "}";
    }
}
