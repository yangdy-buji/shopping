package com.yuanyuan.plugin.invoicenuonuo;

import com.yuanyuan.spi.tck.invoice.InvoiceProviderTck;
import com.yuanyuan.spi.tck.tax.TaxStubServer.Request;
import com.yuanyuan.spi.tck.tax.TaxStubServer.Response;
import java.time.Duration;
import java.util.Map;

/** 诺诺形状的应答（TCK 与流程测试共用）：换 token 在 {@code /accessToken}，业务接口在 {@code /open/v1/services}，按请求头 method 区分。 */
final class NuonuoStubs {

    static final String APP_KEY = "tckAppKey01";
    static final String APP_SECRET = "tck-app-secret";
    static final String SELLER = "339902999999789113";

    private NuonuoStubs() {}

    static Map<String, String> settings(String baseUrl, Duration timeout) {
        return Map.of(
                "base-url",
                baseUrl + "/open/v1/services",
                "token-url",
                baseUrl + "/accessToken",
                "seller-tax-no",
                SELLER,
                "clerk",
                "开票员",
                "read-timeout-ms",
                String.valueOf(timeout.toMillis()));
    }

    static Map<String, String> credentials() {
        return Map.of("appKey", APP_KEY, "appSecret", APP_SECRET);
    }

    static boolean isToken(Request r) {
        return r.pathOnly().endsWith("/accessToken");
    }

    static Response token() {
        return Response.json("{\"access_token\":\"tok-123\",\"expires_in\":\"86400\"}");
    }

    static Response ok(String result) {
        return Response.json("{\"code\":\"E0000\",\"describe\":\"成功\",\"result\":" + result + "}");
    }

    static Response error(String code, String describe) {
        return Response.json("{\"code\":\"" + code + "\",\"describe\":\"" + describe + "\"}");
    }

    static String issued(String orderNo) {
        return "[{\"serialNo\":\"" + InvoiceProviderTck.SERIAL + "\",\"orderNo\":\"" + orderNo
                + "\",\"status\":\"2\",\"statusMsg\":\"开票完成\",\"allElectronicInvoiceNumber\":\""
                + InvoiceProviderTck.INVOICE_NO + "\",\"invoiceTime\":\"1764727200000\",\"orderAmount\":\"110.90\","
                + "\"pdfUrl\":\"https://invtest.nntest.cn/f/abc.pdf\"}]";
    }

    /** 查询请求里的订单号（请求体 {@code orderNos[0]}）。 */
    static String orderNo(Request r) {
        var n = NuonuoInvoiceProvider.JSON.readTree(r.body());
        return n.path("orderNos").path(0).asString();
    }

    static Response respond(Request r, InvoiceProviderTck.Scenario s) {
        if (isToken(r)) {
            return s == InvoiceProviderTck.Scenario.AUTH_FAILED
                    ? Response.json(400, "{\"error\":\"070304\",\"error_description\":\"client_secret invalid\"}")
                    : token();
        }
        String method = r.header("method");
        boolean query = NuonuoInvoiceProvider.QUERY.equals(method);
        return switch (s) {
            case OK ->
                query ? ok(issued(orderNo(r))) : ok("{\"invoiceSerialNum\":\"" + InvoiceProviderTck.SERIAL + "\"}");
            case PROCESSING ->
                query
                        ? ok("[{\"serialNo\":\"S2\",\"orderNo\":\"" + orderNo(r) + "\",\"status\":\"20\"}]")
                        : ok("{\"invoiceSerialNum\":\"S2\"}");
            case FAILED ->
                query
                        ? ok("[{\"serialNo\":\"S3\",\"orderNo\":\"" + orderNo(r)
                                + "\",\"status\":\"22\",\"failCause\":\"" + InvoiceProviderTck.FAIL_CAUSE + "\"}]")
                        : ok("{\"invoiceSerialNum\":\"S3\"}");
            case NOT_FOUND -> query ? ok("[]") : ok("{\"invoiceSerialNum\":\"S4\"}");
            case DUPLICATE -> query ? ok(issued(orderNo(r))) : error("E9106", "订单编号重复");
            case REJECTED ->
                error("E9101", "购方税号" + InvoiceProviderTck.BUYER_TAX_NO + "（" + InvoiceProviderTck.BUYER_NAME + "）不合法");
            case AUTH_FAILED -> error("070301", "签名错误");
            case SERVER_ERROR -> Response.json(502, "{\"message\":\"bad gateway\"}");
        };
    }
}
