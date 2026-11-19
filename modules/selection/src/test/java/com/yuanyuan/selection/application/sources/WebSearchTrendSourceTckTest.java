package com.yuanyuan.selection.application.sources;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.yuanyuan.agent.api.AgentError;
import com.yuanyuan.agent.api.AiCallCommand;
import com.yuanyuan.agent.api.AiCallResult;
import com.yuanyuan.agent.api.AiCitation;
import com.yuanyuan.agent.api.AiCompletionApi;
import com.yuanyuan.agent.api.AiOutcome;
import com.yuanyuan.common.BizException;
import com.yuanyuan.selection.application.SelectionSettings;
import com.yuanyuan.spi.CallBudget;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.tck.trend.TrendSourceBehaviorTck;
import com.yuanyuan.spi.trend.DiscoverQuery;
import com.yuanyuan.spi.trend.TrendSignal;
import com.yuanyuan.spi.trend.TrendSourceProvider;
import java.math.BigDecimal;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

/**
 * 网页搜索来源（平台默认提供方）通过热度来源 TCK 的行为用例：「外部服务」是 AI 网关的替身，一次 AI 调用算一次外部请求；网关错误换成契约分类
 * （不可用 → RETRYABLE；网关不区分限流与鉴权，对应场景跳过）。
 */
class WebSearchTrendSourceTckTest implements TrendSourceBehaviorTck {

    static final String DISCOVER = """
            {"items":[{"subject":"neck fan","kind":"PRODUCT_MENTION","category":"outdoor","mentions":4,\
            "productTitle":"Bladeless Neck Fan","evidence":[{"url":"https://news.example.com/gifts","title":"Gift guide",\
            "publisher":"News"},{"url":"http://insecure.example.com","title":"x","publisher":"y"}]},\
            {"subject":"heated vest","kind":"KEYWORD","category":"","mentions":2,"productTitle":"","evidence":[]},\
            {"subject":"email me a@b.io","kind":"KEYWORD","category":"","mentions":9,"productTitle":"","evidence":[]}]}""";
    static final String VERIFY = """
            {"results":[{"keyword":"neck fan","mentions":6,"evidence":[{"url":"https://r.example.com/1","title":"t","publisher":"p"}]}]}""";

    final AiCompletionApi ai = mock(AiCompletionApi.class);
    final SelectionSettings settings = mock(SelectionSettings.class);
    final WebSearchTrendSource source = new WebSearchTrendSource(ai, settings);
    final List<AiCallCommand> calls = new ArrayList<>();
    final AtomicReference<Scenario> scenario = new AtomicReference<>(Scenario.OK);

    WebSearchTrendSourceTckTest() {
        when(settings.websearchQueries()).thenReturn(List.of("best gifts 2026", "trending gadgets"));
        when(settings.websearchMaxSearches()).thenReturn(3);
        when(settings.websearchModelTier()).thenReturn("LIGHT");
        when(ai.complete(any())).thenAnswer(inv -> {
            AiCallCommand c = inv.getArgument(0);
            calls.add(c);
            if (scenario.get() == Scenario.SERVER_ERROR) {
                throw new BizException(AgentError.AGT_AI_UNAVAILABLE);
            }
            String text = c.promptCode().equals("trend-verify") ? VERIFY : DISCOVER;
            return new AiCallResult(
                    1,
                    AiOutcome.OK,
                    "claude-haiku-5-5",
                    text,
                    "end_turn",
                    BigDecimal.ONE,
                    List.of(new AiCitation("https://cite.example.com/a", "Cite", "x")),
                    1);
        });
    }

    @Override
    public TrendSourceProvider trendProvider() {
        return source;
    }

    @Override
    public CallContext trendContext(CallBudget budget) {
        return PlatformContexts.of(WebSearchTrendSource.CODE, Map.of(), budget, Clock.systemUTC());
    }

    @Override
    public boolean simulate(Scenario s) {
        if (s == Scenario.RATE_LIMITED || s == Scenario.AUTH_FAILED) {
            return false;
        }
        scenario.set(s);
        return true;
    }

    @Override
    public long externalRequests() {
        return calls.size();
    }

    @Test
    void discoverMapsItemsAndUsesTheGateway() {
        List<TrendSignal> page = source.discover()
                .orElseThrow()
                .discover(trendContext(CallBudget.unlimited()), new DiscoverQuery("US", WEEK, 50), Optional.empty())
                .items();
        assertThat(page).extracting(TrendSignal::subject).containsExactly("neck fan", "heated vest");
        assertThat(page.get(0).evidence()).extracting(e -> e.url()).containsExactly("https://news.example.com/gifts");
        assertThat(page.get(0).product()).isPresent();
        assertThat(page.get(0).rawValue()).isEqualTo(4);
        assertThat(page.get(1).evidence())
                .as("falls back to citations")
                .extracting(e -> e.url())
                .containsExactly("https://cite.example.com/a");
        AiCallCommand cmd = calls.getLast();
        assertThat(cmd.role()).isEqualTo("selector");
        assertThat(cmd.promptCode()).isEqualTo("trend-discover");
        assertThat(cmd.serverTools())
                .singleElement()
                .satisfies(t -> assertThat(t.maxUses()).isEqualTo(3));
        assertThat(cmd.variables()).containsEntry("query", "best gifts 2026").containsKeys("from", "to", "region");
    }

    @Test
    void gatewayErrorsAreClassified() {
        assertThat(WebSearchTrendSource.classify(new BizException(AgentError.AGT_AI_BUDGET_EXHAUSTED))
                        .kind())
                .isEqualTo(SpiException.Kind.QUOTA_EXHAUSTED);
        assertThat(WebSearchTrendSource.classify(new BizException(AgentError.AGT_AI_DISABLED))
                        .kind())
                .isEqualTo(SpiException.Kind.UNSUPPORTED);
        assertThat(WebSearchTrendSource.classify(new BizException(AgentError.AGT_PII_IN_PROMPT))
                        .kind())
                .isEqualTo(SpiException.Kind.INVALID_REQUEST);
        org.mockito.Mockito.doReturn(
                        new AiCallResult(2, AiOutcome.INVALID_OUTPUT, "m", "{}", "max_tokens", BigDecimal.ZERO))
                .when(ai)
                .complete(any());
        SpiException e = catchThrowableOfType(
                SpiException.class,
                () -> source.discover()
                        .orElseThrow()
                        .discover(
                                trendContext(CallBudget.unlimited()),
                                new DiscoverQuery("US", WEEK, 50),
                                Optional.empty()));
        assertThat(e.kind()).isEqualTo(SpiException.Kind.RETRYABLE);
    }
}
