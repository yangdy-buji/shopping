package com.yuanyuan.testplugin.trendmemory;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.HealthStatus;
import com.yuanyuan.spi.ProviderDescriptor;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.trend.ComplianceClass;
import com.yuanyuan.spi.trend.DiscoverPort;
import com.yuanyuan.spi.trend.DiscoverQuery;
import com.yuanyuan.spi.trend.Evidence;
import com.yuanyuan.spi.trend.MetricType;
import com.yuanyuan.spi.trend.Page;
import com.yuanyuan.spi.trend.ProductHint;
import com.yuanyuan.spi.trend.QuotaModel;
import com.yuanyuan.spi.trend.SeriesPort;
import com.yuanyuan.spi.trend.SignalKind;
import com.yuanyuan.spi.trend.SourceCapability;
import com.yuanyuan.spi.trend.TimeSeries;
import com.yuanyuan.spi.trend.TrendSignal;
import com.yuanyuan.spi.trend.TrendSourceProfile;
import com.yuanyuan.spi.trend.TrendSourceProvider;
import com.yuanyuan.spi.trend.Window;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;

/**
 * 内存热度来源（code {@value #CODE}）：模拟一家有商用授权合同的榜单数据服务商（{@code LICENSED_VENDOR}），发现两页榜单条目、按周给序列。
 * 每次「外部调用」前申请预算并计数（{@link #calls()}）。连接参数：{@code subjects}（逗号分隔，缺省 4 个礼品词）、{@code fault}
 * （RATE_LIMITED / SERVER_ERROR / AUTH_FAILED，模拟外部故障）。
 */
public class InMemoryTrendSource implements TrendSourceProvider {

    public static final String CODE = "memory";

    static final List<String> DEFAULT_SUBJECTS =
            List.of("neck fan", "heated vest", "mini projector", "pet water fountain");
    static final int PAGE = 2;

    private static final AtomicLong CALLS = new AtomicLong();

    private final Discover discover = new Discover();
    private final Series series = new Series();

    /** 进程内「外部调用」次数（TCK 用）。 */
    public static long calls() {
        return CALLS.get();
    }

    @Override
    public ProviderDescriptor descriptor() {
        return new ProviderDescriptor(
                CODE, "In-memory trend vendor", "1.0", profile().capabilityNames());
    }

    @Override
    public HealthStatus health(CallContext ctx) {
        return HealthStatus.up(ctx.clock().instant());
    }

    @Override
    public TrendSourceProfile profile() {
        return new TrendSourceProfile(
                EnumSet.of(SourceCapability.DISCOVER, SourceCapability.TIME_SERIES, SourceCapability.PRODUCT_HINTS),
                Set.of(SignalKind.RANKING_ITEM),
                Set.of(MetricType.RANK, MetricType.COUNT),
                Set.of("US"),
                ComplianceClass.LICENSED_VENDOR,
                Duration.ofDays(1),
                new QuotaModel(1, 1000, 10, 5),
                Duration.ofDays(30),
                true);
    }

    @Override
    public Optional<DiscoverPort> discover() {
        return Optional.of(discover);
    }

    @Override
    public Optional<SeriesPort> series() {
        return Optional.of(series);
    }

    static void call(CallContext ctx, String operation) {
        ctx.budget().acquire(operation, 1);
        CALLS.incrementAndGet();
        String fault = ctx.setting("fault").orElse("");
        switch (fault) {
            case "RATE_LIMITED" -> throw SpiException.rateLimited("memory vendor 429", Duration.ofSeconds(30));
            case "SERVER_ERROR" -> throw SpiException.retryable("memory vendor 503");
            case "AUTH_FAILED" -> throw SpiException.authFailed("memory vendor 401");
            default -> {
                // 正常
            }
        }
    }

    static List<String> subjects(CallContext ctx) {
        return ctx.setting("subjects")
                .map(s -> Arrays.stream(s.split(","))
                        .map(String::strip)
                        .filter(x -> !x.isEmpty())
                        .toList())
                .filter(l -> !l.isEmpty())
                .orElse(DEFAULT_SUBJECTS);
    }

    private static final class Discover implements DiscoverPort {
        @Override
        public Page<TrendSignal> discover(CallContext ctx, DiscoverQuery q, Optional<String> cursor) {
            call(ctx, "ranking/list");
            List<String> subjects = subjects(ctx);
            int offset = cursor.map(Integer::parseInt).orElse(0);
            List<TrendSignal> items = new ArrayList<>();
            for (int i = offset; i < Math.min(offset + PAGE, subjects.size()); i++) {
                String s = subjects.get(i);
                items.add(new TrendSignal(
                        "rank-" + (i + 1),
                        "rank|" + s.toLowerCase().replace(' ', '-') + "|" + q.region(),
                        SignalKind.RANKING_ITEM,
                        s,
                        Optional.of(ProductHint.titled(s)),
                        Optional.empty(),
                        MetricType.RANK,
                        i + 1,
                        Optional.empty(),
                        List.of(new Evidence("https://vendor.example/rank/" + (i + 1), s, "Vendor", "")),
                        q.region(),
                        q.window().to(),
                        q.window()));
            }
            int next = offset + PAGE;
            return new Page<>(items, next < subjects.size() ? Optional.of(String.valueOf(next)) : Optional.empty());
        }
    }

    private static final class Series implements SeriesPort {
        @Override
        public TimeSeries series(CallContext ctx, String keyword, String region, Window window) {
            call(ctx, "ranking/series");
            List<TimeSeries.Point> points = new ArrayList<>();
            Instant at = window.from();
            int n = 1;
            while (at.isBefore(window.to())) {
                points.add(new TimeSeries.Point(at, n++));
                at = at.plus(Duration.ofDays(1));
            }
            return new TimeSeries(keyword, region, MetricType.COUNT, points);
        }
    }

    @Override
    public String toString() {
        return "InMemoryTrendSource[" + DEFAULT_SUBJECTS.stream().collect(Collectors.joining(",")) + "]";
    }
}
