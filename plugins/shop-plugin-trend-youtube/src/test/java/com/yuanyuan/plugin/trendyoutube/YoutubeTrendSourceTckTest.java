package com.yuanyuan.plugin.trendyoutube;

import com.yuanyuan.spi.CallBudget;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.tck.tax.TaxStubServer;
import com.yuanyuan.spi.tck.tax.TaxStubServer.Request;
import com.yuanyuan.spi.tck.tax.TaxStubServer.Response;
import com.yuanyuan.spi.tck.trend.TrendSourceProviderTck;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;

/** YouTube 包通过热度来源 TCK（平台 SPI 计划 X1）：「YouTube」是进程内录制服务器，按 Data API v3 的形态应答，四个场景都可模拟，不调用真实接口。 */
class YoutubeTrendSourceTckTest extends TrendSourceProviderTck {

    static final String KEY = "tck-secret-youtube-key";

    private final TaxStubServer server = new TaxStubServer();

    @AfterAll
    void stop() {
        server.close();
    }

    @Override
    public CallContext trendContext(CallBudget budget) {
        return callContext(
                Map.of("apiKey", KEY),
                Map.of("base-url", server.baseUrl() + "/youtube/v3", "timeout-ms", "3000"),
                budget);
    }

    @Override
    public boolean simulate(Scenario scenario) {
        server.respondWith(r -> respond(r, scenario));
        return true;
    }

    @Override
    public long externalRequests() {
        return server.requests().size();
    }

    static Response respond(Request r, Scenario s) {
        return switch (s) {
            case RATE_LIMITED -> error(429, "rateLimitExceeded").withHeader("retry-after", "3");
            case SERVER_ERROR -> error(503, "backendError");
            case AUTH_FAILED -> error(400, "keyInvalid");
            case OK -> ok(r);
        };
    }

    static Response ok(Request r) {
        if (r.pathOnly().endsWith("/search")) {
            return Response.json("{\"kind\":\"youtube#searchListResponse\",\"pageInfo\":{\"totalResults\":120,"
                    + "\"resultsPerPage\":2},\"items\":["
                    + "{\"id\":{\"kind\":\"youtube#video\",\"videoId\":\"vid1\"},\"snippet\":{\"title\":\"Neck fan review\","
                    + "\"channelTitle\":\"Gadget Lab\"}},"
                    + "{\"id\":{\"kind\":\"youtube#video\",\"videoId\":\"vid2\"},\"snippet\":{\"title\":\"Call 415-555-0100 now\","
                    + "\"channelTitle\":\"Deals\"}}]}");
        }
        if (r.pathOnly().endsWith("/videos")) {
            return Response.json("{\"items\":[{\"id\":\"vid1\",\"statistics\":{\"viewCount\":\"5000\"}},"
                    + "{\"id\":\"vid2\",\"statistics\":{\"viewCount\":\"700\"}}]}");
        }
        return error(404, "notFound");
    }

    static Response error(int status, String reason) {
        return Response.json(
                status,
                "{\"error\":{\"code\":" + status + ",\"message\":\"stub\",\"errors\":[{\"reason\":\"" + reason
                        + "\",\"domain\":\"youtube.api\"}]}}");
    }
}
