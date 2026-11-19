package com.yuanyuan.plugin.analyticsposthog;

import com.yuanyuan.spi.tck.analytics.AnalyticsSinkProviderTck;
import com.yuanyuan.spi.tck.tax.TaxStubServer.Request;
import com.yuanyuan.spi.tck.tax.TaxStubServer.Response;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** PostHog 包通过分析契约 TCK（平台 SPI 计划 K2）：「分析服务」按 PostHog 的线格式应答（本地桩，不调用真实接口，不需要 key）。 */
class PosthogSinkProviderTckTest extends AnalyticsSinkProviderTck {

    static final JsonMapper JSON = JsonMapper.builder().build();

    @Override
    protected Map<String, String> settings(String baseUrl, Duration timeout) {
        return Map.of("host", baseUrl, "timeout-ms", String.valueOf(timeout.toMillis()), "project-id", "1");
    }

    @Override
    protected Map<String, String> credentials() {
        return Map.of("projectKey", "phc_tck_not_a_real_key", "personalApiKey", "phx_tck_not_a_real_key");
    }

    @Override
    protected Response respond(Request r, Scenario s) {
        return switch (s) {
            case OK -> r.pathOnly().startsWith("/api/projects/") ? funnel(r) : Response.json(200, "{\"status\":1}");
            case REJECTED -> Response.json(400, "{\"type\":\"validation_error\",\"code\":\"invalid_payload\"}");
            case AUTH_FAILED -> Response.json(401, "{\"type\":\"authentication_error\"}");
            case RATE_LIMITED ->
                Response.json(429, "{\"type\":\"rate_limited\"}").withHeader("Retry-After", "3");
            case SERVER_ERROR -> Response.json(500, "{\"type\":\"server_error\"}");
        };
    }

    private static Response funnel(Request r) {
        JsonNode series = JSON.readTree(r.body()).path("query").path("series");
        StringBuilder out = new StringBuilder("{\"results\":[");
        for (int i = 0; i < series.size(); i++) {
            String ev = series.get(i).path("event").asString();
            if (i > 0) {
                out.append(',');
            }
            out.append("{\"action_id\":\"")
                    .append(ev)
                    .append("\",\"name\":\"")
                    .append(ev)
                    .append("\",\"order\":")
                    .append(i)
                    .append(",\"count\":")
                    .append(FUNNEL_COUNTS.get(Math.min(i, FUNNEL_COUNTS.size() - 1)))
                    .append('}');
        }
        return Response.json(200, out.append("]}").toString());
    }

    @Override
    protected List<String> capturedEventIds(Request r) {
        List<String> ids = new ArrayList<>();
        JSON.readTree(r.body())
                .path("batch")
                .forEach(e -> ids.add(e.path("uuid").asString()));
        return ids;
    }
}
