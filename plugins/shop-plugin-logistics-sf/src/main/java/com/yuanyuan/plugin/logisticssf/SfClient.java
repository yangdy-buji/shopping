package com.yuanyuan.plugin.logisticssf;

import com.yuanyuan.pluginkit.PluginSettings;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiException;
import java.io.IOException;
import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * 顺丰网关的一次请求：签名、表单、两层应答与错误归类。日志与异常说明只带接口名和错误码：应答里有收寄件人信息，错误文字会回显顾客编码。
 */
final class SfClient {

    static final String LIVE_URL = "https://sfapi.sf-express.com/std/service";
    static final String SANDBOX_URL = "https://sfapi-sbox.sf-express.com/std/service";
    static final JsonMapper JSON = JsonMapper.builder().build();

    private static final Set<String> AUTH_ERRORS = Set.of("A1002", "A1003", "A1004", "A1006", "A1008", "A1011");
    private static final Logger log = LoggerFactory.getLogger(SfClient.class);

    private final Clock clock;
    private final Map<Long, HttpClient> clients = new ConcurrentHashMap<>();

    SfClient(Clock clock) {
        this.clock = clock;
    }

    /** 买家在等的查询（预计送达）：连接超时短。 */
    JsonNode quick(CallContext ctx, String service, ObjectNode body, long timeoutMs) {
        return call(ctx, http(ctx, "connect-timeout-ms", 500), service, body, timeoutMs, false);
    }

    /** 查询、取消等可以重发的请求：超时与断网可重试。返回 {@code apiResultData} 解析后的对象。 */
    JsonNode call(CallContext ctx, String service, ObjectNode body, long timeoutMs) {
        return call(ctx, http(ctx), service, body, timeoutMs, false);
    }

    /** 下单：请求发出后没拿到明确结果的（超时、断开、5xx、读不懂的应答）都是结果未知，顺丰可能已经出单。 */
    JsonNode order(CallContext ctx, String service, ObjectNode body, long timeoutMs) {
        return call(ctx, http(ctx), service, body, timeoutMs, true);
    }

    private JsonNode call(
            CallContext ctx, HttpClient http, String service, ObjectNode body, long timeoutMs, boolean ordering) {
        ctx.checkDeadline();
        String partnerId = credential(ctx, "partnerId");
        String checkWord = credential(ctx, "checkWord");
        String msgData = JSON.writeValueAsString(body);
        String timestamp = String.valueOf(clock.millis());
        boolean standard = "standard"
                .equalsIgnoreCase(ctx.setting("sign-type").orElse("simple").trim());
        Map<String, String> form = new LinkedHashMap<>();
        form.put("partnerID", partnerId);
        form.put("requestID", UUID.randomUUID().toString());
        form.put("serviceCode", service);
        form.put("timestamp", timestamp);
        form.put("msgDigest", SfCodec.sign(msgData, timestamp, checkWord, standard));
        form.put("msgData", msgData);
        HttpRequest req = HttpRequest.newBuilder(URI.create(baseUrl(ctx)))
                .timeout(Duration.ofMillis(timeoutMs))
                .header("Content-Type", "application/x-www-form-urlencoded;charset=UTF-8")
                .POST(HttpRequest.BodyPublishers.ofString(SfCodec.form(form), StandardCharsets.UTF_8))
                .build();
        HttpResponse<String> res;
        try {
            res = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (HttpConnectTimeoutException | ConnectException e) {
            throw SpiException.retryable("sf " + service + " connect failed", e);
        } catch (IOException e) {
            throw unclear(ordering, "sf " + service + " io error", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw unclear(ordering, "sf " + service + " interrupted", e);
        }
        int s = res.statusCode();
        if (s / 100 != 2) {
            log.warn("sf {} http status {}", service, s);
            throw switch (s) {
                case 401, 403 -> SpiException.authFailed("sf " + service + " http " + s);
                case 429 -> SpiException.rateLimited("sf " + service + " http 429", null);
                default -> unclear(ordering, "sf " + service + " http " + s, null);
            };
        }
        JsonNode envelope = json(service, res.body(), ordering);
        String code = SfCodec.code(envelope.path("apiResultCode").asString(""));
        if (!"A1000".equals(code)) {
            log.warn("sf {} rejected by the gateway: {}", service, code);
            String message = "sf " + service + " gateway code " + code;
            if (AUTH_ERRORS.contains(code)) {
                throw SpiException.authFailed(message);
            }
            throw switch (code) {
                case "A1001" -> SpiException.invalidRequest(message);
                case "A1005" -> SpiException.rateLimited(message, null);
                default -> unclear(ordering, message, null);
            };
        }
        JsonNode data = envelope.path("apiResultData");
        return data.isObject() ? data : json(service, data.asString(""), ordering);
    }

    static SpiException unclear(boolean ordering, String message, Throwable cause) {
        return ordering ? SpiException.unknownOutcome(message, cause) : SpiException.retryable(message, cause);
    }

    private static JsonNode json(String service, String text, boolean ordering) {
        try {
            JsonNode n = JSON.readTree(text);
            if (n != null && n.isObject()) {
                return n;
            }
        } catch (JacksonException e) {
            // 不带原文：应答里有收寄件人信息
        }
        throw unclear(ordering, "sf " + service + " returned an unreadable response", null);
    }

    /** 业务错误码；成功返回空。 */
    static String businessError(JsonNode r) {
        String code = SfCodec.code(r.path("errorCode").asString(""));
        boolean ok = Boolean.parseBoolean(r.path("success").asString("false").trim());
        return ok && (code.isEmpty() || "S0000".equals(code)) ? null : code.isEmpty() ? "NO_CODE" : code;
    }

    static SpiException failure(String service, String code) {
        log.warn("sf {} failed: {}", service, code);
        String message = "sf " + service + " code " + code;
        return "S0003".equals(code) || "NO_CODE".equals(code)
                ? SpiException.retryable(message)
                : SpiException.invalidRequest(message);
    }

    /** {@code msgData}：文档写的是字符串，示例是对象，两种都接受。 */
    static JsonNode msgData(JsonNode r) {
        JsonNode d = r.path("msgData");
        return d.isString() ? json("msgData", d.asString(), false) : d;
    }

    static String credential(CallContext ctx, String key) {
        return ctx.credentials()
                .get(key)
                .filter(s -> !s.isBlank())
                .orElseThrow(() -> SpiException.authFailed("sf credential missing: " + key));
    }

    static String baseUrl(CallContext ctx) {
        return PluginSettings.baseUrl(ctx, "base-url", ctx.connection().isLive() ? LIVE_URL : SANDBOX_URL);
    }

    /** 打单、取消、面单、轨迹的单次请求超时。 */
    static long timeout(CallContext ctx) {
        return PluginSettings.longValue(ctx, "api-timeout-ms", 10_000);
    }

    HttpClient http(CallContext ctx) {
        return http(ctx, "api-connect-timeout-ms", 3_000);
    }

    private HttpClient http(CallContext ctx, String setting, long fallback) {
        return clients.computeIfAbsent(
                PluginSettings.longValue(ctx, setting, fallback),
                ms -> HttpClient.newBuilder()
                        .version(HttpClient.Version.HTTP_1_1)
                        .connectTimeout(Duration.ofMillis(ms))
                        .followRedirects(HttpClient.Redirect.NEVER)
                        .build());
    }
}
