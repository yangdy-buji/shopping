package com.yuanyuan.plugin.invoicenuonuo;

import com.yuanyuan.spi.tck.invoice.InvoiceProviderTck;
import com.yuanyuan.spi.tck.tax.TaxStubServer.Request;
import com.yuanyuan.spi.tck.tax.TaxStubServer.Response;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** 诺诺接入包的发票 TCK（中国站 C3-4b，cn-#38）：录制服务器按请求头 method 应答诺诺形状的报文（{@link NuonuoStubs}）。 */
class NuonuoInvoiceProviderTckTest extends InvoiceProviderTck {

    @Override
    protected Map<String, String> settings(String baseUrl, Duration timeout) {
        return NuonuoStubs.settings(baseUrl, timeout);
    }

    @Override
    protected Map<String, String> credentials() {
        return NuonuoStubs.credentials();
    }

    @Override
    protected Response respond(Request request, Scenario scenario) {
        return NuonuoStubs.respond(request, scenario);
    }

    @Override
    protected boolean isTokenRequest(Request request) {
        return NuonuoStubs.isToken(request);
    }

    @Override
    protected List<String> sentLineTaxAmounts(Request issueRequest) {
        List<String> out = new ArrayList<>();
        NuonuoInvoiceProvider.JSON
                .readTree(issueRequest.body())
                .path("order")
                .path("invoiceDetail")
                .forEach(d -> out.add(d.path("tax").asString()));
        return out;
    }
}
