package com.yuanyuan.plugin.taxstripe;

import static com.yuanyuan.plugin.taxstripe.StripeTaxFixtures.resource;

import com.yuanyuan.spi.tck.tax.TaxEngineProviderTck;
import com.yuanyuan.spi.tck.tax.TaxStubServer.Request;
import com.yuanyuan.spi.tck.tax.TaxStubServer.Response;
import java.time.Duration;
import java.util.Map;

/** Stripe Tax 包通过税务契约 TCK（平台 SPI 计划 M4）：「引擎」按 Stripe API 的样本应答。 */
class StripeTaxEngineProviderTckTest extends TaxEngineProviderTck {

    @Override
    protected Map<String, String> settings(String baseUrl, Duration timeout) {
        return Map.of("base-url", baseUrl, "timeout", String.valueOf(timeout.toMillis()), "retries", "1");
    }

    @Override
    protected Map<String, String> credentials() {
        return Map.of("apiKey", "sk_test_tck");
    }

    @Override
    protected String idempotencyHeader() {
        return "Idempotency-Key";
    }

    @Override
    protected String shipFromMarker() {
        return "ship_from_details";
    }

    @Override
    protected Response respond(Request r, Scenario s) {
        switch (s) {
            case AUTH_FAILED -> {
                return Response.json(401, "{\"error\":{\"type\":\"invalid_request_error\",\"message\":\"bad key\"}}");
            }
            case RATE_LIMITED -> {
                return Response.json(429, "{\"error\":{\"type\":\"rate_limit_error\"}}");
            }
            case SERVER_ERROR -> {
                return Response.json(500, "{\"error\":{\"type\":\"api_error\"}}");
            }
            case ADDRESS_INVALID -> {
                return Response.json(
                        400,
                        "{\"error\":{\"type\":\"invalid_request_error\",\"code\":\"customer_tax_location_invalid\"}}");
            }
            default -> {
                // OK / INCONSISTENT
            }
        }
        String path = r.pathOnly();
        if (path.equals("/v1/tax/calculations")) {
            String calc = resource("calculation-group-ca.json");
            return Response.json(
                    s == Scenario.INCONSISTENT
                            ? calc.replace("\"reference\": \"B\"", "\"reference\": \"Pizza\"")
                            : calc);
        }
        if (path.endsWith("/create_from_calculation")) {
            return Response.json(resource("transaction.json"));
        }
        if (path.endsWith("/line_items")) {
            return Response.json(resource(
                    r.path().contains("starting_after")
                            ? "transaction-line-items-page2.json"
                            : "transaction-line-items-page1.json"));
        }
        if (path.endsWith("/create_reversal")) {
            return Response.json("{\"id\":\"tax_rev_" + r.header("Idempotency-Key") + "\"}");
        }
        return Response.json(404, "{\"error\":{\"type\":\"invalid_request_error\",\"code\":\"resource_missing\"}}");
    }
}
