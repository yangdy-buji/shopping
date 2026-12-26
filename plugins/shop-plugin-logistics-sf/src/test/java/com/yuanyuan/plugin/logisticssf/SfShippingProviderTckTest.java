package com.yuanyuan.plugin.logisticssf;

import com.yuanyuan.spi.Address;
import com.yuanyuan.spi.logistics.ShippingParty;
import com.yuanyuan.spi.logistics.WebhookRequest;
import com.yuanyuan.spi.tck.logistics.ShippingProviderTck;
import com.yuanyuan.spi.tck.tax.TaxStubServer.Request;
import com.yuanyuan.spi.tck.tax.TaxStubServer.Response;
import java.time.Duration;
import java.util.Currency;
import java.util.Map;

/** 顺丰接入包的物流 TCK（cn-#126）：录制服务器按 serviceCode 应答顺丰形状的报文。 */
class SfShippingProviderTckTest extends ShippingProviderTck {

    private static final String KEY = "tck-push-key-0123456789abcdef";

    @Override
    protected Map<String, String> settings(String baseUrl, Duration timeout) {
        String ms = String.valueOf(timeout.toMillis());
        return Map.of(
                "base-url",
                baseUrl + "/std/service",
                "read-timeout-ms",
                ms,
                "cost-timeout-ms",
                ms,
                "api-timeout-ms",
                ms);
    }

    @Override
    protected Map<String, String> credentials() {
        return Map.of(
                "partnerId", "TCKPARTNER", "checkWord", "tck-check-word", "monthlyCard", "TCKCARD", "pushToken", KEY);
    }

    @Override
    protected ShippingParty sender() {
        return new ShippingParty(
                "仓库发货组",
                null,
                new Address("观澜大道 1 号", null, "深圳市", "广东省", "518000", "CN", "龙华区", "440309"),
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
    protected boolean hasPrepaidBalance() {
        return false;
    }

    @Override
    protected boolean confirmsPushesByQuery() {
        return true;
    }

    @Override
    protected Response respond(Request request, Scenario scenario) {
        return switch (scenario) {
            case OK ->
                SfFixtures.ok(
                        request.body().contains(SfShippingProvider.WAYBILL_FEE)
                                ? SfFixtures.FEES
                                : request.body().contains(SfLabels.CREATE)
                                        ? SfFixtures.order(2, null)
                                        : request.body().contains(SfTracking.ROUTES)
                                                ? SfFixtures.ROUTES
                                                : SfFixtures.TIMES);
            case NOT_FOUND -> SfFixtures.ok(SfFixtures.error("8148"));
            case BAD_REQUEST -> SfFixtures.gateway("A1001");
            case AUTH_FAILED -> SfFixtures.gateway("A1006");
            case RATE_LIMITED -> SfFixtures.gateway("A1005");
            case SERVER_ERROR -> Response.json(500, "{}");
            case ADDRESS_INVALID -> SfFixtures.ok(SfFixtures.order(3, "1"));
            case INSUFFICIENT_BALANCE, CARRIER_REJECTED -> SfFixtures.ok(SfFixtures.error("20035"));
        };
    }

    @Override
    protected WebhookRequest webhook(boolean validSignature) {
        return new WebhookRequest(
                Map.of(WebhookRequest.PATH_TOKEN, validSignature ? KEY : KEY + "x"),
                SfFixtures.push(SfFixtures.WAYBILL, "DL1-1-abc"));
    }
}
