package com.yuanyuan.plugin.taxstripe;

import static com.yuanyuan.plugin.taxstripe.StripeTaxFixtures.caGroup;
import static com.yuanyuan.plugin.taxstripe.StripeTaxFixtures.ctx;
import static com.yuanyuan.plugin.taxstripe.StripeTaxFixtures.resource;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.yuanyuan.common.Money;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.HealthStatus;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.tax.TaxCalculation;
import com.yuanyuan.spi.tax.TaxReasons;
import com.yuanyuan.spi.tax.TaxReversalLine;
import com.yuanyuan.spi.tax.TaxReversalRequest;
import com.yuanyuan.spi.tax.TaxTransaction;
import com.yuanyuan.spi.tax.TaxTransactionLine;
import com.yuanyuan.spi.tax.TransactionPort;
import com.yuanyuan.spi.tck.tax.TaxEngineProviderTck;
import com.yuanyuan.spi.tck.tax.TaxStubServer;
import com.yuanyuan.spi.tck.tax.TaxStubServer.Request;
import com.yuanyuan.spi.tck.tax.TaxStubServer.Response;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * 由平台 {@code StripeTaxClientTest} 迁来（平台 SPI 计划 M4「随类迁移、断言不变」）：同一批样本（src/test/resources/stripe）验证请求组装、逐行映射、
 * 对账、重试与错误分类。MockRestServiceServer 只能拦 Spring RestClient，包用 JDK HttpClient，改用录制服务器按顺序应答；
 * 错误分类的断言从旧的 {@code StripeApiException} 状态位改成契约的 {@code SpiException} 分类（对应关系见 platform-spi #823、#825）。
 * 另加原 {@code TaxCircuitBreakerTest} 里与熔断无关的空响应用例与超时用例（熔断本身在运行时，见 app 的 {@code TaxCircuitBreakerTest}）。
 */
class StripeTaxEngineProviderTest {

    TaxStubServer server;
    final Deque<Function<Request, Response>> script = new ArrayDeque<>();
    final StripeTaxEngineProvider provider = new StripeTaxEngineProvider();
    CallContext ctx;

    @BeforeEach
    void setUp() {
        server = new TaxStubServer();
        server.respondWith(r -> {
            Function<Request, Response> next = script.poll();
            return next == null ? Response.json(500, "{\"error\":{\"type\":\"unexpected request\"}}") : next.apply(r);
        });
        ctx = ctx(server.baseUrl());
    }

    @AfterEach
    void tearDown() {
        server.close();
    }

    void expect(Response response) {
        script.add(r -> response);
    }

    String body(int i) {
        return URLDecoder.decode(server.requests().get(i).body(), StandardCharsets.UTF_8);
    }

    @Test
    void calculateMapsLinesShippingTaxAndExpiry() {
        expect(Response.json(resource("calculation-group-ca.json")));

        TaxCalculation gt = provider.calculations().calculate(ctx, caGroup());

        assertThat(gt.calculationId()).isEqualTo("taxcalc_1QCAgroup");
        assertThat(gt.lineTax()).containsExactly(Map.entry("A", Money.usd("7.06")), Map.entry("B", Money.usd("2.65")));
        assertThat(gt.shippingTax()).isEqualTo(Money.usd("0.14"));
        assertThat(gt.expiresAt()).isEqualTo(Instant.ofEpochSecond(1795000000));
        Request req = server.requests().getFirst();
        assertThat(req.method()).isEqualTo("POST");
        assertThat(req.path()).isEqualTo("/v1/tax/calculations");
        assertThat(body(0))
                .contains("currency=usd")
                .contains("line_items[0][amount]=7428")
                .contains("line_items[1][amount]=2786") // 30.00 − 2.14（平台扣好优惠后传应税金额）
                .contains("line_items[1][quantity]=2")
                .contains("line_items[0][tax_behavior]=exclusive")
                .contains("customer_details[address][state]=CO")
                .contains("customer_details[address_source]=shipping")
                .contains("ship_from_details[address][postal_code]=91761")
                .contains("shipping_cost[amount]=650")
                .contains("expand[]=line_items")
                .doesNotContain("line2");
        assertThat(server.requests()).hasSize(1);
    }

    @Test
    void mismatchedReferencesOrTotalsAreInconsistent() {
        expect(Response.json(
                resource("calculation-group-ca.json").replace("\"reference\": \"B\"", "\"reference\": \"Pizza\"")));
        assertThatThrownBy(() -> provider.calculations().calculate(ctx, caGroup()))
                .isInstanceOfSatisfying(SpiException.class, e -> {
                    assertThat(e.kind()).isEqualTo(SpiException.Kind.INVALID_REQUEST);
                    assertThat(e.reasonCode()).contains(TaxReasons.INCONSISTENT_RESPONSE);
                });

        expect(Response.json(resource("calculation-group-ca.json")
                .replace("\"tax_amount_exclusive\": 1014", "\"tax_amount_exclusive\": 1000")));
        assertThatThrownBy(() -> provider.calculations().calculate(ctx, caGroup()))
                .isInstanceOf(SpiException.class)
                .hasMessageContaining("tax total mismatch");
    }

    @Test
    void retriesOnceOnServerErrorThenSucceeds() {
        expect(Response.json(500, "{}"));
        expect(Response.json(resource("calculation-group-ca.json")));
        assertThat(provider.calculations().calculate(ctx, caGroup()).calculationId())
                .isEqualTo("taxcalc_1QCAgroup");
        assertThat(server.requests()).hasSize(2);
    }

    @Test
    void givesUpAfterRetryAndClassifiesErrors() {
        expect(Response.json(429, ""));
        expect(new Response(503, "text/html", "<html>bad gateway</html>", Duration.ZERO));
        assertThatThrownBy(() -> provider.calculations().calculate(ctx, caGroup()))
                .isInstanceOfSatisfying(SpiException.class, e -> {
                    assertThat(e.getMessage()).contains("503");
                    assertThat(e.kind()).isEqualTo(SpiException.Kind.RETRYABLE);
                    assertThat(e.reasonCode()).isEmpty();
                });
        assertThat(server.requests()).hasSize(2);

        // 地址无法定位：不重试，归类为地址无效
        server.clear();
        expect(Response.json(
                400,
                "{\"error\":{\"type\":\"invalid_request_error\",\"code\":\"customer_tax_location_invalid\","
                        + "\"message\":\"bad\"}}"));
        assertThatThrownBy(() -> provider.calculations().calculate(ctx, caGroup()))
                .isInstanceOfSatisfying(SpiException.class, e -> {
                    assertThat(e.kind()).isEqualTo(SpiException.Kind.BUSINESS_REJECTED);
                    assertThat(e.reasonCode()).contains(TaxReasons.ADDRESS_INVALID);
                });
        assertThat(server.requests()).hasSize(1);

        // 鉴权失败：视为不可用但不重试
        server.clear();
        expect(Response.json(401, ""));
        assertThatThrownBy(() -> provider.calculations().calculate(ctx, caGroup()))
                .isInstanceOfSatisfying(
                        SpiException.class, e -> assertThat(e.kind()).isEqualTo(SpiException.Kind.AUTH_FAILED));
        assertThat(server.requests()).hasSize(1);
    }

    @Test
    void createTransactionPagesLineItemsAndSendsIdempotencyKey() {
        expect(Response.json(resource("transaction.json")));
        expect(Response.json(resource("transaction-line-items-page1.json")));
        expect(Response.json(resource("transaction-line-items-page2.json")));

        TaxTransaction txn = provider.transactions()
                .orElseThrow()
                .createFromCalculation(ctx, "taxcalc_1", "S100", "commit-taxcalc_1");

        assertThat(txn.transactionId()).isEqualTo("tax_1QTxn");
        assertThat(txn.lines()).extracting(TaxTransactionLine::lineRef).containsExactly("A", "B");
        assertThat(txn.lines().get(1).taxAmount()).isEqualTo(Money.usd("2.65"));
        assertThat(txn.lines().get(1).providerLineId()).isEqualTo("tax_li_B");
        assertThat(txn.shippingAmount()).isEqualTo(Money.usd("6.50"));
        assertThat(txn.shippingTax()).isEqualTo(Money.usd("0.14"));
        List<Request> sent = server.requests();
        assertThat(sent.get(0).path()).isEqualTo("/v1/tax/transactions/create_from_calculation");
        assertThat(sent.get(0).header("Idempotency-Key")).isEqualTo("commit-taxcalc_1");
        assertThat(body(0)).contains("calculation=taxcalc_1").contains("reference=S100");
        assertThat(sent.get(1).method()).isEqualTo("GET");
        assertThat(sent.get(1).path()).isEqualTo("/v1/tax/transactions/tax_1QTxn/line_items?limit=100");
        assertThat(sent.get(2).path())
                .isEqualTo("/v1/tax/transactions/tax_1QTxn/line_items?limit=100&starting_after=tax_li_A");
        assertThat(sent).hasSize(3);
    }

    @Test
    void lineItemsPagesWithoutTheBreakerPath() {
        expect(Response.json(resource("transaction-line-items-page1.json")));
        expect(Response.json(resource("transaction-line-items-page2.json")));
        assertThat(provider.transactions().orElseThrow().lineItems(ctx, "tax_1QTxn"))
                .extracting(TaxTransactionLine::providerLineId)
                .containsExactly("tax_li_A", "tax_li_B");
    }

    @Test
    void createReversalPartialAndFull() {
        expect(Response.json("{\"id\":\"tax_rev1\"}"));
        expect(Response.json("{\"id\":\"tax_rev2\"}"));
        expect(Response.json("{\"id\":\"tax_rev3\"}"));
        TransactionPort tx = provider.transactions().orElseThrow();

        assertThat(tx.reverse(
                                ctx,
                                new TaxReversalRequest(
                                        "tax_1",
                                        "R1",
                                        "reverse-R1",
                                        false,
                                        List.of(new TaxReversalLine(
                                                "tax_li_B", "B", Money.usd("13.93"), Money.usd("1.32"))),
                                        Money.usd("6.50"),
                                        Money.usd("0.14")))
                        .reversalId())
                .isEqualTo("tax_rev1");
        assertThat(tx.reverse(
                                ctx,
                                new TaxReversalRequest(
                                        "tax_1", "R2", "reverse-R2", true, List.of(), Money.zero(), Money.zero()))
                        .reversalId())
                .isEqualTo("tax_rev2");
        assertThat(tx.reverse(
                                ctx,
                                new TaxReversalRequest(
                                        "tax_1",
                                        "R3",
                                        "reverse-R3",
                                        false,
                                        List.of(new TaxReversalLine("tax_li_A", "A", Money.usd("1.00"), Money.zero())),
                                        Money.zero(),
                                        Money.zero()))
                        .reversalId())
                .isEqualTo("tax_rev3");
        assertThat(server.requests().getFirst().header("Idempotency-Key")).isEqualTo("reverse-R1");
        assertThat(body(0))
                .contains("mode=partial")
                .contains("original_transaction=tax_1")
                .contains("line_items[0][original_line_item]=tax_li_B")
                .contains("line_items[0][amount]=-1393")
                .contains("line_items[0][amount_tax]=-132")
                .contains("shipping_cost[amount]=-650")
                .contains("shipping_cost[amount_tax]=-14");
        assertThat(body(1)).contains("mode=full").doesNotContain("line_items");
        assertThat(body(2)).doesNotContain("shipping_cost");
        assertThat(server.requests()).hasSize(3);
    }

    /** 空响应或非 JSON（原 TaxCircuitBreakerTest#emptyOrNonJsonResponseFallsBackAndDoesNotEscape 的包内一半）：按网络错误重试，用尽后 RETRYABLE。 */
    @Test
    void emptyOrNonJsonResponseIsANetworkErrorAndIsRetried() {
        expect(Response.json(""));
        expect(new Response(200, "text/html", "<html>", Duration.ZERO));
        assertThatThrownBy(() -> provider.calculations().calculate(ctx, caGroup()))
                .isInstanceOfSatisfying(SpiException.class, e -> {
                    assertThat(e.kind()).isEqualTo(SpiException.Kind.RETRYABLE);
                    assertThat(e.getMessage()).contains("malformed_response");
                });
        expect(Response.json("null"));
        expect(Response.json(resource("calculation-group-ca.json")));
        assertThat(provider.calculations().calculate(ctx, caGroup()).calculationId())
                .isEqualTo("taxcalc_1QCAgroup");
        assertThat(server.requests()).hasSize(4);
    }

    /** 超时：重试带同一幂等键，用尽后结果未知（请求可能已到 Stripe）。 */
    @Test
    void timeoutsAreRetriedWithTheSameKeyThenUnknownOutcome() {
        CallContext fast = ctx(server.baseUrl(), "1", "300");
        script.add(r -> Response.json(resource("transaction.json")).delayed(Duration.ofMillis(1200)));
        script.add(r -> Response.json(resource("transaction.json")).delayed(Duration.ofMillis(1200)));
        assertThatThrownBy(() -> provider.transactions()
                        .orElseThrow()
                        .createFromCalculation(fast, "taxcalc_1", "S100", "commit-taxcalc_1"))
                .isInstanceOfSatisfying(
                        SpiException.class, e -> assertThat(e.kind()).isEqualTo(SpiException.Kind.UNKNOWN_OUTCOME));
        assertThat(server.requests())
                .hasSize(2)
                .allSatisfy(r -> assertThat(r.header("Idempotency-Key")).isEqualTo("commit-taxcalc_1"));
    }

    @Test
    void healthFollowsTheApiKeyAndTimeoutSettingParses() {
        assertThat(provider.health(ctx).state()).isEqualTo(HealthStatus.State.UP);
        CallContext noKey = TaxEngineProviderTck.callContext(Map.of(), Map.of("base-url", server.baseUrl()));
        assertThat(provider.health(noKey).state()).isEqualTo(HealthStatus.State.DOWN);
        assertThatThrownBy(() -> provider.calculations().calculate(noKey, caGroup()))
                .isInstanceOfSatisfying(
                        SpiException.class, e -> assertThat(e.kind()).isEqualTo(SpiException.Kind.AUTH_FAILED));
        assertThat(server.requests()).isEmpty();
        assertThat(StripeTaxEngineProvider.timeout(ctx)).isEqualTo(Duration.ofMillis(1500));
        assertThat(StripeTaxEngineProvider.timeout(ctx(server.baseUrl(), "1", "250")))
                .isEqualTo(Duration.ofMillis(250));
    }
}
