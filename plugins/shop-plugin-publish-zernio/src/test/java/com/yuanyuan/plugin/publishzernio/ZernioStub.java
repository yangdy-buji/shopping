package com.yuanyuan.plugin.publishzernio;

import com.yuanyuan.spi.tck.publish.PublisherBehaviorTck.Scenario;
import com.yuanyuan.spi.tck.tax.TaxStubServer.Request;
import com.yuanyuan.spi.tck.tax.TaxStubServer.Response;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** 按 Zernio 形态应答的进程内替身（TCK 与单测共用）：帖子按 Idempotency-Key 记，故障只作用于发帖。 */
final class ZernioStub {

    static final String ACCOUNT = "acc_pinterest_vsmallshop";

    volatile Scenario scenario = Scenario.OK;
    final Map<String, String> byKey = new ConcurrentHashMap<>();

    Response respond(Request r) {
        if (!("Bearer " + ZernioPublisherTckTest.KEY).equals(r.header("authorization"))
                || scenario == Scenario.AUTH_FAILED) {
            return error(401, "authentication_error", "invalid_credentials");
        }
        String path = r.pathOnly();
        if (r.method().equals("POST") && path.endsWith("/posts")) {
            switch (scenario) {
                case RATE_LIMITED -> {
                    return error(429, "rate_limit_error", "rate_limited").withHeader("retry-after", "7");
                }
                case SERVER_ERROR -> {
                    return error(503, "api_error", "temporarily_unavailable");
                }
                default -> {}
            }
            if (scenario == Scenario.NOT_LINKED || !r.body().contains("\"accountId\":\"" + ACCOUNT + "\"")) {
                return error(404, "not_found", "account_not_found");
            }
            String key = r.header("idempotency-key");
            if (scenario == Scenario.CONTENT_REJECTED) {
                return Response.json(
                        207,
                        "{\"message\":\"failed\",\"post\":{\"_id\":\"post_x\",\"status\":\"failed\","
                                + "\"platforms\":[{\"platform\":\"pinterest\",\"status\":\"failed\",\"errorCategory\":\"content_policy\"}]}}");
            }
            boolean existing = byKey.containsKey(key);
            String id = byKey.computeIfAbsent(key, k -> "post_" + (byKey.size() + 1));
            Response ok = Response.json(existing ? 200 : 201, "{\"message\":\"ok\",\"post\":" + post(id) + "}");
            return scenario == Scenario.READ_TIMEOUT ? ok.delayed(Duration.ofSeconds(3)) : ok;
        }
        if (r.method().equals("GET") && path.contains("/posts/")) {
            String id = path.substring(path.lastIndexOf('/') + 1);
            return byKey.containsValue(id)
                    ? Response.json("{\"post\":" + post(id) + "}")
                    : error(404, "not_found", "post_not_found");
        }
        if (r.method().equals("GET") && path.endsWith("/analytics")) {
            return Response.json(
                    "{\"posts\":[{\"_id\":\"p\",\"analytics\":{\"impressions\":800,\"reach\":650,\"likes\":30,"
                            + "\"comments\":4,\"shares\":2,\"saves\":7,\"clicks\":21,\"views\":0}}]}");
        }
        if (r.method().equals("GET") && path.contains("/connect/")) {
            return Response.json("{\"authUrl\":\"https://zernio.example.com/oauth/pinterest?state=x\"}");
        }
        if (r.method().equals("GET") && path.endsWith("/accounts")) {
            return Response.json("{\"accounts\":[{\"_id\":\"" + ACCOUNT
                    + "\",\"platform\":\"pinterest\",\"username\":\"vsmallshop\"},"
                    + "{\"_id\":\"acc_li\",\"platform\":\"linkedin\",\"username\":\"x\"}]}");
        }
        return error(404, "not_found", "not_found");
    }

    private static String post(String id) {
        return "{\"_id\":\"" + id
                + "\",\"status\":\"published\",\"platforms\":[{\"platform\":\"pinterest\",\"status\":\"published\","
                + "\"platformPostId\":\"pin-" + id + "\",\"platformPostUrl\":\"https://www.pinterest.com/pin/" + id
                + "\"}]}";
    }

    static Response error(int status, String type, String code) {
        return Response.json(
                status, "{\"error\":\"" + code + "\",\"type\":\"" + type + "\",\"code\":\"" + code + "\"}");
    }
}
