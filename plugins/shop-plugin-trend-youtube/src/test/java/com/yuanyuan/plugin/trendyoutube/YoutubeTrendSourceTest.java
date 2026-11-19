package com.yuanyuan.plugin.trendyoutube;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.tck.tax.TaxStubServer;
import com.yuanyuan.spi.tck.trend.CountingBudget;
import com.yuanyuan.spi.tck.trend.TrendSourceBehaviorTck;
import com.yuanyuan.spi.tck.trend.TrendSourceProviderTck;
import com.yuanyuan.spi.trend.MetricType;
import com.yuanyuan.spi.trend.TrendSignal;
import com.yuanyuan.spi.trend.VerifyQuery;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** YouTube 包的细节：请求参数、配额单位、两条信号、证据去个人信息、403 原因的分类、key 不进异常消息。 */
class YoutubeTrendSourceTest {

    @Test
    void verifySendsOfficialParametersAndAcquiresUnits() {
        try (TaxStubServer server = new TaxStubServer()) {
            server.respondWith(YoutubeTrendSourceTckTest::ok);
            CountingBudget budget = CountingBudget.allowing();
            var ctx = TrendSourceProviderTck.callContext(
                    Map.of("apiKey", YoutubeTrendSourceTckTest.KEY),
                    Map.of("base-url", server.baseUrl() + "/youtube/v3"),
                    budget);
            List<TrendSignal> out = new YoutubeTrendSource()
                    .verify()
                    .orElseThrow()
                    .verify(ctx, new VerifyQuery(List.of("neck fan"), "US", TrendSourceBehaviorTck.WEEK));
            assertThat(out).extracting(TrendSignal::metricType).containsExactly(MetricType.COUNT, MetricType.VIEWS);
            assertThat(out.get(0).rawValue()).isEqualTo(120);
            assertThat(out.get(1).rawValue()).isEqualTo(5700);
            assertThat(out.get(0).evidence().getFirst().url()).isEqualTo("https://www.youtube.com/watch?v=vid1");
            assertThat(out.get(0).evidence().get(1).title())
                    .as("title with a phone number is dropped")
                    .isEmpty();
            assertThat(budget.acquires())
                    .extracting(CountingBudget.Acquire::units)
                    .containsExactly(100L, 1L);
            String search = server.requests().getFirst().path();
            assertThat(search)
                    .contains("/youtube/v3/search?")
                    .contains("type=video")
                    .contains("regionCode=US")
                    .contains("q=neck+fan")
                    .contains("publishedAfter=");
        }
    }

    @Test
    void quotaReasonsAndKeyHandling() {
        assertThat(YoutubeTrendSource.classify("search", 403, "quotaExceeded", Optional.empty())
                        .kind())
                .isEqualTo(SpiException.Kind.QUOTA_EXHAUSTED);
        assertThat(YoutubeTrendSource.classify("search", 403, "forbidden", Optional.empty())
                        .kind())
                .isEqualTo(SpiException.Kind.AUTH_FAILED);
        assertThat(YoutubeTrendSource.classify("search", 400, "invalidParameter", Optional.empty())
                        .kind())
                .isEqualTo(SpiException.Kind.INVALID_REQUEST);
        assertThat(YoutubeTrendSource.classify("search", 429, "", Optional.of("4"))
                        .retryAfter())
                .contains(java.time.Duration.ofSeconds(4));
        try (TaxStubServer server = new TaxStubServer()) {
            server.respondWith(r -> YoutubeTrendSourceTckTest.error(503, "backendError"));
            var ctx = TrendSourceProviderTck.callContext(
                    Map.of("apiKey", YoutubeTrendSourceTckTest.KEY),
                    Map.of("base-url", server.baseUrl() + "/youtube/v3"),
                    CountingBudget.allowing());
            SpiException e = org.assertj.core.api.Assertions.catchThrowableOfType(
                    SpiException.class,
                    () -> new YoutubeTrendSource()
                            .series()
                            .orElseThrow()
                            .series(ctx, "neck fan", "US", TrendSourceBehaviorTck.WEEK));
            assertThat(e.kind()).isEqualTo(SpiException.Kind.RETRYABLE);
            assertThat(e.getMessage())
                    .doesNotContain(YoutubeTrendSourceTckTest.KEY)
                    .doesNotContain("http");
        }
    }
}
