package com.yuanyuan.plugin.logisticskdniao;

import com.yuanyuan.spi.Address;
import com.yuanyuan.spi.logistics.ShippingParty;
import com.yuanyuan.spi.logistics.WebhookRequest;
import com.yuanyuan.spi.tck.logistics.ShippingProviderTck;
import com.yuanyuan.spi.tck.tax.TaxStubServer.Request;
import com.yuanyuan.spi.tck.tax.TaxStubServer.Response;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Currency;
import java.util.Map;

/**
 * 快递鸟接入包的物流 TCK（中国站 C3-3a，cn-#33）：录制服务器按 RequestType 应答快递鸟形状的报文（一律 HTTP 200，以 ResultCode 区分）。
 * 快递鸟不比价、购买幂等（同一订单编号返回第一次的结果）、邮资为 0 元人民币，用 TCK 的对应钩子。
 */
class KdniaoShippingProviderTckTest extends ShippingProviderTck {

    static final String EBUSINESS_ID = "1237100";
    static final String API_KEY = "tck-kdniao-api-key";

    static final String ORDERED =
            "{\"EBusinessID\":\"1237100\",\"Order\":{\"OrderCode\":\"tck-key-1\",\"ShipperCode\":\"SF\","
                    + "\"LogisticCode\":\"SF1000000000001\"},\"PrintTemplate\":\"<html></html>\",\"Success\":true,\"ResultCode\":\"100\"}";

    @Override
    protected Map<String, String> settings(String baseUrl, Duration timeout) {
        return Map.of(
                "base-url",
                baseUrl + "/kdniao",
                "ebusiness-id",
                EBUSINESS_ID,
                "shipper-code",
                "SF",
                "month-code",
                "7550000000",
                "read-timeout-ms",
                String.valueOf(timeout.toMillis()));
    }

    @Override
    protected Map<String, String> credentials() {
        return Map.of("apiKey", API_KEY);
    }

    @Override
    protected ShippingParty sender() {
        return new ShippingParty(
                "仓库发货组",
                "远远",
                new Address("龙华区观澜大道 1 号", null, "深圳市", "广东省", "518000", "CN", "龙华区", "440309"),
                "13800000000",
                null,
                false);
    }

    @Override
    protected ShippingParty recipient() {
        return new ShippingParty(
                "张三",
                null,
                new Address("文三路 90 号", null, "杭州市", "浙江省", "310000", "CN", "西湖区", "330106"),
                "13900000000",
                null,
                true);
    }

    @Override
    protected Currency postageCurrency() {
        return Currency.getInstance("CNY");
    }

    @Override
    protected boolean purchasesAreIdempotent() {
        return true;
    }

    @Override
    protected Response respond(Request request, Scenario scenario) {
        String type = KdniaoCodec.parseForm(request.body().getBytes(StandardCharsets.UTF_8))
                .getOrDefault("RequestType", "");
        return switch (scenario) {
            case OK -> "1007".equals(type) ? Response.json(ORDERED) : result(true, "100");
            case INSUFFICIENT_BALANCE -> result(false, "207");
            case ADDRESS_INVALID -> result(false, "202");
            case CARRIER_REJECTED -> result(false, "219");
            case NOT_FOUND -> result(false, "105");
            case BAD_REQUEST -> result(false, "101");
            case AUTH_FAILED -> result(false, "104");
            case RATE_LIMITED -> Response.json(429, "{}");
            case SERVER_ERROR -> Response.json(500, "{}");
        };
    }

    private static Response result(boolean success, String code) {
        return Response.json("{\"EBusinessID\":\"1237100\",\"Success\":" + success + ",\"ResultCode\":\"" + code
                + "\",\"Reason\":\"tck\"}");
    }

    @Override
    protected WebhookRequest webhook(boolean validSignature) {
        return push(KdniaoFixtures.PUSH, validSignature ? API_KEY : "wrong");
    }

    static WebhookRequest push(String requestData, String key) {
        String body = "RequestData=" + URLEncoder.encode(requestData, StandardCharsets.UTF_8) + "&DataSign="
                + URLEncoder.encode(KdniaoCodec.sign(requestData, key), StandardCharsets.UTF_8) + "&RequestType=101";
        return new WebhookRequest(
                Map.of("content-type", "application/x-www-form-urlencoded"), body.getBytes(StandardCharsets.UTF_8));
    }
}
