package com.yuanyuan.selection.application.sources;

import com.yuanyuan.analytics.api.ProductTrafficApi;
import com.yuanyuan.analytics.api.TrafficReportApi;
import com.yuanyuan.search.api.SearchQueryStatsApi;
import com.yuanyuan.selection.application.SelectionSettings;
import com.yuanyuan.selection.domain.DedupKeys;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.HealthStatus;
import com.yuanyuan.spi.ProviderDescriptor;
import com.yuanyuan.spi.trend.ComplianceClass;
import com.yuanyuan.spi.trend.DiscoverPort;
import com.yuanyuan.spi.trend.DiscoverQuery;
import com.yuanyuan.spi.trend.MetricType;
import com.yuanyuan.spi.trend.Page;
import com.yuanyuan.spi.trend.ProductHint;
import com.yuanyuan.spi.trend.QuotaModel;
import com.yuanyuan.spi.trend.SeriesPort;
import com.yuanyuan.spi.trend.SignalKind;
import com.yuanyuan.spi.trend.SourceCapability;
import com.yuanyuan.spi.trend.TextGuards;
import com.yuanyuan.spi.trend.TimeSeries;
import com.yuanyuan.spi.trend.TrendSignal;
import com.yuanyuan.spi.trend.TrendSourceProfile;
import com.yuanyuan.spi.trend.TrendSourceProvider;
import com.yuanyuan.spi.trend.Window;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * 站内热度来源（平台默认提供方，code {@value #CODE}；平台 SPI 计划 X1 步骤 5，评审页 A5）。只经 search、analytics 的 api 读，自有数据（合规
 * OFFICIAL_API）。发现分四页（游标 0–3）：
 *
 * <ol>
 *   <li>站内搜索词（{@code SearchQueryStatsApi}，窗口内前 100 个词）：SEARCH_QUERY / COUNT，原始值 = 搜索次数 + 无结果次数（无结果词加权）；
 *   <li>按商品的归因订单（{@code ProductTrafficApi.ordersByProduct}）：PRODUCT_MENTION / COUNT，原始值 = 子单数，带商品提示；
 *   <li>商品短链点击（{@code ProductTrafficApi.shortLinkClicksByFamily}）：PRODUCT_MENTION / COUNT，主题取链接里的 slug；
 *   <li>问卷自报来源（{@code TrafficReportApi.selfReported}）：KEYWORD / COUNT，品类提示 {@value #SELF_REPORTED}，只作渠道层面的弱信号（X2 归一时单独处理）。
 * </ol>
 * 时间序列：同一搜索词的逐日搜索次数。帖子互动（评审页 A5 第一类）在 G4 合并后接入（X4）。每页取数前 {@code budget().acquire("internal/<页>", 0)}。
 */
@Component
public class InternalTrendSource implements TrendSourceProvider {

    public static final String CODE = "internal";
    public static final String SELF_REPORTED = "self-reported-source";
    static final int PAGES = 4;
    static final int LIMIT = 100;

    static final TrendSourceProfile PROFILE = new TrendSourceProfile(
            EnumSet.of(SourceCapability.DISCOVER, SourceCapability.TIME_SERIES, SourceCapability.PRODUCT_HINTS),
            Set.of(SignalKind.SEARCH_QUERY, SignalKind.PRODUCT_MENTION, SignalKind.KEYWORD),
            Set.of(MetricType.COUNT),
            Set.of("US"),
            ComplianceClass.OFFICIAL_API,
            Duration.ofDays(1),
            new QuotaModel(0, 0, 10, PAGES),
            Duration.ofDays(400),
            false);

    private final SearchQueryStatsApi search;
    private final ProductTrafficApi traffic;
    private final TrafficReportApi reports;
    private final Discover discover = new Discover();
    private final Series series = new Series();

    public InternalTrendSource(SearchQueryStatsApi search, ProductTrafficApi traffic, TrafficReportApi reports) {
        this.search = search;
        this.traffic = traffic;
        this.reports = reports;
    }

    @Override
    public ProviderDescriptor descriptor() {
        return new ProviderDescriptor(CODE, "Site signals", "1.0", PROFILE.capabilityNames());
    }

    @Override
    public HealthStatus health(CallContext ctx) {
        return HealthStatus.up(ctx.clock().instant());
    }

    @Override
    public TrendSourceProfile profile() {
        return PROFILE;
    }

    @Override
    public Optional<DiscoverPort> discover() {
        return Optional.of(discover);
    }

    @Override
    public Optional<SeriesPort> series() {
        return Optional.of(series);
    }

    private final class Discover implements DiscoverPort {
        @Override
        public Page<TrendSignal> discover(CallContext ctx, DiscoverQuery q, Optional<String> cursor) {
            int page = cursor.map(Integer::parseInt).orElse(0);
            ctx.budget().acquire("internal/" + page, 0);
            List<TrendSignal> items = switch (page) {
                case 0 -> searchQueries(q);
                case 1 -> productOrders(q);
                case 2 -> linkClicks(q);
                default -> selfReported(q);
            };
            int next = page + 1;
            return new Page<>(items, next < PAGES ? Optional.of(String.valueOf(next)) : Optional.empty());
        }
    }

    private final class Series implements SeriesPort {
        @Override
        public TimeSeries series(CallContext ctx, String keyword, String region, Window window) {
            ctx.budget().acquire("internal/series", 0);
            String k = DedupKeys.normalize(keyword);
            List<TimeSeries.Point> points =
                    search.queryStats(day(window.from()), lastDay(window), SearchQueryStatsApi.MAX_QUERIES).stream()
                            .filter(s -> DedupKeys.normalize(s.query()).equals(k))
                            .map(s -> new TimeSeries.Point(
                                    s.bizDate()
                                            .atStartOfDay(SelectionSettings.BUSINESS_ZONE)
                                            .toInstant(),
                                    s.searchCount()))
                            .toList();
            return new TimeSeries(keyword, region, MetricType.COUNT, points);
        }
    }

    private List<TrendSignal> searchQueries(DiscoverQuery q) {
        Map<String, long[]> byQuery = new LinkedHashMap<>();
        for (SearchQueryStatsApi.QueryDayStat s :
                search.queryStats(day(q.window().from()), lastDay(q.window()), LIMIT)) {
            long[] acc = byQuery.computeIfAbsent(s.query(), x -> new long[2]);
            acc[0] += s.searchCount();
            acc[1] += s.zeroResultCount();
        }
        List<TrendSignal> out = new ArrayList<>();
        byQuery.forEach((query, acc) -> {
            if (query.isBlank() || TextGuards.looksLikePii(query)) {
                return;
            }
            out.add(signal(
                    DedupKeys.of("sq", DedupKeys.normalize(query), window(q)),
                    SignalKind.SEARCH_QUERY,
                    query,
                    Optional.empty(),
                    Optional.empty(),
                    acc[0] + acc[1],
                    q));
        });
        return out;
    }

    private List<TrendSignal> productOrders(DiscoverQuery q) {
        List<TrendSignal> out = new ArrayList<>();
        for (ProductTrafficApi.ProductOrders p :
                traffic.ordersByProduct(q.window().from(), q.window().to(), LIMIT)) {
            String title = p.title().isBlank() ? "product " + p.productId() : p.title();
            out.add(signal(
                    DedupKeys.of("po", String.valueOf(p.productId()), window(q)),
                    SignalKind.PRODUCT_MENTION,
                    title,
                    Optional.of(ProductHint.titled(title)),
                    Optional.empty(),
                    p.orders(),
                    q));
        }
        return out;
    }

    private List<TrendSignal> linkClicks(DiscoverQuery q) {
        List<TrendSignal> out = new ArrayList<>();
        for (ProductTrafficApi.FamilyClicks f :
                traffic.shortLinkClicksByFamily(q.window().from(), q.window().to(), LIMIT)) {
            String subject = f.slug().replace('-', ' ').strip();
            out.add(signal(
                    DedupKeys.of("lc", String.valueOf(f.familyId()), window(q)),
                    SignalKind.PRODUCT_MENTION,
                    subject.isEmpty() ? "family " + f.familyId() : subject,
                    Optional.empty(),
                    Optional.empty(),
                    f.clicks(),
                    q));
        }
        return out;
    }

    private List<TrendSignal> selfReported(DiscoverQuery q) {
        Map<String, Long> byAnswer = new LinkedHashMap<>();
        for (TrafficReportApi.SelfReportedRow r :
                reports.selfReported(day(q.window().from()), lastDay(q.window()))) {
            if (r.answer() != null && !r.answer().isBlank()) {
                byAnswer.merge(r.answer(), r.orders(), Long::sum);
            }
        }
        List<TrendSignal> out = new ArrayList<>();
        byAnswer.forEach((answer, orders) -> out.add(signal(
                DedupKeys.of("sr", DedupKeys.normalize(answer), window(q)),
                SignalKind.KEYWORD,
                answer,
                Optional.empty(),
                Optional.of(SELF_REPORTED),
                orders,
                q)));
        return out;
    }

    private static TrendSignal signal(
            String key,
            SignalKind kind,
            String subject,
            Optional<ProductHint> hint,
            Optional<String> category,
            double value,
            DiscoverQuery q) {
        return new TrendSignal(
                "",
                key,
                kind,
                subject,
                hint,
                category,
                MetricType.COUNT,
                value,
                Optional.empty(),
                List.of(),
                q.region(),
                q.window().to(),
                q.window());
    }

    private static String window(DiscoverQuery q) {
        return q.region() + "|" + day(q.window().from()) + "|" + lastDay(q.window());
    }

    static LocalDate day(Instant i) {
        return LocalDate.ofInstant(i, SelectionSettings.BUSINESS_ZONE);
    }

    /** 窗口 [from, to) 的最后一个业务日。 */
    static LocalDate lastDay(Window w) {
        return LocalDate.ofInstant(w.to().minusMillis(1), SelectionSettings.BUSINESS_ZONE);
    }
}
