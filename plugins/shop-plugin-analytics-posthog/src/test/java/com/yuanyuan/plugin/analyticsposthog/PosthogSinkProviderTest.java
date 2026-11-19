package com.yuanyuan.plugin.analyticsposthog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.analytics.AnalyticsEvent;
import com.yuanyuan.spi.analytics.FunnelQuery;
import com.yuanyuan.spi.analytics.FunnelResult;
import com.yuanyuan.spi.tck.ai.AiModelProviderTck;
import com.yuanyuan.spi.tck.tax.TaxStubServer;
import com.yuanyuan.spi.tck.tax.TaxStubServer.Response;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class PosthogSinkProviderTest {

    final TaxStubServer server = new TaxStubServer();
    final PosthogSinkProvider provider = new PosthogSinkProvider();

    @AfterEach
    void stop() {
        server.close();
    }

    @Test
    void captureSendsPosthogBatchWithTypedProperties() {
        server.respondWith(r -> Response.json(200, "{\"status\":1}"));
        String id = UUID.randomUUID().toString();
        provider.capture(
                AiModelProviderTck.callContext(
                        Map.of("projectKey", "phc_unit"), Map.of("host", server.baseUrl() + "/")),
                List.of(new AnalyticsEvent(
                        id,
                        "checkout_started",
                        "u_42",
                        Instant.parse("2026-11-19T08:00:00Z"),
                        Map.of("item_count", 2, "amount", new java.math.BigDecimal("19.90"), "logged_in", true))));
        TaxStubServer.Request sent = server.requests().getFirst();
        assertThat(sent.pathOnly()).isEqualTo("/batch/");
        JsonNode body = JsonMapper.builder().build().readTree(sent.body());
        assertThat(body.path("api_key").asString()).isEqualTo("phc_unit");
        JsonNode e = body.path("batch").get(0);
        assertThat(e.path("event").asString()).isEqualTo("checkout_started");
        assertThat(e.path("distinct_id").asString()).isEqualTo("u_42");
        assertThat(e.path("uuid").asString()).isEqualTo(id);
        assertThat(e.path("timestamp").asString()).isEqualTo("2026-11-19T08:00:00Z");
        assertThat(e.path("properties").path("item_count").isNumber()).isTrue();
        assertThat(e.path("properties").path("amount").decimalValue()).isEqualByComparingTo("19.90");
        assertThat(e.path("properties").path("logged_in").isBoolean()).isTrue();
        assertThat(e.path("properties").path("$lib").asString()).isEqualTo("vsmall-server");
    }

    @Test
    void funnelQuerySendsBearerAndProjectAndParsesOrder() {
        server.respondWith(
                r -> Response.json(
                        200,
                        "{\"results\":[{\"order\":1,\"count\":3,\"name\":\"order_paid\"},{\"order\":0,\"count\":9,\"name\":\"session_started\"}]}"));
        FunnelResult r = provider.funnels()
                .orElseThrow()
                .funnel(
                        AiModelProviderTck.callContext(
                                Map.of("projectKey", "phc_unit", "personalApiKey", "phx_unit"),
                                Map.of("host", server.baseUrl(), "project-id", "77")),
                        new FunnelQuery(
                                List.of("session_started", "order_paid"),
                                LocalDate.of(2026, 11, 1),
                                LocalDate.of(2026, 11, 2),
                                "America/Los_Angeles"));
        assertThat(r.steps())
                .containsExactly(new FunnelResult.Step("session_started", 9), new FunnelResult.Step("order_paid", 3));
        TaxStubServer.Request sent = server.requests().getFirst();
        assertThat(sent.pathOnly()).isEqualTo("/api/projects/77/query/");
        assertThat(sent.header("authorization")).isEqualTo("Bearer phx_unit");
        assertThat(sent.body()).contains("\"FunnelsQuery\"").contains("\"date_from\":\"2026-11-01\"");
    }

    @Test
    void funnelWithoutPersonalKeyIsAuthFailedWithoutCalling() {
        SpiException e = catchThrowableOfType(
                SpiException.class,
                () -> provider.funnels()
                        .orElseThrow()
                        .funnel(
                                AiModelProviderTck.callContext(
                                        Map.of("projectKey", "phc_unit"),
                                        Map.of("host", server.baseUrl(), "project-id", "1")),
                                new FunnelQuery(List.of("a_b", "c_d"), LocalDate.EPOCH, LocalDate.EPOCH, null)));
        assertThat(e.kind()).isEqualTo(SpiException.Kind.AUTH_FAILED);
        assertThat(server.requests()).isEmpty();
    }

    @Test
    void paymentRequiredIsQuotaExhausted() {
        server.respondWith(r -> Response.json(402, "{}"));
        SpiException e = catchThrowableOfType(
                SpiException.class,
                () -> provider.capture(
                        AiModelProviderTck.callContext(Map.of("projectKey", "k"), Map.of("host", server.baseUrl())),
                        List.of(new AnalyticsEvent(
                                UUID.randomUUID().toString(), "order_paid", "u_1", Instant.EPOCH, Map.of()))));
        assertThat(e.kind()).isEqualTo(SpiException.Kind.QUOTA_EXHAUSTED);
    }
}
