package com.yuanyuan.plugin.instantkdniao;

import com.yuanyuan.spi.tck.instant.InstantProviderTck;
import com.yuanyuan.spi.tck.tax.TaxStubServer.Request;
import com.yuanyuan.spi.tck.tax.TaxStubServer.Response;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;

/** 快递鸟即时配送接入包的 TCK（cn-#170）：录制服务器按 interfaceType 应答（一律 HTTP 200，以 resultCode 区分）。 */
class KdniaoInstantProviderTckTest extends InstantProviderTck {

    static final String CUSTOMER_CODE = "1237100";
    static final String API_KEY = "tck-kdniao-instant-key";

    @Override
    protected Map<String, String> settings(String baseUrl, Duration timeout) {
        return Map.of(
                "base-url",
                baseUrl + "/tcpapi/orderdist",
                "customer-code",
                CUSTOMER_CODE,
                "read-timeout-ms",
                String.valueOf(timeout.toMillis()));
    }

    @Override
    protected Map<String, String> credentials() {
        return Map.of("apiKey", API_KEY);
    }

    @Override
    protected Response respond(Request request, Scenario scenario) {
        String type = KdniaoInstantCodec.parseForm(request.body().getBytes(StandardCharsets.UTF_8))
                .getOrDefault("interfaceType", "");
        return switch (scenario) {
            case OK ->
                switch (type) {
                    case "2201" ->
                        ok(
                                "[{\"kdnPreOrderCode\":\"PRE1\",\"intraCode\":\"SFTC\",\"totalDistance\":2300,\"totalAmount\":13,"
                                        + "\"actualTotalFee\":12.5,\"resultCode\":100},"
                                        + "{\"intraCode\":\"SS\",\"totalAmount\":null,\"resultCode\":2012,\"remark\":\"超出配送距离\"}]");
                    case "2202" -> ok("{\"kdnOrderCode\":\"" + PROVIDER_ORDER_NO + "\"}");
                    case "2203", "2204" -> ok("{\"totalFee\":2,\"feeDetail\":\"\"}");
                    default -> order("201");
                };
            case NO_QUOTE -> result("2007", "无报价");
            case REJECTED -> result("2002", "余额不足，收件人 " + RECEIVER_NAME + " " + RECEIVER_PHONE);
            case DUPLICATE -> result("2004", "订单号重复");
            case PICKED_UP -> "2205".equals(type) ? order("300") : result("2999", "当前状态不可取消");
            case ALREADY_CANCELLED -> "2205".equals(type) ? order("500") : result("2999", "当前状态不可取消");
            case NOT_FOUND -> result("2018", "订单号不存在");
            case AUTH_FAILED -> result("1999", "签名错误");
            case SERVER_ERROR -> Response.json(500, "{}");
        };
    }

    static Response ok(String data) {
        return Response.json("{\"resultCode\":100,\"reason\":\"成功\",\"data\":" + data + "}");
    }

    static Response result(String code, String reason) {
        return Response.json("{\"resultCode\":" + code + ",\"reason\":\"" + reason + "\",\"data\":null}");
    }

    private static Response order(String status) {
        return ok("{\"orderStatus\":" + status + ",\"intraCode\":\"SFTC\",\"courierName\":\"骑手\",\"courierMobile\":\""
                + RIDER_PHONE + "\",\"longitude\":120.01,\"latitude\":30.28,\"lbsType\":2}");
    }

    @Override
    protected byte[] acceptedCallback(boolean validSignature) {
        return push(
                "{\"kdnOrderCode\":\"" + PROVIDER_ORDER_NO + "\",\"orderCode\":\"" + CLIENT_ORDER_NO
                        + "\",\"orderStatus\":201,\"intraCode\":\"SFTC\",\"requestTime\":1798800000000,"
                        + "\"courierInfo\":{\"courierName\":\"骑手\",\"courierMobile\":\"" + RIDER_PHONE
                        + "\",\"lbsType\":2,\"longitude\":120.01,\"latitude\":30.28}}",
                validSignature ? API_KEY : "wrong");
    }

    static byte[] push(String data, String key) {
        return KdniaoInstantCodec.form(CUSTOMER_CODE, "103", data, key).getBytes(StandardCharsets.UTF_8);
    }
}
