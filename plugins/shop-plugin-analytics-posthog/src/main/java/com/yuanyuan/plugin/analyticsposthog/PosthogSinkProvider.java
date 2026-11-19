package com.yuanyuan.plugin.analyticsposthog;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.HealthStatus;
import com.yuanyuan.spi.ProviderDescriptor;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.analytics.AnalyticsCapability;
import com.yuanyuan.spi.analytics.AnalyticsEvent;
import com.yuanyuan.spi.analytics.AnalyticsLimits;
import com.yuanyuan.spi.analytics.AnalyticsSinkProvider;
import com.yuanyuan.spi.analytics.CaptureOutcome;
import com.yuanyuan.spi.analytics.FunnelQuery;
import com.yuanyuan.spi.analytics.FunnelQueryPort;
import com.yuanyuan.spi.analytics.FunnelResult;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * PostHog 接入包（平台 SPI 计划 K2 步骤 8）：采集 {@code POST {host}/batch/}，漏斗 {@code POST {host}/api/projects/{id}/query/}（FunnelsQuery）。
 * 不用 PostHog 的 Java SDK：SDK 自带后台线程与内存队列（包里禁止自建线程），平台已有发件箱、重试与分批。
 *
 * <ul>
 *   <li>连接：凭证 {@code projectKey}（采集用的项目 key）、{@code personalApiKey}（漏斗查询用的个人 key，可缺：缺时查询抛 AUTH_FAILED）；
 *       参数 {@code host}（缺省 https://us.i.posthog.com，本地 http://posthog-mock:12115）、{@code project-id}（查询用）、{@code timeout-ms}（缺省 5000）。
 *   <li>HTTP 用 JDK {@link HttpClient}，固定 HTTP/1.1（dev 指向明文模拟服务）；不在包内重试（发件箱按分类退避）。
 *   <li>事件 uuid 用平台的事件 id，PostHog 按 uuid 去重，所以超时重发无害（超时归 RETRYABLE）。
 *   <li>错误：429 → RATE_LIMITED（retry-after 秒）；401 / 403 → AUTH_FAILED；402 → QUOTA_EXHAUSTED；400 / 413 → 整批 {@link CaptureOutcome.Rejected}；
 *       其余 4xx 与 5xx、网络错误、超时 → RETRYABLE。消息只有操作与状态码，不含事件内容、访客标识与 key。
 *   <li>health 只看 {@code projectKey} 是否配置，不访问 PostHog。
 * </ul>
 */
public class PosthogSinkProvider implements AnalyticsSinkProvider {

    /** 提供方 code（= 运行时熔断名）。 */
    public static final String CODE = "posthog";

    static final String DEFAULT_HOST = "https://us.i.posthog.com";
    static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(5);
    static final String LIB = "vsmall-server";

    static final Set<String> CAPABILITIES =
            Stream.of(AnalyticsCapability.values()).map(Enum::name).collect(Collectors.toUnmodifiableSet());

    private static final Pattern PROJECT_ID = Pattern.compile("^[0-9A-Za-z_-]{1,40}$");

    private final Clock clock;
    private final JsonMapper json = JsonMapper.builder().build();
    private final Map<Duration, HttpClient> clients = new ConcurrentHashMap<>();
    private final Funnels funnels = new Funnels();

    /** ServiceLoader 用的无参构造。 */
    public PosthogSinkProvider() {
        this(Clock.systemUTC());
    }

    PosthogSinkProvider(Clock clock) {
        this.clock = clock;
    }

    @Override
    public ProviderDescriptor descriptor() {
        return new ProviderDescriptor(CODE, "PostHog", "1.0", CAPABILITIES);
    }

    @Override
    public HealthStatus health(CallContext ctx) {
        return ctx.credentials().get("projectKey").filter(s -> !s.isBlank()).isPresent()
                ? HealthStatus.up(clock.instant())
                : HealthStatus.down("projectKey missing", clock.instant());
    }

    @Override
    public Optional<FunnelQueryPort> funnels() {
        return Optional.of(funnels);
    }

    // ---------------------------------------------------------------- 采集

    @Override
    public CaptureOutcome capture(CallContext ctx, List<AnalyticsEvent> batch) {
        if (batch.size() > AnalyticsLimits.MAX_BATCH) {
            throw SpiException.invalidRequest(
                    "posthog capture: batch of " + batch.size() + " exceeds " + AnalyticsLimits.MAX_BATCH);
        }
        if (batch.isEmpty()) {
            return new CaptureOutcome.Accepted(0);
        }
        String key = ctx.credentials().require("projectKey");
        ObjectNode body = json.createObjectNode();
        body.put("api_key", key);
        ArrayNode items = body.putArray("batch");
        for (AnalyticsEvent e : batch) {
            ObjectNode item = items.addObject();
            item.put("event", e.name());
            item.put("distinct_id", e.distinctId());
            item.put("uuid", e.eventId());
            item.put("timestamp", DateTimeFormatter.ISO_INSTANT.format(e.occurredAt()));
            ObjectNode props = item.putObject("properties");
            props.put("$lib", LIB);
            e.properties().forEach((k, v) -> {
                switch (v) {
                    case Boolean b -> props.put(k, b);
                    case Integer i -> props.put(k, i);
                    case Long l -> props.put(k, l);
                    case java.math.BigDecimal d -> props.put(k, d);
                    case Number n -> props.put(k, n.doubleValue());
                    default -> props.put(k, String.valueOf(v));
                }
            });
        }
        HttpResponse<String> res = send(
                ctx,
                "capture",
                HttpRequest.newBuilder(uri(ctx, "/batch/"))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(
                                json.writeValueAsString(body), StandardCharsets.UTF_8)));
        int status = res.statusCode();
        if (status >= 200 && status < 300) {
            return new CaptureOutcome.Accepted(batch.size());
        }
        if (status == 400 || status == 413) {
            return new CaptureOutcome.Rejected(
                    batch.stream().map(AnalyticsEvent::eventId).toList(), "posthog " + status);
        }
        throw classify("capture", res);
    }

    // ---------------------------------------------------------------- 漏斗

    private final class Funnels implements FunnelQueryPort {

        @Override
        public FunnelResult funnel(CallContext ctx, FunnelQuery query) {
            String personal = ctx.credentials()
                    .get("personalApiKey")
                    .filter(s -> !s.isBlank())
                    .orElseThrow(() -> SpiException.authFailed("posthog funnel: personalApiKey missing"));
            String projectId = ctx.setting("project-id")
                    .map(String::trim)
                    .filter(s -> PROJECT_ID.matcher(s).matches())
                    .orElseThrow(() -> SpiException.invalidRequest("posthog funnel: project-id missing"));
            ObjectNode body = json.createObjectNode();
            ObjectNode q = body.putObject("query");
            q.put("kind", "FunnelsQuery");
            ArrayNode series = q.putArray("series");
            for (String step : query.steps()) {
                ObjectNode s = series.addObject();
                s.put("kind", "EventsNode");
                s.put("event", step);
            }
            ObjectNode range = q.putObject("dateRange");
            range.put("date_from", query.from().toString());
            range.put("date_to", query.to().toString());
            ObjectNode filter = q.putObject("funnelsFilter");
            filter.put("funnelWindowInterval", 14);
            filter.put("funnelWindowIntervalUnit", "day");
            q.putObject("modifiers").put("timezone", query.timezone());
            HttpResponse<String> res = send(
                    ctx,
                    "funnel",
                    HttpRequest.newBuilder(uri(
                                    ctx,
                                    "/api/projects/" + URLEncoder.encode(projectId, StandardCharsets.UTF_8)
                                            + "/query/"))
                            .header("Content-Type", "application/json")
                            .header("Authorization", "Bearer " + personal)
                            .POST(HttpRequest.BodyPublishers.ofString(
                                    json.writeValueAsString(body), StandardCharsets.UTF_8)));
            if (res.statusCode() < 200 || res.statusCode() >= 300) {
                throw classify("funnel", res);
            }
            return parseFunnel(query, res.body());
        }
    }

    /** FunnelsQuery 的结果：{@code results} 为每步一项（{@code count}），按 {@code order} 或出现顺序对应请求的步骤。 */
    FunnelResult parseFunnel(FunnelQuery query, String body) {
        JsonNode root;
        try {
            root = json.readTree(body);
        } catch (RuntimeException e) {
            throw SpiException.retryable("posthog funnel: response is not JSON");
        }
        JsonNode results = root.path("results");
        if (results.isArray() && results.size() > 0 && results.get(0).isArray()) {
            // 有分组（breakdown）时是二维数组；我们不分组，取第一组
            results = results.get(0);
        }
        if (!results.isArray() || results.size() != query.steps().size()) {
            throw SpiException.retryable("posthog funnel: unexpected result shape");
        }
        long[] counts = new long[query.steps().size()];
        for (int i = 0; i < results.size(); i++) {
            JsonNode r = results.get(i);
            int order = r.path("order").isNumber() ? r.path("order").asInt() : i;
            if (order < 0 || order >= counts.length) {
                throw SpiException.retryable("posthog funnel: step order out of range");
            }
            counts[order] = Math.max(0, r.path("count").asLong(0));
        }
        List<FunnelResult.Step> steps = new ArrayList<>();
        for (int i = 0; i < counts.length; i++) {
            steps.add(new FunnelResult.Step(query.steps().get(i), counts[i]));
        }
        return new FunnelResult(steps);
    }

    // ---------------------------------------------------------------- HTTP

    private HttpResponse<String> send(CallContext ctx, String op, HttpRequest.Builder req) {
        Duration timeout = timeout(ctx);
        try {
            return client(timeout).send(req.timeout(timeout).build(), HttpResponse.BodyHandlers.ofString());
        } catch (HttpTimeoutException e) {
            throw SpiException.retryable("posthog " + op + ": timeout", e);
        } catch (IOException e) {
            throw SpiException.retryable("posthog " + op + ": " + e.getClass().getSimpleName(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw SpiException.retryable("posthog " + op + ": interrupted", e);
        }
    }

    private HttpClient client(Duration timeout) {
        return clients.computeIfAbsent(
                timeout,
                t -> HttpClient.newBuilder()
                        .version(HttpClient.Version.HTTP_1_1)
                        .connectTimeout(t)
                        .build());
    }

    static SpiException classify(String op, HttpResponse<String> res) {
        int status = res.statusCode();
        String text = "posthog " + op + " " + status;
        if (status == 429) {
            Duration after = res.headers()
                    .firstValue("retry-after")
                    .flatMap(PosthogSinkProvider::seconds)
                    .orElse(Duration.ofSeconds(60));
            return SpiException.rateLimited(text, after);
        }
        if (status == 401 || status == 403) {
            return SpiException.authFailed(text);
        }
        if (status == 402) {
            return SpiException.quotaExhausted(text);
        }
        if (status == 400 || status == 404 || status == 413) {
            return SpiException.invalidRequest(text);
        }
        return SpiException.retryable(text);
    }

    private static Optional<Duration> seconds(String v) {
        try {
            long s = Long.parseLong(v.trim());
            return s >= 0 ? Optional.of(Duration.ofSeconds(s)) : Optional.empty();
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }

    static URI uri(CallContext ctx, String path) {
        String host = ctx.setting("host")
                .filter(s -> !s.isBlank())
                .orElse(DEFAULT_HOST)
                .strip();
        while (host.endsWith("/")) {
            host = host.substring(0, host.length() - 1);
        }
        return URI.create(host + path);
    }

    static Duration timeout(CallContext ctx) {
        return ctx.setting("timeout-ms")
                .filter(s -> !s.isBlank())
                .map(s -> Duration.ofMillis(Long.parseLong(s.trim())))
                .orElse(DEFAULT_TIMEOUT);
    }
}
