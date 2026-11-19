package com.yuanyuan.plugin.supplycj;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiException;
import java.io.IOException;
import java.net.ConnectException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;

/**
 * CJ API 2.0 的 HTTP 层：JDK {@link HttpClient}（固定 HTTP/1.1，按连接超时缓存），请求头 {@code CJ-Access-Token}，响应信封
 * {@code {code, result, message, data, requestId}}（code 200 为成功）。
 *
 * <p>每次契约方法调用开一个 {@link Session}：每次外部请求先向 {@code ctx.budget()} 申请积分（申请不到抛 QUOTA_EXHAUSTED，请求不发出），再过按连接的令牌桶
 * （{@code qps}）：要等的时间不超过 {@code max-pace-ms}（缺省 2000）且在截止时间内就等到下一个令牌再发，否则抛 RATE_LIMITED（带 retryAfter，请求不发出，
 * 由核心退避）。卡写「拿不到令牌直接抛、不睡眠」：那样 Free 等级（1 次/秒）下核心同轮连做的续传几乎每一步都撞上包自己的桶，RATE_LIMITED 还计入运行时熔断，
 * 多张单并发时会打开下单熔断（platform-spi #365）。
 *
 * <p>鉴权失败（{@link CjErrors#isAuth}）清令牌重试一次。网络错误：连不上（请求肯定没发出）RETRYABLE；其余（读超时、断开）写操作 UNKNOWN_OUTCOME、
 * 查询 RETRYABLE。日志只记操作、HTTP 状态与 CJ 码，不记请求 / 响应体（含收件信息）。
 */
final class CjHttp {

    private static final Logger log = LoggerFactory.getLogger(CjHttp.class);

    static final String DEFAULT_BASE_URL = "https://developers.cjdropshipping.com/api2.0/v1";
    static final String TOKEN_HEADER = "CJ-Access-Token";

    private final Map<Long, HttpClient> clients = new ConcurrentHashMap<>();
    private final CjRateLimiter limiter = new CjRateLimiter();
    private final CjAuth auth;

    CjHttp() {
        this.auth = new CjAuth();
    }

    Session session(CallContext ctx) {
        return new Session(ctx);
    }

    /** 一次响应。 */
    record CjResponse(int http, int code, String message, JsonNode body, Duration retryAfter) {

        boolean ok() {
            return http >= 200 && http < 300 && code == CjErrors.OK;
        }

        JsonNode data() {
            return body == null ? null : body.get("data");
        }

        SpiException error(String op, boolean write) {
            return CjErrors.classify(op, http, code, retryAfter, write);
        }
    }

    static String baseUrl(CallContext ctx) {
        return ctx.setting("base-url")
                .filter(s -> !s.isBlank())
                .orElse(DEFAULT_BASE_URL)
                .replaceAll("/+$", "");
    }

    static long longSetting(CallContext ctx, String key, long fallback) {
        return ctx.setting(key)
                .filter(s -> !s.isBlank())
                .map(s -> Long.parseLong(s.trim()))
                .orElse(fallback);
    }

    static double qps(CallContext ctx) {
        return ctx.setting("qps")
                .filter(s -> !s.isBlank())
                .map(s -> Double.parseDouble(s.trim()))
                .filter(q -> q > 0)
                .orElse(1.0);
    }

    static boolean sandbox(CallContext ctx) {
        return ctx.setting("sandbox")
                .map(s -> s.trim().equalsIgnoreCase("true"))
                .orElse(false);
    }

    private HttpClient client(CallContext ctx) {
        long connect = longSetting(ctx, "connect-timeout-ms", 3000);
        return clients.computeIfAbsent(
                connect,
                c -> HttpClient.newBuilder()
                        .version(HttpClient.Version.HTTP_1_1)
                        .connectTimeout(Duration.ofMillis(c))
                        .followRedirects(HttpClient.Redirect.NEVER)
                        .build());
    }

    /** 一次契约方法调用里的全部 CJ 请求。 */
    final class Session {
        final CallContext ctx;
        private int sent;

        Session(CallContext ctx) {
            this.ctx = ctx;
        }

        CjResponse get(String op, String path, Map<String, String> query, long points, boolean write) {
            return exchange(op, "GET", path + queryString(query), null, points, write, true);
        }

        CjResponse post(String op, String path, JsonNode body, long points, boolean write) {
            return exchange(op, "POST", path, CjCodec.write(body), points, write, true);
        }

        CjResponse delete(String op, String path, Map<String, String> query, long points, boolean write) {
            return exchange(op, "DELETE", path + queryString(query), null, points, write, true);
        }

        /** 成功时的 data；失败按分类抛。 */
        JsonNode require(CjResponse r, String op, boolean write) {
            if (!r.ok()) {
                throw r.error(op, write);
            }
            return r.data();
        }

        /** 不带令牌的请求（换令牌本身）。 */
        CjResponse postWithoutToken(String op, String path, JsonNode body) {
            return exchange(op, "POST", path, CjCodec.write(body), 0, false, false);
        }

        int sent() {
            return sent;
        }

        private CjResponse exchange(
                String op,
                String method,
                String pathAndQuery,
                String body,
                long points,
                boolean write,
                boolean withToken) {
            for (int attempt = 0; ; attempt++) {
                String token = withToken ? auth.token(this) : null;
                CjResponse r = send(op, method, pathAndQuery, body, points, write, token);
                if (withToken && attempt == 0 && CjErrors.isAuth(r.http(), r.code())) {
                    auth.invalidate(ctx);
                    continue;
                }
                return r;
            }
        }

        private CjResponse send(
                String op, String method, String pathAndQuery, String body, long points, boolean write, String token) {
            if (!ctx.budget().tryAcquire("cj:" + op, points)) {
                throw SpiException.quotaExhausted("cj points budget exhausted: " + op);
            }
            pace(op);
            Duration timeout = readTimeout();
            HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(baseUrl(ctx) + "/" + pathAndQuery))
                    .timeout(timeout)
                    .header("Accept", "application/json");
            if (token != null) {
                b.header(TOKEN_HEADER, token);
            }
            if (body != null) {
                b.header("Content-Type", "application/json");
                b.method(method, HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
            } else {
                b.method(method, HttpRequest.BodyPublishers.noBody());
            }
            sent++;
            HttpResponse<String> res;
            try {
                res = client(ctx).send(b.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            } catch (HttpConnectTimeoutException | ConnectException e) {
                log.warn("cj {} not reachable: {}", op, e.getClass().getSimpleName());
                throw SpiException.retryable(
                        "cj " + op + " not reachable: " + e.getClass().getSimpleName());
            } catch (IOException e) {
                log.warn("cj {} failed: {}", op, e.getClass().getSimpleName());
                String what = "cj " + op + " io failure: " + e.getClass().getSimpleName();
                throw write ? SpiException.unknownOutcome(what, null) : SpiException.retryable(what);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw write
                        ? SpiException.unknownOutcome("cj " + op + " interrupted", null)
                        : SpiException.retryable("cj " + op + " interrupted");
            }
            JsonNode n = null;
            int code = res.statusCode() == 200 ? CjErrors.OK : res.statusCode();
            String message = "";
            String raw = res.body();
            if (raw != null && !raw.isBlank()) {
                try {
                    n = CjCodec.parse(raw);
                    if (n.has("code")) {
                        code = (int) CjCodec.longValue(n, "code", code);
                    }
                    message = CjCodec.text(n, "message", "");
                } catch (RuntimeException e) {
                    n = null;
                }
            }
            Duration retryAfter = res.headers()
                    .firstValue("Retry-After")
                    .map(v -> {
                        try {
                            return Duration.ofSeconds(Long.parseLong(v.trim()));
                        } catch (NumberFormatException e) {
                            return null;
                        }
                    })
                    .orElse(null);
            if (res.statusCode() != 200 || code != CjErrors.OK) {
                log.info("cj {} answered http {} code {}", op, res.statusCode(), code);
            }
            return new CjResponse(res.statusCode(), code, message, n, retryAfter);
        }

        /** 令牌桶：要等的时间在 {@code max-pace-ms} 与截止时间之内就等，否则抛 RATE_LIMITED（请求不发出）。 */
        private void pace(String op) {
            double qps = qps(ctx);
            Duration maxPace = Duration.ofMillis(longSetting(ctx, "max-pace-ms", 2000));
            String key = ctx.connection().connectionId();
            while (true) {
                long wait = limiter.tryAcquire(key, qps, System.nanoTime());
                if (wait == 0) {
                    return;
                }
                Duration d = Duration.ofNanos(wait);
                if (d.compareTo(maxPace) > 0
                        || Instant.now(ctx.clock())
                                .plus(d)
                                .isAfter(ctx.deadline().at())) {
                    throw SpiException.rateLimited("cj " + op + " paced by qps " + qps, d.plusMillis(1));
                }
                try {
                    Thread.sleep(d);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw SpiException.retryable("cj " + op + " interrupted while pacing");
                }
            }
        }

        private Duration readTimeout() {
            Duration configured = Duration.ofMillis(longSetting(ctx, "read-timeout-ms", 20000));
            Duration left =
                    Duration.between(Instant.now(ctx.clock()), ctx.deadline().at());
            if (left.isNegative() || left.isZero()) {
                return Duration.ofMillis(1);
            }
            return configured.compareTo(left) < 0 ? configured : left;
        }
    }

    static Map<String, String> query(String... kv) {
        Map<String, String> m = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            if (kv[i + 1] != null) {
                m.put(kv[i], kv[i + 1]);
            }
        }
        return m;
    }

    private static String queryString(Map<String, String> query) {
        if (query == null || query.isEmpty()) {
            return "";
        }
        return "?"
                + query.entrySet().stream()
                        .map(e -> URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8) + "="
                                + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8))
                        .collect(Collectors.joining("&"));
    }
}
