package com.yuanyuan.plugin.logisticseasypost;

import com.yuanyuan.spi.logistics.WebhookRequest;
import com.yuanyuan.spi.tck.logistics.ShippingProviderTck;
import com.yuanyuan.spi.tck.tax.TaxStubServer.Request;
import com.yuanyuan.spi.tck.tax.TaxStubServer.Response;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;

/** EasyPost 接入包的物流 TCK：录制服务器按场景模拟 EasyPost v2 的应答（形状同 deploy/docker/easypost-mock）。 */
class EasyPostShippingProviderTckTest extends ShippingProviderTck {

    static final String SHIPMENT = "{\"id\":\"shp_T1\",\"rates\":[{\"id\":\"rate_T1\",\"carrier\":\"USPS\","
            + "\"service\":\"GroundAdvantage\",\"rate\":\"5.10\",\"delivery_days\":3}]}";
    static final String BOUGHT = "{\"id\":\"shp_T1\",\"tracking_code\":\"9400T1\",\"postage_label\":{\"label_url\":"
            + "\"http://labels.example/pl_T1.pdf\",\"label_file_type\":\"application/pdf\"},"
            + "\"selected_rate\":{\"carrier\":\"USPS\",\"service\":\"GroundAdvantage\",\"rate\":\"5.10\"}}";
    static final String ADDRESS = "{\"street1\":\"1 MAIN ST\",\"city\":\"AUSTIN\",\"state\":\"TX\",\"zip\":\"78701\","
            + "\"country\":\"US\",\"verifications\":{\"delivery\":{\"success\":true,\"errors\":[]}}}";
    static final String EVENT = "{\"id\":\"evt_T1\",\"object\":\"Event\",\"mode\":\"test\",\"description\":"
            + "\"tracker.updated\",\"result\":{\"tracking_code\":\"9400T1\",\"carrier\":\"USPS\",\"tracking_details\":[]}}";

    @Override
    protected Map<String, String> settings(String baseUrl, Duration timeout) {
        return Map.of(
                "base-url",
                baseUrl,
                "connect-timeout",
                "PT2S",
                "read-timeout",
                String.valueOf(timeout.toMillis()),
                "address-connect-timeout",
                "PT2S",
                "address-read-timeout",
                String.valueOf(timeout.toMillis()),
                "carrier-mapping",
                EasyPostFixtures.MAPPING);
    }

    @Override
    protected Map<String, String> credentials() {
        return Map.of("apiKey", EasyPostFixtures.API_KEY, "webhookSecret", EasyPostFixtures.WEBHOOK_SECRET);
    }

    @Override
    protected Response respond(Request request, Scenario scenario) {
        String path = request.pathOnly();
        return switch (scenario) {
            case OK -> {
                if (path.equals("/v2/shipments")) {
                    yield Response.json(SHIPMENT);
                }
                if (path.endsWith("/buy") || path.startsWith("/v2/shipments/")) {
                    yield Response.json(BOUGHT);
                }
                if (path.equals("/v2/addresses")) {
                    yield Response.json(ADDRESS);
                }
                yield Response.json(404, "{\"error\":{\"code\":\"NOT_FOUND\"}}");
            }
            case INSUFFICIENT_BALANCE ->
                Response.json(402, "{\"error\":{\"code\":\"PAYMENT_REQUIRED\",\"message\":\"Insufficient funds\"}}");
            case ADDRESS_INVALID ->
                Response.json(
                        422,
                        "{\"error\":{\"code\":\"ADDRESS.VERIFY.FAILURE\",\"message\":\"Unable to verify address\"}}");
            case CARRIER_REJECTED ->
                Response.json(422, "{\"error\":{\"code\":\"SHIPMENT.POSTAGE.FAILURE\",\"message\":\"Carrier error\"}}");
            case NOT_FOUND -> Response.json(404, "{\"error\":{\"code\":\"NOT_FOUND\"}}");
            case BAD_REQUEST -> Response.json(400, "{\"error\":{\"code\":\"PARAMETER.INVALID\"}}");
            case AUTH_FAILED -> Response.json(401, "{\"error\":{\"code\":\"APIKEY.INACTIVE\"}}");
            case RATE_LIMITED -> Response.json(429, "{\"error\":{\"code\":\"RATE_LIMITED\"}}");
            case SERVER_ERROR -> Response.json(500, "{\"error\":{\"code\":\"INTERNAL_SERVER_ERROR\"}}");
        };
    }

    @Override
    protected WebhookRequest webhook(boolean validSignature) {
        byte[] body = EVENT.getBytes(StandardCharsets.UTF_8);
        String sig = EasyPostSignature.sign(validSignature ? EasyPostFixtures.WEBHOOK_SECRET : "wrong", body);
        return new WebhookRequest(Map.of("x-hmac-signature", sig), body);
    }
}
