package com.yuanyuan.channel.tax.application;

import static com.yuanyuan.channel.tax.TaxFixtures.DENVER;
import static com.yuanyuan.channel.tax.TaxFixtures.caGroup;
import static com.yuanyuan.channel.tax.TaxFixtures.request;
import static com.yuanyuan.channel.tax.TaxFixtures.resource;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.ExpectedCount.times;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.yuanyuan.channel.tax.api.TaxError;
import com.yuanyuan.channel.tax.api.TaxProvider.TaxQuote;
import com.yuanyuan.channel.tax.infrastructure.StripeApiException;
import com.yuanyuan.channel.tax.infrastructure.StripeTaxClient;
import com.yuanyuan.channel.tax.infrastructure.TaxReversalMapper;
import com.yuanyuan.channel.tax.infrastructure.TaxTransactionMapper;
import com.yuanyuan.channel.tax.infrastructure.TaxTransactionRow;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.config.SysConfig;
import com.yuanyuan.common.resilience.ChannelCircuitBreaker;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

/**
 * Stripe Tax 熔断（变更 iteration-5 #450）与空响应（#452）：真实客户端 + 真实选择逻辑。打开后计价走备用税率、不再发请求；半开恢复；
 * 提交结果未知时事件重试带同一幂等键；空响应走降级。
 */
class TaxCircuitBreakerTest {

    static final String CALCULATIONS = "https://stripe.test/v1/tax/calculations";
    static final String COMMIT = "https://stripe.test/v1/tax/transactions/create_from_calculation";

    final Map<String, String> config = new HashMap<>();
    final SysConfig sysConfig = key -> Optional.ofNullable(config.get(key));
    final TaxTransactionMapper txns = mock(TaxTransactionMapper.class);
    final TaxReversalMapper reversals = mock(TaxReversalMapper.class);
    final AtomicLong ids = new AtomicLong(1);
    final JsonMapper json = JsonMapper.builder().build();
    MockRestServiceServer server;

    @BeforeEach
    void config() {
        config.put(TaxSettings.RATES, "{\"CO\":\"2.90\",\"OR\":\"0\"}");
        // 这里只验证熔断本身：关掉计价冷却（#751，见 TaxProviderServiceTest），否则第一次失败后就不再发请求
        config.put(TaxSettings.STRIPE_COOLDOWN, "0");
    }

    StripeTaxClient client(Duration openWait) {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://stripe.test");
        server = MockRestServiceServer.bindTo(builder).build();
        return new StripeTaxClient(
                builder.build(),
                json,
                0,
                StripeTaxClient.breaker(
                        new ChannelCircuitBreaker.Settings(true, Duration.ofMinutes(1), 50f, 4, openWait, 2), null));
    }

    TaxProviderService service(StripeTaxClient client) {
        return new TaxProviderService(
                Optional.of(client),
                new TaxSettings(sysConfig, json),
                (k, c) -> true,
                txns,
                reversals,
                ids::getAndIncrement,
                json,
                Clock.fixed(Instant.parse("2026-11-20T18:00:00Z"), ZoneOffset.UTC));
    }

    @Test
    void openBreakerFallsBackToBackupRatesWithoutCallingStripe() {
        StripeTaxClient client = client(Duration.ofMinutes(5));
        TaxProviderService service = service(client);
        server.expect(times(4), requestTo(CALCULATIONS)).andRespond(withServerError());
        for (int i = 0; i < 4; i++) {
            assertThat(service.quote(request(DENVER, caGroup())).estimated()).isTrue();
        }
        // 第 5、6 次：没有 expect，发出请求就会 AssertionError；打开后不发
        TaxQuote q = service.quote(request(DENVER, caGroup()));
        assertThat(q.estimated()).isTrue();
        assertThat(q.provider()).isEqualTo("FALLBACK");
        assertThat(q.groups().getFirst().calculationId()).isNull();
        assertThat(service.quote(request(DENVER, caGroup())).estimated()).isTrue();
        server.verify();
    }

    @Test
    void recoversThroughHalfOpen() throws Exception {
        StripeTaxClient client = client(Duration.ofMillis(100));
        TaxProviderService service = service(client);
        server.expect(times(4), requestTo(CALCULATIONS)).andRespond(withServerError());
        server.expect(times(2), requestTo(CALCULATIONS))
                .andRespond(withSuccess(resource("calculation-group-ca.json"), MediaType.APPLICATION_JSON));
        for (int i = 0; i < 4; i++) {
            service.quote(request(DENVER, caGroup()));
        }
        Thread.sleep(300);
        assertThat(service.quote(request(DENVER, caGroup())).estimated()).isFalse();
        assertThat(service.quote(request(DENVER, caGroup())).estimated()).isFalse();
        server.verify();
    }

    /** 提交结果未知：事件重试时打开就抛 CHANNEL_TAX_UNAVAILABLE（事件保持未完成），恢复后带同一幂等键，Stripe 只有一笔。 */
    @Test
    void unknownCommitKeepsIdempotencyKeyAndOpenBreakerDefersRetry() throws Exception {
        StripeTaxClient client = client(Duration.ofSeconds(1));
        TaxProviderService service = service(client);
        TaxTransactionRow pending = new TaxTransactionRow();
        pending.id = 7L;
        pending.status = "PENDING";
        pending.version = 0;
        pending.orderNo = "O1";
        when(txns.insertPending(anyLong(), anyString(), anyString(), anyString(), anyString(), any()))
                .thenReturn(1);
        when(txns.selectOne(any())).thenReturn(pending);
        server.expect(times(4), requestTo(COMMIT))
                .andExpect(header("Idempotency-Key", "commit-calc_1"))
                .andRespond(withServerError());
        server.expect(requestTo(COMMIT))
                .andExpect(header("Idempotency-Key", "commit-calc_1"))
                .andRespond(withSuccess(
                        "{\"id\":\"tax_1\",\"line_items\":{\"data\":[],\"has_more\":false},\"shipping_cost\":{\"amount\":0,\"amount_tax\":0}}",
                        MediaType.APPLICATION_JSON));
        for (int i = 0; i < 4; i++) {
            assertThatThrownBy(() -> service.commit("calc_1", "O1"))
                    .extracting(e -> ((BizException) e).code())
                    .isEqualTo(TaxError.CHANNEL_TAX_UNAVAILABLE.code());
        }
        assertThatThrownBy(() -> service.commit("calc_1", "O1"))
                .extracting(e -> ((BizException) e).code())
                .isEqualTo(TaxError.CHANNEL_TAX_UNAVAILABLE.code());
        Thread.sleep(1500);
        service.commit("calc_1", "O1");
        server.verify();
    }

    @Test
    void emptyOrNonJsonResponseFallsBackAndDoesNotEscape() {
        StripeTaxClient client = client(Duration.ofMinutes(5));
        TaxProviderService service = service(client);
        server.expect(requestTo(CALCULATIONS)).andRespond(withSuccess("", MediaType.APPLICATION_JSON));
        server.expect(requestTo(CALCULATIONS)).andRespond(withSuccess("<html>", MediaType.TEXT_HTML));
        server.expect(requestTo(CALCULATIONS)).andRespond(withSuccess("null", MediaType.APPLICATION_JSON));
        for (int i = 0; i < 3; i++) {
            assertThat(service.quote(request(DENVER, caGroup())).estimated()).isTrue();
        }
        server.verify();
    }

    /** 响应对不上不是渠道不可用：不打开，下一次仍然发请求。 */
    @Test
    void inconsistentResponsesDoNotOpen() {
        ChannelCircuitBreaker b = StripeTaxClient.breaker(
                new ChannelCircuitBreaker.Settings(true, Duration.ofMinutes(1), 50f, 4, Duration.ofMinutes(5), 2),
                null);
        for (int i = 0; i < 8; i++) {
            assertThatThrownBy(() -> b.call(() -> {
                        throw new StripeApiException(0, "inconsistent_response", null, "mismatch", null);
                    }))
                    .isInstanceOf(StripeApiException.class);
        }
        assertThat(b.state()).isEqualTo("CLOSED");
        for (int i = 0; i < 8; i++) {
            assertThatThrownBy(() -> b.call(() -> {
                        throw new StripeApiException(400, "invalid_request_error", null, "bad", null);
                    }))
                    .isInstanceOf(StripeApiException.class);
        }
        assertThat(b.state()).isEqualTo("CLOSED");
        for (int i = 0; i < 4; i++) {
            assertThatThrownBy(() -> b.call(() -> {
                        throw new StripeApiException(0, "network", null, "down", null);
                    }))
                    .isInstanceOf(StripeApiException.class);
        }
        // 窗口按失败率算：16 次里 4 次失败仍不到 50%，继续失败到 50% 才打开
        for (int i = 0; i < 12; i++) {
            try {
                b.call(() -> {
                    throw new StripeApiException(0, "network", null, "down", null);
                });
            } catch (StripeApiException e) {
                assertThat(e.status()).isZero();
            }
        }
        assertThat(b.state()).isEqualTo("OPEN");
        assertThatThrownBy(() -> b.call(() -> 1))
                .isInstanceOf(StripeApiException.class)
                .hasMessageContaining("circuit_open");
    }
}
