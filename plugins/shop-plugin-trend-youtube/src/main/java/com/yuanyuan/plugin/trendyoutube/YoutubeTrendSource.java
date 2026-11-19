package com.yuanyuan.plugin.trendyoutube;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.HealthStatus;
import com.yuanyuan.spi.ProviderDescriptor;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.trend.ComplianceClass;
import com.yuanyuan.spi.trend.Evidence;
import com.yuanyuan.spi.trend.MetricType;
import com.yuanyuan.spi.trend.QuotaModel;
import com.yuanyuan.spi.trend.SeriesPort;
import com.yuanyuan.spi.trend.SignalKind;
import com.yuanyuan.spi.trend.SourceCapability;
import com.yuanyuan.spi.trend.TextGuards;
import com.yuanyuan.spi.trend.TimeSeries;
import com.yuanyuan.spi.trend.TrendReasons;
import com.yuanyuan.spi.trend.TrendSignal;
import com.yuanyuan.spi.trend.TrendSourceProfile;
import com.yuanyuan.spi.trend.TrendSourceProvider;
import com.yuanyuan.spi.trend.VerifyPort;
import com.yuanyuan.spi.trend.VerifyQuery;
import com.yuanyuan.spi.trend.Window;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * YouTube 热度来源（平台 SPI 计划 X1 步骤 3，code {@value #CODE}）：YouTube Data API v3，只做验证与时间序列，不做广搜（选品页：默认每天 100 次
 * search.list）。
 *
 * <ul>
 *   <li>{@code verify}：每个关键词一次 {@code search.list}（{@code q}、{@code type=video}、{@code regionCode}、{@code publishedAfter} = 窗口起点，
 *       100 单位）+ 一次 {@code videos.list}（播放数，1 单位）→ 两条信号：VIDEO / COUNT（近窗口的视频数，取 {@code pageInfo.totalResults}）与
 *       VIDEO / VIEWS（前 50 条的播放数合计），证据为播放最多的 3 条视频。
 *   <li>{@code series}：窗口按周切（最多 4 周），每周一次 {@code search.list}（100 单位）统计视频数 → COUNT 序列。
 *   <li>每次请求前 {@code ctx.budget().acquire("search.list", 100)} / {@code acquire("videos.list", 1)}；额度不足即 QUOTA_EXHAUSTED，不发请求。
 *   <li>凭证 {@code apiKey}（放查询串里：日志与异常消息只有操作名、状态码与原因，不写 URL）；连接参数 {@code base-url}（缺省
 *       {@value #DEFAULT_BASE_URL}，dev 指 trend-mock）、{@code timeout-ms}（缺省 10 秒）。
 *   <li>错误：429 → RATE_LIMITED；403 quotaExceeded / dailyLimitExceeded / rateLimitExceeded → QUOTA_EXHAUSTED（配额按太平洋时间午夜重置）；
 *       401、403 其他、400 keyInvalid → AUTH_FAILED；其余 4xx → INVALID_REQUEST；5xx、超时、连接失败 → RETRYABLE。
 *   <li>合规 OFFICIAL_API；YouTube API 条款限制存储期限，声明保留 30 天、展示须标注来源。
 * </ul>
 */
public class YoutubeTrendSource implements TrendSourceProvider {

    public static final String CODE = "youtube";
    static final String DEFAULT_BASE_URL = "https://www.googleapis.com/youtube/v3";
    static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(10);
    static final long SEARCH_UNITS = 100;
    static final long VIDEOS_UNITS = 1;
    static final int MAX_KEYWORDS = 5;
    static final int MAX_SERIES_WEEKS = 4;

    static final TrendSourceProfile PROFILE = new TrendSourceProfile(
            EnumSet.of(SourceCapability.VERIFY, SourceCapability.TIME_SERIES),
            Set.of(SignalKind.VIDEO),
            Set.of(MetricType.COUNT, MetricType.VIEWS),
            Set.of("US"),
            ComplianceClass.OFFICIAL_API,
            Duration.ofDays(1),
            new QuotaModel(SEARCH_UNITS, 10_000, MAX_KEYWORDS, 1),
            Duration.ofDays(30),
            true);

    private final JsonMapper json = JsonMapper.builder().build();
    private final Map<Duration, HttpClient> clients = new ConcurrentHashMap<>();
    private final Verify verify = new Verify();
    private final Series series = new Series();

    @Override
    public ProviderDescriptor descriptor() {
        return new ProviderDescriptor(CODE, "YouTube Data API", "1.0", PROFILE.capabilityNames());
    }

    /** 只看 API key 是否配置（不访问 YouTube，不耗配额）。 */
    @Override
    public HealthStatus health(CallContext ctx) {
        return apiKey(ctx).isPresent()
                ? HealthStatus.up(ctx.clock().instant())
                : HealthStatus.down("apiKey missing", ctx.clock().instant());
    }

    @Override
    public TrendSourceProfile profile() {
        return PROFILE;
    }

    @Override
    public Optional<VerifyPort> verify() {
        return Optional.of(verify);
    }

    @Override
    public Optional<SeriesPort> series() {
        return Optional.of(series);
    }

    // ---------------------------------------------------------------- 端口

    private final class Verify implements VerifyPort {
        @Override
        public List<TrendSignal> verify(CallContext ctx, VerifyQuery q) {
            if (q.keywords().size() > MAX_KEYWORDS) {
                throw SpiException.invalidRequest(
                        TrendReasons.TOO_MANY_KEYWORDS, "youtube verify accepts at most " + MAX_KEYWORDS + " keywords");
            }
            requireKey(ctx);
            List<TrendSignal> out = new ArrayList<>();
            for (String kw : q.keywords()) {
                ctx.checkDeadline();
                JsonNode search = search(ctx, kw, q.region(), q.window(), 50);
                List<Video> videos = new ArrayList<>();
                for (JsonNode item : search.path("items")) {
                    String id = item.path("id").path("videoId").asString("");
                    if (!id.isEmpty()) {
                        JsonNode sn = item.path("snippet");
                        videos.add(new Video(
                                id,
                                sn.path("title").asString(""),
                                sn.path("channelTitle").asString(""),
                                0));
                    }
                }
                Map<String, Long> views =
                        views(ctx, videos.stream().map(Video::id).toList());
                List<Video> withViews = videos.stream()
                        .map(v -> new Video(v.id(), v.title(), v.channel(), views.getOrDefault(v.id(), 0L)))
                        .sorted((a, b) -> Long.compare(b.views(), a.views()))
                        .toList();
                long total = search.path("pageInfo").path("totalResults").asLong(videos.size());
                long sumViews = withViews.stream().mapToLong(Video::views).sum();
                List<Evidence> evidence = withViews.stream()
                        .limit(3)
                        .map(YoutubeTrendSource::evidence)
                        .toList();
                Instant at = q.window().to();
                String base = key(kw, q.region(), q.window());
                out.add(signal("count|" + base, kw, MetricType.COUNT, total, evidence, q, at));
                out.add(signal("views|" + base, kw, MetricType.VIEWS, sumViews, evidence, q, at));
            }
            return out;
        }
    }

    private final class Series implements SeriesPort {
        @Override
        public TimeSeries series(CallContext ctx, String keyword, String region, Window window) {
            requireKey(ctx);
            List<TimeSeries.Point> points = new ArrayList<>();
            Instant end = window.to();
            Instant start = window.from().isBefore(end.minus(Duration.ofDays(7L * MAX_SERIES_WEEKS)))
                    ? end.minus(Duration.ofDays(7L * MAX_SERIES_WEEKS))
                    : window.from();
            Instant from = start;
            while (from.isBefore(end)) {
                Instant to = from.plus(Duration.ofDays(7)).isAfter(end) ? end : from.plus(Duration.ofDays(7));
                JsonNode r = search(ctx, keyword, region, new Window(from, to), 1);
                points.add(new TimeSeries.Point(
                        to, r.path("pageInfo").path("totalResults").asLong(0)));
                from = to;
            }
            return new TimeSeries(keyword, region, MetricType.COUNT, points);
        }
    }

    // ---------------------------------------------------------------- 请求

    private JsonNode search(CallContext ctx, String keyword, String region, Window w, int maxResults) {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("part", "snippet");
        params.put("type", "video");
        params.put("q", keyword);
        params.put("regionCode", region);
        params.put("publishedAfter", rfc3339(w.from()));
        params.put("publishedBefore", rfc3339(w.to()));
        params.put("maxResults", String.valueOf(maxResults));
        ctx.budget().acquire("search.list", SEARCH_UNITS);
        return get(ctx, "search", params);
    }

    private Map<String, Long> views(CallContext ctx, List<String> ids) {
        Map<String, Long> out = new LinkedHashMap<>();
        if (ids.isEmpty()) {
            return out;
        }
        Map<String, String> params = new LinkedHashMap<>();
        params.put("part", "statistics");
        params.put("id", String.join(",", ids.subList(0, Math.min(50, ids.size()))));
        ctx.budget().acquire("videos.list", VIDEOS_UNITS);
        JsonNode r = get(ctx, "videos", params);
        for (JsonNode item : r.path("items")) {
            out.put(
                    item.path("id").asString(""),
                    parseLong(item.path("statistics").path("viewCount").asString("0")));
        }
        return out;
    }

    private JsonNode get(CallContext ctx, String op, Map<String, String> params) {
        StringBuilder q = new StringBuilder();
        params.forEach(
                (k, v) -> q.append(q.isEmpty() ? "" : "&").append(k).append('=').append(enc(v)));
        q.append("&key=").append(enc(requireKey(ctx)));
        URI uri = URI.create(baseUrl(ctx) + "/" + op + "?" + q);
        Duration timeout = timeout(ctx);
        HttpResponse<String> res;
        try {
            res = client(timeout)
                    .send(
                            HttpRequest.newBuilder(uri)
                                    .timeout(timeout)
                                    .header("Accept", "application/json")
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.ofString());
        } catch (HttpTimeoutException e) {
            throw SpiException.retryable("youtube " + op + ": timeout");
        } catch (IOException e) {
            throw SpiException.retryable("youtube " + op + ": " + e.getClass().getSimpleName());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw SpiException.retryable("youtube " + op + ": interrupted");
        }
        if (res.statusCode() / 100 != 2) {
            throw classify(
                    op, res.statusCode(), reason(res.body()), res.headers().firstValue("retry-after"));
        }
        try {
            return json.readTree(res.body());
        } catch (RuntimeException e) {
            throw SpiException.retryable("youtube " + op + ": unreadable response");
        }
    }

    static SpiException classify(String op, int status, String reason, Optional<String> retryAfter) {
        String text = "youtube " + op + " " + status + (reason.isEmpty() ? "" : " " + reason);
        if (status == 429) {
            return SpiException.rateLimited(
                    text, retryAfter.map(YoutubeTrendSource::seconds).orElse(Duration.ofSeconds(60)));
        }
        if (status == 403
                && (reason.equals("quotaExceeded")
                        || reason.equals("dailyLimitExceeded")
                        || reason.equals("rateLimitExceeded"))) {
            return SpiException.quotaExhausted(text);
        }
        if (status == 401 || status == 403 || (status == 400 && reason.equals("keyInvalid"))) {
            return SpiException.authFailed(text);
        }
        if (status >= 400 && status < 500) {
            return SpiException.invalidRequest(text);
        }
        return SpiException.retryable(text);
    }

    private String reason(String body) {
        try {
            JsonNode errors = json.readTree(body).path("error").path("errors");
            return errors.isArray() && !errors.isEmpty()
                    ? errors.get(0).path("reason").asString("")
                    : "";
        } catch (RuntimeException e) {
            return "";
        }
    }

    // ---------------------------------------------------------------- 工具

    private record Video(String id, String title, String channel, long views) {}

    private static Evidence evidence(Video v) {
        return new Evidence(
                "https://www.youtube.com/watch?v=" + enc(v.id()),
                TextGuards.dropIfPii(v.title()),
                TextGuards.dropIfPii(v.channel()),
                "");
    }

    private static TrendSignal signal(
            String key,
            String kw,
            MetricType metric,
            double value,
            List<Evidence> evidence,
            VerifyQuery q,
            Instant at) {
        return new TrendSignal(
                "",
                key,
                SignalKind.VIDEO,
                kw,
                Optional.empty(),
                Optional.empty(),
                metric,
                value,
                Optional.empty(),
                evidence,
                q.region(),
                at,
                q.window());
    }

    /** 同一关键词、地区、窗口（按天）得到同一去重键。 */
    static String key(String kw, String region, Window w) {
        String k = kw.toLowerCase(Locale.ROOT).replaceAll("\\s+", " ").strip();
        String s = k + "|" + region + "|" + w.from().truncatedTo(ChronoUnit.DAYS) + "|"
                + w.to().truncatedTo(ChronoUnit.DAYS);
        return s.length() > 110 ? s.substring(0, 110) : s;
    }

    private static String rfc3339(Instant i) {
        return DateTimeFormatter.ISO_INSTANT.format(i.truncatedTo(ChronoUnit.SECONDS));
    }

    private static String enc(String v) {
        return URLEncoder.encode(v, StandardCharsets.UTF_8);
    }

    private static long parseLong(String s) {
        try {
            return Long.parseLong(s.strip());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static Duration seconds(String v) {
        try {
            return Duration.ofSeconds(Math.max(0, Long.parseLong(v.strip())));
        } catch (NumberFormatException e) {
            return Duration.ofSeconds(60);
        }
    }

    private static Optional<String> apiKey(CallContext ctx) {
        return ctx.credentials().get("apiKey").filter(s -> !s.isBlank());
    }

    private static String requireKey(CallContext ctx) {
        return apiKey(ctx).orElseThrow(() -> SpiException.authFailed("youtube apiKey missing"));
    }

    static String baseUrl(CallContext ctx) {
        String b = ctx.setting("base-url")
                .filter(s -> !s.isBlank())
                .orElse(DEFAULT_BASE_URL)
                .strip();
        while (b.endsWith("/")) {
            b = b.substring(0, b.length() - 1);
        }
        return b;
    }

    static Duration timeout(CallContext ctx) {
        return ctx.setting("timeout-ms")
                .filter(s -> !s.isBlank())
                .map(s -> Duration.ofMillis(Long.parseLong(s.strip())))
                .orElse(DEFAULT_TIMEOUT);
    }

    private HttpClient client(Duration timeout) {
        return clients.computeIfAbsent(
                timeout,
                t -> HttpClient.newBuilder()
                        .version(HttpClient.Version.HTTP_1_1)
                        .connectTimeout(t)
                        .build());
    }
}
