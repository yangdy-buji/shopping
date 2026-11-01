package com.yuanyuan.channel.tax.infrastructure;

import static com.yuanyuan.channel.tax.TaxFixtures.DENVER;
import static com.yuanyuan.channel.tax.TaxFixtures.caGroup;
import static com.yuanyuan.channel.tax.TaxFixtures.request;
import static com.yuanyuan.channel.tax.TaxFixtures.resource;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.yuanyuan.channel.tax.api.TaxProvider.GroupTax;
import com.yuanyuan.common.Money;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.RequestMatcher;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

/** 用按 Stripe API 响应结构编写的样本（src/test/resources/stripe）验证请求组装、逐行映射、对账、重试与错误分类。 */
class StripeTaxClientTest {

    MockRestServiceServer server;
    StripeTaxClient client;
    final List<String> bodies = new ArrayList<>();

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://stripe.test");
        server = MockRestServiceServer.bindTo(builder).build();
        client = new StripeTaxClient(builder.build(), JsonMapper.builder().build(), 1);
    }

    RequestMatcher captureBody() {
        return req ->
                bodies.add(URLDecoder.decode(((MockClientHttpRequest) req).getBodyAsString(), StandardCharsets.UTF_8));
    }

    @Test
    void calculateMapsLinesShippingTaxAndExpiry() {
        server.expect(requestTo("https://stripe.test/v1/tax/calculations"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(captureBody())
                .andRespond(withSuccess(resource("calculation-group-ca.json"), MediaType.APPLICATION_JSON));

        GroupTax gt = client.calculate(request(DENVER, caGroup()), caGroup());

        assertThat(gt.calculationId()).isEqualTo("taxcalc_1QCAgroup");
        assertThat(gt.taxByLine())
                .containsExactly(Map.entry("A", Money.usd("7.06")), Map.entry("B", Money.usd("2.65")));
        assertThat(gt.freightTax()).isEqualTo(Money.usd("0.14"));
        assertThat(gt.estimated()).isFalse();
        assertThat(gt.regulatoryFees()).isEmpty();
        assertThat(gt.expiresAt()).isEqualTo(Instant.ofEpochSecond(1795000000));
        String body = bodies.getFirst();
        assertThat(body)
                .contains("currency=usd")
                .contains("line_items[0][amount]=7428")
                .contains("line_items[1][amount]=2786") // 30.00 − 2.14
                .contains("line_items[1][quantity]=2")
                .contains("line_items[0][tax_behavior]=exclusive")
                .contains("customer_details[address][state]=CO")
                .contains("customer_details[address_source]=shipping")
                .contains("ship_from_details[address][postal_code]=91761")
                .contains("shipping_cost[amount]=650")
                .contains("expand[]=line_items")
                .doesNotContain("line2");
        server.verify();
    }

    @Test
    void mismatchedReferencesOrTotalsAreInconsistent() {
        server.expect(requestTo("https://stripe.test/v1/tax/calculations"))
                .andRespond(withSuccess(
                        resource("calculation-group-ca.json")
                                .replace("\"reference\": \"B\"", "\"reference\": \"Pizza\""),
                        MediaType.APPLICATION_JSON));
        assertThatThrownBy(() -> client.calculate(request(DENVER, caGroup()), caGroup()))
                .isInstanceOfSatisfying(StripeApiException.class, e -> {
                    assertThat(e.unavailable()).isTrue();
                    assertThat(e.type()).isEqualTo("inconsistent_response");
                });

        server.reset();
        server.expect(requestTo("https://stripe.test/v1/tax/calculations"))
                .andRespond(withSuccess(
                        resource("calculation-group-ca.json")
                                .replace("\"tax_amount_exclusive\": 1014", "\"tax_amount_exclusive\": 1000"),
                        MediaType.APPLICATION_JSON));
        assertThatThrownBy(() -> client.calculate(request(DENVER, caGroup()), caGroup()))
                .isInstanceOf(StripeApiException.class)
                .hasMessageContaining("tax total mismatch");
    }

    @Test
    void retriesOnceOnServerErrorThenSucceeds() {
        server.expect(requestTo("https://stripe.test/v1/tax/calculations")).andRespond(withServerError());
        server.expect(requestTo("https://stripe.test/v1/tax/calculations"))
                .andRespond(withSuccess(resource("calculation-group-ca.json"), MediaType.APPLICATION_JSON));
        assertThat(client.calculate(request(DENVER, caGroup()), caGroup()).calculationId())
                .isEqualTo("taxcalc_1QCAgroup");
        server.verify();
    }

    @Test
    void givesUpAfterRetryAndClassifiesErrors() {
        server.expect(requestTo("https://stripe.test/v1/tax/calculations"))
                .andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS));
        server.expect(requestTo("https://stripe.test/v1/tax/calculations"))
                .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE).body("<html>bad gateway</html>"));
        assertThatThrownBy(() -> client.calculate(request(DENVER, caGroup()), caGroup()))
                .isInstanceOfSatisfying(StripeApiException.class, e -> {
                    assertThat(e.status()).isEqualTo(503);
                    assertThat(e.unavailable()).isTrue();
                    assertThat(e.code()).isNull();
                });

        // 地址无法定位：不重试，归类为地址无效
        server.reset();
        server.expect(requestTo("https://stripe.test/v1/tax/calculations"))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(
                                "{\"error\":{\"type\":\"invalid_request_error\",\"code\":\"customer_tax_location_invalid\","
                                        + "\"message\":\"bad\"}}"));
        assertThatThrownBy(() -> client.calculate(request(DENVER, caGroup()), caGroup()))
                .isInstanceOfSatisfying(StripeApiException.class, e -> {
                    assertThat(e.addressInvalid()).isTrue();
                    assertThat(e.unavailable()).isFalse();
                    assertThat(e.resourceMissing()).isFalse();
                });
        server.verify();

        // 鉴权失败：视为不可用但不重试
        server.reset();
        server.expect(requestTo("https://stripe.test/v1/tax/calculations"))
                .andRespond(withStatus(HttpStatus.UNAUTHORIZED));
        assertThatThrownBy(() -> client.calculate(request(DENVER, caGroup()), caGroup()))
                .isInstanceOfSatisfying(
                        StripeApiException.class,
                        e -> assertThat(e.unavailable()).isTrue());
        server.verify();
    }

    @Test
    void createTransactionPagesLineItemsAndSendsIdempotencyKey() {
        server.expect(requestTo("https://stripe.test/v1/tax/transactions/create_from_calculation"))
                .andExpect(header("Idempotency-Key", "commit-taxcalc_1"))
                .andExpect(captureBody())
                .andRespond(withSuccess(resource("transaction.json"), MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://stripe.test/v1/tax/transactions/tax_1QTxn/line_items?limit=100"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(resource("transaction-line-items-page1.json"), MediaType.APPLICATION_JSON));
        server.expect(
                        requestTo(
                                "https://stripe.test/v1/tax/transactions/tax_1QTxn/line_items?limit=100&starting_after=tax_li_A"))
                .andRespond(withSuccess(resource("transaction-line-items-page2.json"), MediaType.APPLICATION_JSON));

        StripeTaxClient.Transaction txn = client.createTransaction("taxcalc_1", "S100");

        assertThat(txn.id()).isEqualTo("tax_1QTxn");
        assertThat(txn.lines())
                .extracting(StripeTaxClient.TransactionLine::reference)
                .containsExactly("A", "B");
        assertThat(txn.lines().get(1).amountTax()).isEqualTo(Money.usd("2.65"));
        assertThat(txn.shippingAmount()).isEqualTo(Money.usd("6.50"));
        assertThat(txn.shippingTax()).isEqualTo(Money.usd("0.14"));
        assertThat(bodies.getFirst()).contains("calculation=taxcalc_1").contains("reference=S100");
        server.verify();
    }

    @Test
    void createReversalPartialAndFull() {
        server.expect(requestTo("https://stripe.test/v1/tax/transactions/create_reversal"))
                .andExpect(header("Idempotency-Key", "reverse-R1"))
                .andExpect(captureBody())
                .andRespond(withSuccess("{\"id\":\"tax_rev1\"}", MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://stripe.test/v1/tax/transactions/create_reversal"))
                .andExpect(captureBody())
                .andRespond(withSuccess("{\"id\":\"tax_rev2\"}", MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://stripe.test/v1/tax/transactions/create_reversal"))
                .andExpect(captureBody())
                .andRespond(withSuccess("{\"id\":\"tax_rev3\"}", MediaType.APPLICATION_JSON));

        assertThat(client.createReversal(
                        "tax_1",
                        "R1",
                        false,
                        List.of(new StripeTaxClient.ReversalLine(
                                "tax_li_B", "B", Money.usd("13.93"), Money.usd("1.32"))),
                        Money.usd("6.50"),
                        Money.usd("0.14")))
                .isEqualTo("tax_rev1");
        assertThat(client.createReversal("tax_1", "R2", true, List.of(), Money.zero(), Money.zero()))
                .isEqualTo("tax_rev2");
        assertThat(client.createReversal(
                        "tax_1",
                        "R3",
                        false,
                        List.of(new StripeTaxClient.ReversalLine("tax_li_A", "A", Money.usd("1.00"), Money.zero())),
                        Money.zero(),
                        Money.zero()))
                .isEqualTo("tax_rev3");
        assertThat(bodies.get(0))
                .contains("mode=partial")
                .contains("original_transaction=tax_1")
                .contains("line_items[0][original_line_item]=tax_li_B")
                .contains("line_items[0][amount]=-1393")
                .contains("line_items[0][amount_tax]=-132")
                .contains("shipping_cost[amount]=-650")
                .contains("shipping_cost[amount_tax]=-14");
        assertThat(bodies.get(1)).contains("mode=full").doesNotContain("line_items");
        assertThat(bodies.get(2)).doesNotContain("shipping_cost");
        server.verify();
    }
}
