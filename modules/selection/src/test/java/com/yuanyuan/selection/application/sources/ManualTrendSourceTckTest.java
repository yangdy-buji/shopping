package com.yuanyuan.selection.application.sources;

import static org.assertj.core.api.Assertions.assertThat;

import com.yuanyuan.spi.CallBudget;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.tck.trend.TrendSourceBehaviorTck;
import com.yuanyuan.spi.trend.InboundPayload;
import com.yuanyuan.spi.trend.SignalKind;
import com.yuanyuan.spi.trend.TrendSignal;
import com.yuanyuan.spi.trend.TrendSourceProvider;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** 人工来源（平台默认提供方）通过热度来源 TCK 的行为用例，外加 CSV 解析细节。 */
class ManualTrendSourceTckTest implements TrendSourceBehaviorTck {

    static final String CSV = """
            keyword,link,note
            neck fan,https://www.example.com/neck-fan,"seen on tiktok, 3 creators"
            Heated Vest,,
            "pet fountain",http://insecure.example.com/x,
            ,,
            mail me a@b.io,https://x.example.com,
            neck fan,https://www.example.com/neck-fan,duplicate row
            """;

    final ManualTrendSource source = new ManualTrendSource();

    @Override
    public TrendSourceProvider trendProvider() {
        return source;
    }

    @Override
    public CallContext trendContext(CallBudget budget) {
        return PlatformContexts.of(ManualTrendSource.CODE, Map.of(), budget, Clock.systemUTC());
    }

    @Override
    public boolean simulate(Scenario scenario) {
        return scenario == Scenario.OK;
    }

    @Override
    public Optional<InboundPayload> samplePayload() {
        return Optional.of(new InboundPayload(InboundPayload.CSV, CSV, NOW));
    }

    @Test
    void csvRowsAreParsedDedupedAndScreened() {
        List<TrendSignal> out = source.inbound()
                .orElseThrow()
                .parse(trendContext(CallBudget.unlimited()), samplePayload().orElseThrow());
        assertThat(out).extracting(TrendSignal::subject).containsExactly("neck fan", "Heated Vest");
        assertThat(out.get(0).kind()).isEqualTo(SignalKind.PRODUCT_MENTION);
        assertThat(out.get(0).evidence().getFirst().excerpt()).isEqualTo("seen on tiktok, 3 creators");
        assertThat(out.get(1).kind()).isEqualTo(SignalKind.KEYWORD);
        assertThat(source.lastRows()).isEqualTo(5);
        assertThat(source.lastRejected()).as("http link and email keyword").isEqualTo(2);
        assertThat(out.get(0).dedupKey()).startsWith("man|").hasSize(4 + 64);
    }
}
