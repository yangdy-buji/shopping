package com.yuanyuan.plugin.invoicenuonuo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.yuanyuan.common.Money;
import com.yuanyuan.spi.BizContext;
import com.yuanyuan.spi.CallBudget;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.ConnectionRef;
import com.yuanyuan.spi.Deadline;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.invoice.InvoiceIssueRequest;
import com.yuanyuan.spi.invoice.InvoiceKind;
import com.yuanyuan.spi.invoice.InvoiceLine;
import com.yuanyuan.spi.invoice.InvoiceResult;
import com.yuanyuan.spi.invoice.InvoiceStatus;
import com.yuanyuan.spi.invoice.InvoiceSubmission;
import com.yuanyuan.spi.invoice.InvoiceTitle;
import com.yuanyuan.spi.tck.invoice.InvoiceProviderTck;
import com.yuanyuan.spi.tck.payment.TckCallContexts;
import com.yuanyuan.spi.tck.tax.TaxStubServer;
import com.yuanyuan.spi.tck.tax.TaxStubServer.Request;
import java.math.BigDecimal;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Currency;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** 诺诺接入包的报文与流程（中国站 C3-4b，cn-#38）。 */
class NuonuoFlowTest {

    static final Currency CNY = Currency.getInstance("CNY");

    final TaxStubServer server = new TaxStubServer();
    final TckCallContexts.MapTokenCache tokens = new TckCallContexts.MapTokenCache();
    final NuonuoInvoiceProvider provider = new NuonuoInvoiceProvider();

    @AfterEach
    void stop() {
        server.close();
    }

    CallContext ctx(Map<String, String> extra) {
        Clock clock = Clock.systemUTC();
        Map<String, String> settings =
                new java.util.HashMap<>(NuonuoStubs.settings(server.baseUrl(), Duration.ofSeconds(5)));
        settings.putAll(extra);
        Map<String, String> creds = NuonuoStubs.credentials();
        return new CallContext(
                BizContext.of("vsshop.2c"),
                new ConnectionRef("nuonuo-main", "", ConnectionRef.Environment.SANDBOX),
                name -> Optional.ofNullable(creds.get(name)),
                tokens,
                CallBudget.unlimited(),
                settings,
                Deadline.after(clock, Duration.ofMinutes(1)),
                clock);
    }

    static InvoiceIssueRequest personal(String no) {
        return new InvoiceIssueRequest(
                no,
                InvoiceKind.DIGITAL_ORDINARY,
                InvoiceTitle.personal("个人", "13900007777", "buyer@example.cn"),
                List.of(new InvoiceLine(
                        "保温杯",
                        "1070101010100000000",
                        "500ml",
                        "个",
                        new BigDecimal("3"),
                        Money.of("100.00", CNY),
                        new BigDecimal("0.13"),
                        Money.of("11.50", CNY))),
                "订单 P1",
                Instant.parse("2026-12-03T02:00:00Z"));
    }

    @Test
    void signatureMatchesTheThirdPartySdkVector() {
        // 与两份第三方 SDK 的算法一致（官方原文未确认，沙箱联调前以诺诺返回为准，cn-#38）
        assertThat(NuonuoCodec.sign("secret", "app", "a".repeat(32), "12345678", 1_700_000_000L, "{\"name\":\"中文\"}"))
                .isEqualTo("4BzcKzrcoqxPis0W/W3X2ae0uIo=");
    }

    @Test
    void issueSendsSignedRequestWithPlatformAmounts() {
        server.respondWith(r -> NuonuoStubs.respond(r, InvoiceProviderTck.Scenario.OK));
        InvoiceSubmission s = provider.invoices().issue(ctx(Map.of()), personal("INV-P1-1"));
        assertThat(s).isEqualTo(new InvoiceSubmission.Accepted("INV-P1-1", InvoiceProviderTck.SERIAL));

        Request token = server.requests().getFirst();
        assertThat(token.pathOnly()).endsWith("/accessToken");
        assertThat(URLDecoder.decode(token.body(), StandardCharsets.UTF_8))
                .contains("client_id=" + NuonuoStubs.APP_KEY)
                .contains("grant_type=client_credentials");

        Request issue = server.requests().get(1);
        assertThat(issue.header("method")).isEqualTo(NuonuoInvoiceProvider.ISSUE);
        assertThat(issue.header("accessToken")).isEqualTo("tok-123");
        assertThat(issue.header("userTax")).isEqualTo(NuonuoStubs.SELLER);
        Map<String, String> q = query(issue.path());
        assertThat(q.get("senid")).matches("[0-9a-f]{32}");
        assertThat(q.get("nonce")).matches("\\d{8}");
        assertThat(q.get("appkey")).isEqualTo(NuonuoStubs.APP_KEY);
        assertThat(issue.header("X-Nuonuo-Sign"))
                .isEqualTo(NuonuoCodec.sign(
                        NuonuoStubs.APP_SECRET,
                        NuonuoStubs.APP_KEY,
                        q.get("senid"),
                        q.get("nonce"),
                        Long.parseLong(q.get("timestamp")),
                        issue.body()));

        JsonNode order = NuonuoInvoiceProvider.JSON.readTree(issue.body()).path("order");
        assertThat(order.path("orderNo").asString()).isEqualTo("INV-P1-1");
        assertThat(order.path("salerTaxNum").asString()).isEqualTo(NuonuoStubs.SELLER);
        assertThat(order.path("invoiceLine").asString()).isEqualTo("pc");
        assertThat(order.path("invoiceDate").asString()).isEqualTo("2026-12-03 10:00:00");
        assertThat(order.path("naturalPersonFlag").asString()).isEqualTo("1");
        assertThat(order.path("pushMode").asString()).as("mobile and email").isEqualTo("2");
        assertThat(order.has("buyerTaxNum")).isFalse();
        JsonNode d = order.path("invoiceDetail").path(0);
        assertThat(d.path("withTaxFlag").asString()).isEqualTo("1");
        assertThat(d.path("price").asString()).isEqualTo("33.33333333");
        assertThat(d.path("num").asString()).isEqualTo("3");
        assertThat(d.path("taxRate").asString()).isEqualTo("0.13");
        assertThat(d.path("tax").asString()).isEqualTo("11.50");
        assertThat(d.path("taxExcludedAmount").asString()).isEqualTo("88.50");
        assertThat(d.path("taxIncludedAmount").asString()).isEqualTo("100.00");
    }

    @Test
    void tokenIsFetchedOnceAndDroppedOnAuthErrors() {
        server.respondWith(r -> NuonuoStubs.respond(r, InvoiceProviderTck.Scenario.OK));
        provider.invoices().issue(ctx(Map.of()), personal("INV-T-1"));
        provider.invoices().query(ctx(Map.of()), "INV-T-1");
        assertThat(server.requests().stream().filter(NuonuoStubs::isToken)).hasSize(1);

        server.clear();
        server.respondWith(r -> NuonuoStubs.isToken(r) ? NuonuoStubs.token() : NuonuoStubs.error("070301", "token失效"));
        SpiException e = catchThrowableOfType(
                SpiException.class, () -> provider.invoices().query(ctx(Map.of()), "INV-T-1"));
        assertThat(e.kind()).isEqualTo(SpiException.Kind.AUTH_FAILED);
        assertThat(server.requests().stream().filter(NuonuoStubs::isToken))
                .as("cached token used")
                .isEmpty();

        server.clear();
        server.respondWith(r -> NuonuoStubs.respond(r, InvoiceProviderTck.Scenario.OK));
        provider.invoices().query(ctx(Map.of()), "INV-T-1");
        assertThat(server.requests().stream().filter(NuonuoStubs::isToken))
                .as("token fetched again after the auth error")
                .hasSize(1);
    }

    @Test
    void queryMapsIssuedInvoice() {
        server.respondWith(r -> NuonuoStubs.respond(r, InvoiceProviderTck.Scenario.OK));
        InvoiceResult r = provider.invoices().query(ctx(Map.of()), "INV-Q-1").orElseThrow();
        assertThat(r.status()).isEqualTo(InvoiceStatus.ISSUED);
        assertThat(r.providerSerialNo()).isEqualTo(InvoiceProviderTck.SERIAL);
        assertThat(r.invoiceNo()).isEqualTo(InvoiceProviderTck.INVOICE_NO);
        assertThat(r.issuedAt()).isEqualTo(Instant.ofEpochMilli(1764727200000L));
        assertThat(r.total()).isEqualTo(Money.of("110.90", CNY));
        assertThat(r.pdfUrl()).startsWith("https://");
        JsonNode body =
                NuonuoInvoiceProvider.JSON.readTree(server.requests().get(1).body());
        assertThat(body.path("orderNos").path(0).asString()).isEqualTo("INV-Q-1");
    }

    @Test
    void statusCodesMapToContractStatuses() {
        for (var c : Map.of(
                        "2", InvoiceStatus.ISSUED,
                        "20", InvoiceStatus.PROCESSING,
                        "21", InvoiceStatus.PROCESSING,
                        "22", InvoiceStatus.FAILED,
                        "24", InvoiceStatus.FAILED,
                        "3", InvoiceStatus.VOIDED,
                        "31", InvoiceStatus.VOIDED)
                .entrySet()) {
            JsonNode item = NuonuoInvoiceProvider.JSON.readTree(
                    "{\"serialNo\":\"S\",\"status\":\"" + c.getKey() + "\",\"invoiceNo\":\"123\"}");
            assertThat(NuonuoInvoiceProvider.result("R1", item).status())
                    .as(c.getKey())
                    .isEqualTo(c.getValue());
        }
        JsonNode noNumber = NuonuoInvoiceProvider.JSON.readTree("{\"serialNo\":\"S\",\"status\":\"2\"}");
        assertThat(NuonuoInvoiceProvider.result("R1", noNumber).status())
                .as("issued without a number yet")
                .isEqualTo(InvoiceStatus.PROCESSING);
    }

    @Test
    void companySpecialInvoiceAndRejectionReasons() {
        server.respondWith(r -> NuonuoStubs.respond(r, InvoiceProviderTck.Scenario.OK));
        InvoiceIssueRequest special = new InvoiceIssueRequest(
                "INV-S-1",
                InvoiceKind.DIGITAL_SPECIAL,
                new InvoiceTitle(
                        InvoiceTitle.Type.COMPANY,
                        "某某科技有限公司",
                        "91330100MA2TEST123",
                        "杭州市某路 1 号",
                        "0571-1234567",
                        "某银行杭州分行",
                        "6222000000000000",
                        null,
                        null),
                personal("X").lines(),
                null,
                Instant.parse("2026-12-03T02:00:00Z"));
        provider.invoices().issue(ctx(Map.of("push-mode", "-1")), special);
        JsonNode order = NuonuoInvoiceProvider.JSON
                .readTree(server.requests().get(1).body())
                .path("order");
        assertThat(order.path("invoiceLine").asString()).isEqualTo("bs");
        assertThat(order.path("buyerTaxNum").asString()).isEqualTo("91330100MA2TEST123");
        assertThat(order.path("buyerAccount").asString()).isEqualTo("某银行杭州分行 6222000000000000");
        assertThat(order.path("naturalPersonFlag").asString()).isEqualTo("0");
        assertThat(order.path("pushMode").asString()).isEqualTo("-1");

        assertThat(NuonuoCodec.reasonOf("开票额度不足")).isEqualTo("QUOTA_EXCEEDED");
        assertThat(NuonuoCodec.reasonOf("商品编码不存在")).isEqualTo("LINE_INVALID");
        assertThat(NuonuoCodec.reasonOf("销方税号未授权")).isEqualTo("SELLER_INVALID");
        assertThat(NuonuoCodec.reasonOf("其他")).isEqualTo("OTHER");
    }

    @Test
    void readTimeoutOnIssueIsUnknownAndOnQueryRetryable() {
        server.respondWith(r -> NuonuoStubs.isToken(r)
                ? NuonuoStubs.token()
                : NuonuoStubs.respond(r, InvoiceProviderTck.Scenario.OK).delayed(Duration.ofMillis(1200)));
        CallContext slow = ctx(Map.of("read-timeout-ms", "300"));
        assertThat(catchThrowableOfType(
                                SpiException.class, () -> provider.invoices().issue(slow, personal("INV-U-1")))
                        .kind())
                .isEqualTo(SpiException.Kind.UNKNOWN_OUTCOME);
        assertThat(catchThrowableOfType(
                                SpiException.class, () -> provider.invoices().query(slow, "INV-U-1"))
                        .kind())
                .isEqualTo(SpiException.Kind.RETRYABLE);
    }

    private static Map<String, String> query(String path) {
        Map<String, String> out = new java.util.HashMap<>();
        for (String kv : path.substring(path.indexOf('?') + 1).split("&")) {
            int i = kv.indexOf('=');
            out.put(kv.substring(0, i), URLDecoder.decode(kv.substring(i + 1), StandardCharsets.UTF_8));
        }
        return out;
    }
}
