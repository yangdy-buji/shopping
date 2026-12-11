package com.yuanyuan.plugin.paymentpaypal;

import com.yuanyuan.pluginkit.PluginSettings;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.TokenCache;
import com.yuanyuan.spi.payment.PaymentReasons;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;

/** PayPal 的 HTTP 客户端：连接参数、OAuth 令牌、带 Bearer 的调用与错误翻译。日志只记状态码、issue 与调用名，不记请求 / 响应体。 */
final class PayPalClient {

    private static final Logger log = LoggerFactory.getLogger(PayPalClient.class);

    static final String TOKEN_KEY = "access-token";

    private final Clock clock;
    private final Map<Long, HttpClient> clients = new ConcurrentHashMap<>();

    PayPalClient(Clock clock) {
        this.clock = clock;
    }

    static boolean configured(CallContext ctx) {
        return ctx.setting("client-id").filter(s -> !s.isBlank()).isPresent()
                && ctx.credentials()
                        .get("clientSecret")
                        .filter(s -> !s.isBlank())
                        .isPresent();
    }

    static String baseUrl(CallContext ctx) {
        return ctx.setting("base-url")
                .filter(s -> !s.isBlank())
                .orElse("https://api-m.paypal.com")
                .replaceAll("/$", "");
    }

    private HttpClient http(CallContext ctx) {
        long connect = PluginSettings.longValue(ctx, "connect-timeout-ms", 3000);
        return clients.computeIfAbsent(
                connect,
                c -> HttpClient.newBuilder()
                        .version(HttpClient.Version.HTTP_1_1)
                        .connectTimeout(Duration.ofMillis(c))
                        .followRedirects(HttpClient.Redirect.NEVER)
                        .build());
    }

    static Duration readTimeout(CallContext ctx) {
        return Duration.ofMillis(PluginSettings.longValue(ctx, "read-timeout-ms", 15000));
    }

    private String accessToken(CallContext ctx) {
        if (!configured(ctx)) {
            log.error(
                    "paypal client id / secret not configured for connection {}",
                    ctx.connection().connectionId());
            throw SpiException.authFailed("paypal client-id / clientSecret missing");
        }
        return ctx.tokens().get(TOKEN_KEY, () -> fetchToken(ctx));
    }

    private TokenCache.Token fetchToken(CallContext ctx) {
        String basic = Base64.getEncoder()
                .encodeToString((ctx.setting("client-id").orElse("") + ":"
                                + ctx.credentials().require("clientSecret"))
                        .getBytes(StandardCharsets.UTF_8));
        HttpRequest req = HttpRequest.newBuilder(URI.create(baseUrl(ctx) + "/v1/oauth2/token"))
                .timeout(readTimeout(ctx))
                .header("Authorization", "Basic " + basic)
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString("grant_type=client_credentials"))
                .build();
        HttpResponse<String> res = send(ctx, req, "oauth");
        if (res.statusCode() >= 400) {
            throw fail("oauth", new PayPalHttpException(res.statusCode(), PayPalJson.issue(res.body()), null));
        }
        JsonNode n = PayPalJson.parse(res.body());
        String token = PayPalJson.text(n, "access_token");
        if (token == null) {
            throw SpiException.unknownOutcome("paypal oauth returned no token", null);
        }
        long ttl = n.path("expires_in").asLong(3600);
        return new TokenCache.Token(token, clock.instant().plusSeconds(Math.max(ttl - 300, 30)));
    }

    HttpResponse<String> send(CallContext ctx, HttpRequest req, String op) {
        try {
            return http(ctx).send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (IOException e) {
            log.warn("paypal {} unavailable: {}", op, e.getClass().getSimpleName());
            throw SpiException.unknownOutcome(
                    "paypal " + op + " unavailable: " + e.getClass().getSimpleName(), null);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw SpiException.unknownOutcome("paypal " + op + " interrupted", null);
        }
    }

    /** 带 Bearer 调用；401 清令牌重试一次。返回 JSON（204 / 空体返回空对象）。渠道错误抛 {@link PayPalHttpException}。 */
    JsonNode call(CallContext ctx, String method, String path, String jsonBody, String requestId) {
        for (int attempt = 0; ; attempt++) {
            String bearer = accessToken(ctx);
            HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(baseUrl(ctx) + path))
                    .timeout(readTimeout(ctx))
                    .header("Authorization", "Bearer " + bearer)
                    .header("Prefer", "return=representation")
                    .header("Accept", "application/json");
            if (requestId != null) {
                b.header("PayPal-Request-Id", requestId);
            }
            if (jsonBody != null) {
                b.header("Content-Type", "application/json");
                b.method(method, HttpRequest.BodyPublishers.ofString(jsonBody, StandardCharsets.UTF_8));
            } else {
                b.method(method, HttpRequest.BodyPublishers.noBody());
            }
            HttpResponse<String> res = send(ctx, b.build(), path);
            int status = res.statusCode();
            if (status == 401 && attempt == 0) {
                ctx.tokens().invalidate(TOKEN_KEY);
                continue;
            }
            if (status >= 400) {
                throw new PayPalHttpException(status, PayPalJson.issue(res.body()), null);
            }
            String body = res.body();
            return body == null || body.isBlank() ? PayPalJson.JSON.createObjectNode() : PayPalJson.parse(body);
        }
    }

    /** 渠道返回的错误（带 HTTP 状态与 issue），由各调用点决定是业务结果（如被拒）还是渠道错误。 */
    static final class PayPalHttpException extends RuntimeException {
        final int status;
        final String issue;

        PayPalHttpException(int status, String issue, Throwable cause) {
            super("paypal " + status + " " + issue, cause);
            this.status = status;
            this.issue = issue;
        }
    }

    JsonNode callOrFail(CallContext ctx, String method, String path, String body, String requestId) {
        try {
            return call(ctx, method, path, body, requestId);
        } catch (PayPalHttpException e) {
            throw fail(path, e);
        }
    }

    JsonNode getOrder(CallContext ctx, String orderId) {
        if (orderId == null || !orderId.matches("[A-Za-z0-9-]{1,64}")) {
            throw SpiException.invalidRequest(PaymentReasons.TOKEN_INVALID, "paypal order id is malformed");
        }
        return callOrFail(ctx, "GET", "/v2/checkout/orders/" + orderId, null, null);
    }

    void callMultipart(CallContext ctx, String path, String body, String boundary, String requestId) {
        for (int attempt = 0; ; attempt++) {
            String bearer = accessToken(ctx);
            HttpRequest req = HttpRequest.newBuilder(URI.create(baseUrl(ctx) + path))
                    .timeout(readTimeout(ctx))
                    .header("Authorization", "Bearer " + bearer)
                    .header("PayPal-Request-Id", requestId)
                    .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                    .POST(HttpRequest.BodyPublishers.ofByteArray(body.getBytes(StandardCharsets.UTF_8)))
                    .build();
            HttpResponse<String> res = send(ctx, req, path);
            if (res.statusCode() == 401 && attempt == 0) {
                ctx.tokens().invalidate(TOKEN_KEY);
                continue;
            }
            if (res.statusCode() >= 400) {
                throw new PayPalHttpException(res.statusCode(), PayPalJson.issue(res.body()), null);
            }
            return;
        }
    }

    SpiException fail(String op, PayPalHttpException e) {
        log.warn("paypal {} failed: status={} issue={}", op, e.status, e.issue);
        SpiException x = translate(e.status, e.issue);
        if (x.kind() == SpiException.Kind.AUTH_FAILED) {
            log.error("paypal authentication / permission failed: check the connection client-id / clientSecret");
        }
        return x;
    }

    /**
     * 渠道错误 → 契约错误分类：CAPTURE_FULLY_REFUNDED → BUSINESS_REJECTED（ALREADY_REFUNDED）；401 / 403 → AUTH_FAILED；429 → RATE_LIMITED；
     * 404 → INVALID_REQUEST（TOKEN_INVALID）；其余 4xx → INVALID_REQUEST（STATE）；5xx → UNKNOWN_OUTCOME。
     */
    static SpiException translate(int status, String issue) {
        if ("CAPTURE_FULLY_REFUNDED".equals(issue)) {
            return SpiException.businessRejected(PaymentReasons.ALREADY_REFUNDED, "paypal capture fully refunded");
        }
        if (status == 401 || status == 403) {
            return SpiException.authFailed("paypal authentication failed: " + status);
        }
        if (status == 429) {
            return SpiException.rateLimited("paypal rate limited", null);
        }
        if (status == 404) {
            return SpiException.invalidRequest(PaymentReasons.TOKEN_INVALID, "paypal object not found");
        }
        if (status >= 400 && status < 500) {
            return SpiException.invalidRequest(PaymentReasons.STATE, "paypal rejected the request: " + status);
        }
        return SpiException.unknownOutcome("paypal call failed: " + status, null);
    }
}
