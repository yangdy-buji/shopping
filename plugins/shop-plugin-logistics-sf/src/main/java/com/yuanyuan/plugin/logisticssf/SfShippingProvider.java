package com.yuanyuan.plugin.logisticssf;

import com.yuanyuan.common.Money;
import com.yuanyuan.pluginkit.PluginSettings;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.HealthStatus;
import com.yuanyuan.spi.ProviderDescriptor;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.logistics.AddressVerificationPort;
import com.yuanyuan.spi.logistics.DeliveryTime;
import com.yuanyuan.spi.logistics.DeliveryTimePort;
import com.yuanyuan.spi.logistics.DeliveryTimeRequest;
import com.yuanyuan.spi.logistics.HandoverPort;
import com.yuanyuan.spi.logistics.LabelPort;
import com.yuanyuan.spi.logistics.RatePort;
import com.yuanyuan.spi.logistics.ShippingCapability;
import com.yuanyuan.spi.logistics.ShippingCost;
import com.yuanyuan.spi.logistics.ShippingCostPort;
import com.yuanyuan.spi.logistics.ShippingProvider;
import com.yuanyuan.spi.logistics.ShippingReasons;
import com.yuanyuan.spi.logistics.TrackingPort;
import com.yuanyuan.spi.logistics.WebhookPort;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Currency;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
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
 * 顺丰开放平台接入包（cn-#126）：目前能查时效与实际运费；打单与轨迹还没实现，补齐前不能设为当前物流提供方（同一站点同一时间只用一家）。
 *
 * <ul>
 *   <li>预计送达 {@code EXP_RECE_QUERY_DELIVERTM}：按寄件市、收件市、揽收时间与重量查，不要价格；取连接参数 {@code business-type}
 *       对应产品的 {@code deliverTime}（最晚送达点；给了两个不同时间时取最早与最晚）
 *   <li>实际运费 {@code EXP_RECE_QUERY_SFWAYBILL}：按运单号查清单费用与计费重量；运单须由绑定在本应用上的月结卡号寄出；
 *       未揽收（8148）与查不到（8149）当作还没有计费
 * </ul>
 *
 * 连接：凭证 {@code partnerId}（顾客编码）、{@code checkWord}（校验码）、{@code monthlyCard}（月结卡号，可空，查时效时带上）；
 * 参数 {@code business-type}（缺省 2 标快）、{@code sign-type}（{@code simple} 缺省 / {@code standard}）、{@code base-url}（填了就发到这里，
 * 测试或换网关用；不填按连接环境取生产或沙箱）、{@code connect-timeout-ms}（500）、{@code read-timeout-ms}（查时效，1500）、
 * {@code cost-timeout-ms}（查运费，10000）。
 *
 * <p>日志与异常说明只带接口名和错误码：应答里有收寄件人信息，错误文字会回显顾客编码。
 */
public class SfShippingProvider implements ShippingProvider {

    public static final String CODE = "sf";
    static final String CARRIER = "SF";
    static final String LIVE_URL = "https://sfapi.sf-express.com/std/service";
    static final String SANDBOX_URL = "https://sfapi-sbox.sf-express.com/std/service";
    static final String DELIVERY_TIME = "EXP_RECE_QUERY_DELIVERTM";
    static final String WAYBILL_FEE = "EXP_RECE_QUERY_SFWAYBILL";

    static final Set<String> CAPABILITIES =
            Set.of(ShippingCapability.DELIVERY_TIME.name(), ShippingCapability.SHIPPING_COST.name());

    /** 优惠与减免类费用：文档没有写明金额正负，一律按减项算。 */
    static final Set<String> DISCOUNTS = Set.of("51", "102", "109", "113", "125", "126", "135");

    /** 代收货款：替卖家收的钱，不是运费。 */
    static final Set<String> COLLECTIONS = Set.of("4", "5", "44");

    /** 还没有计费：8148 未揽收、8149 查不到运单。 */
    static final Set<String> NOT_BILLED = Set.of("8148", "8149");

    private static final Set<String> AUTH_ERRORS = Set.of("A1002", "A1003", "A1004", "A1006", "A1008", "A1011");
    private static final Currency CNY = Currency.getInstance("CNY");
    private static final Logger log = LoggerFactory.getLogger(SfShippingProvider.class);
    static final JsonMapper JSON = JsonMapper.builder().build();

    private final Clock clock;
    private final Map<Long, HttpClient> clients = new ConcurrentHashMap<>();

    public SfShippingProvider() {
        this(Clock.systemUTC());
    }

    SfShippingProvider(Clock clock) {
        this.clock = clock;
    }

    @Override
    public ProviderDescriptor descriptor() {
        return new ProviderDescriptor(CODE, "顺丰开放平台", "1.4", CAPABILITIES);
    }

    /** 顾客编码与校验码齐全才 UP（不访问顺丰）。 */
    @Override
    public HealthStatus health(CallContext ctx) {
        return PluginSettings.present(ctx.credentials().get("partnerId"))
                        && PluginSettings.present(ctx.credentials().get("checkWord"))
                ? HealthStatus.up(clock.instant())
                : HealthStatus.down("partnerId or checkWord missing", clock.instant());
    }

    @Override
    public Set<String> carriers() {
        return Set.of(CARRIER);
    }

    @Override
    public Optional<RatePort> rates() {
        return Optional.empty();
    }

    @Override
    public Optional<LabelPort> labels() {
        return Optional.empty();
    }

    @Override
    public Optional<TrackingPort> tracking() {
        return Optional.empty();
    }

    @Override
    public Optional<HandoverPort> handover() {
        return Optional.empty();
    }

    @Override
    public Optional<AddressVerificationPort> addresses() {
        return Optional.empty();
    }

    @Override
    public Optional<DeliveryTimePort> deliveryTimes() {
        return Optional.of(this::deliveryTime);
    }

    @Override
    public Optional<ShippingCostPort> costs() {
        return Optional.of(this::cost);
    }

    /** 本包不收推送：任何请求都按验签失败拒绝。 */
    @Override
    public WebhookPort webhooks() {
        return (ctx, request) -> {
            throw SpiException.invalidRequest(ShippingReasons.WEBHOOK_SIGNATURE_INVALID, "sf does not push events");
        };
    }

    // ---------------------------------------------------------------- 预计送达

    private Optional<DeliveryTime> deliveryTime(CallContext ctx, DeliveryTimeRequest q) {
        String product = PluginSettings.nonBlank(ctx, "business-type").orElse("2");
        ObjectNode body = JSON.createObjectNode();
        body.put("businessType", product);
        BigDecimal kg = SfCodec.kg(q.weightOz());
        if (kg != null) {
            body.put("weight", kg);
        }
        body.put("consignedTime", SfCodec.time(q.pickupAt()));
        body.put("searchPrice", "0");
        body.set("srcAddress", place(q.from()));
        body.set("destAddress", place(q.to()));
        ctx.credentials().get("monthlyCard").filter(s -> !s.isBlank()).ifPresent(v -> body.put("monthlyCard", v));
        JsonNode r = call(ctx, DELIVERY_TIME, body, PluginSettings.longValue(ctx, "read-timeout-ms", 1500));
        String error = businessError(r);
        if (error != null) {
            throw failure(DELIVERY_TIME, error);
        }
        JsonNode picked = pick(msgData(r).path("deliverTmDto"), product);
        List<Instant> times = picked == null
                ? List.of()
                : SfCodec.times(picked.path("deliverTime").asString(""));
        // 早于揽收时间的结果无效（沙箱对任何城市都返回 2020 年的固定时间）
        return times.isEmpty() || times.getFirst().isBefore(q.pickupAt())
                ? Optional.empty()
                : Optional.of(new DeliveryTime(CARRIER, product, times.getFirst(), times.getLast()));
    }

    private static ObjectNode place(DeliveryTimeRequest.Place p) {
        return JSON.createObjectNode().put("province", SfCodec.province(p)).put("city", p.city());
    }

    /** 只取产品代码一致的一条：查标快（2）时顺丰还会带回同一时效的其他产品（如 113 便利封 / 袋），不能取第一条。没有一致的返回空。 */
    private static JsonNode pick(JsonNode list, String product) {
        for (JsonNode n : list) {
            if (product.equals(n.path("businessType").asString(""))) {
                return n;
            }
        }
        return null;
    }

    // ---------------------------------------------------------------- 实际运费

    private Optional<ShippingCost> cost(CallContext ctx, String carrierCode, String trackingNo) {
        if (!CARRIER.equals(carrierCode) || trackingNo == null || trackingNo.isBlank()) {
            throw SpiException.invalidRequest("sf waybill fee needs an SF waybill");
        }
        ObjectNode body = JSON.createObjectNode();
        body.put("trackingType", "2");
        body.put("trackingNum", trackingNo);
        JsonNode r = call(ctx, WAYBILL_FEE, body, PluginSettings.longValue(ctx, "cost-timeout-ms", 10_000));
        String error = businessError(r);
        if (error != null) {
            if (NOT_BILLED.contains(error)) {
                return Optional.empty();
            }
            throw failure(WAYBILL_FEE, error);
        }
        JsonNode data = msgData(r);
        JsonNode info = data.path("waybillInfo");
        String waybill = info.path("waybillNo").asString("");
        if (!waybill.isBlank() && !waybill.equals(trackingNo)) {
            throw SpiException.retryable("sf " + WAYBILL_FEE + " returned another waybill");
        }
        BigDecimal total = total(data.path("waybillFeeList"));
        if (total.signum() <= 0) {
            // 清单还没有费用：以后再查，不当成 0 元运费
            return Optional.empty();
        }
        return Optional.of(new ShippingCost(
                CARRIER, trackingNo, Money.of(total, CNY), SfCodec.ounces(decimal(info.path("meterageWeightQty")))));
    }

    /** 寄件方承担的合计：不含到付与代收货款，优惠按减项。 */
    static BigDecimal total(JsonNode fees) {
        BigDecimal sum = BigDecimal.ZERO;
        for (JsonNode f : fees) {
            String type = f.path("type").asString("").trim();
            BigDecimal v = decimal(f.path("value"));
            if (v == null
                    || COLLECTIONS.contains(type)
                    || "2".equals(f.path("paymentTypeCode").asString("").trim())) {
                continue;
            }
            sum = DISCOUNTS.contains(type) ? sum.subtract(v.abs()) : sum.add(v);
        }
        return sum.setScale(2, java.math.RoundingMode.HALF_UP);
    }

    private static BigDecimal decimal(JsonNode n) {
        String s = n.asString("").trim();
        if (s.isEmpty()) {
            return null;
        }
        try {
            return new BigDecimal(s);
        } catch (NumberFormatException e) {
            throw SpiException.retryable("sf returned a non-numeric amount");
        }
    }

    // ---------------------------------------------------------------- 调用

    /** 发一次请求，返回业务应答（{@code apiResultData} 解析后的对象）。两个接口都是只读查询，超时与断网都可以重试。 */
    private JsonNode call(CallContext ctx, String service, ObjectNode body, long timeoutMs) {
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
        HttpRequest req = HttpRequest.newBuilder(URI.create(
                        PluginSettings.baseUrl(ctx, "base-url", ctx.connection().isLive() ? LIVE_URL : SANDBOX_URL)))
                .timeout(Duration.ofMillis(timeoutMs))
                .header("Content-Type", "application/x-www-form-urlencoded;charset=UTF-8")
                .POST(HttpRequest.BodyPublishers.ofString(SfCodec.form(form), StandardCharsets.UTF_8))
                .build();
        HttpResponse<String> res;
        try {
            res = http(ctx).send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw SpiException.retryable("sf " + service + " io error", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw SpiException.retryable("sf " + service + " interrupted", e);
        }
        int s = res.statusCode();
        if (s / 100 != 2) {
            log.warn("sf {} http status {}", service, s);
            throw switch (s) {
                case 401, 403 -> SpiException.authFailed("sf " + service + " http " + s);
                case 429 -> SpiException.rateLimited("sf " + service + " http 429", null);
                default -> SpiException.retryable("sf " + service + " http " + s);
            };
        }
        JsonNode envelope = json(service, res.body());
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
                default -> SpiException.retryable(message);
            };
        }
        JsonNode data = envelope.path("apiResultData");
        return data.isObject() ? data : json(service, data.asString(""));
    }

    private static JsonNode json(String service, String text) {
        try {
            JsonNode n = JSON.readTree(text);
            if (n != null && n.isObject()) {
                return n;
            }
        } catch (JacksonException e) {
            // 不带原文：应答里有收寄件人信息
        }
        throw SpiException.retryable("sf " + service + " returned an unreadable response");
    }

    /** 业务错误码；成功返回空。 */
    private static String businessError(JsonNode r) {
        String code = SfCodec.code(r.path("errorCode").asString(""));
        boolean ok = Boolean.parseBoolean(r.path("success").asString("false").trim());
        return ok && (code.isEmpty() || "S0000".equals(code)) ? null : code.isEmpty() ? "NO_CODE" : code;
    }

    private static SpiException failure(String service, String code) {
        log.warn("sf {} failed: {}", service, code);
        String message = "sf " + service + " code " + code;
        return "S0003".equals(code) || "NO_CODE".equals(code)
                ? SpiException.retryable(message)
                : SpiException.invalidRequest(message);
    }

    /** {@code msgData}：文档写的是字符串，示例是对象，两种都接受。 */
    private static JsonNode msgData(JsonNode r) {
        JsonNode d = r.path("msgData");
        return d.isString() ? json("msgData", d.asString()) : d;
    }

    private static String credential(CallContext ctx, String key) {
        return ctx.credentials()
                .get(key)
                .filter(s -> !s.isBlank())
                .orElseThrow(() -> SpiException.authFailed("sf credential missing: " + key));
    }

    private HttpClient http(CallContext ctx) {
        return clients.computeIfAbsent(
                PluginSettings.longValue(ctx, "connect-timeout-ms", 500),
                ms -> HttpClient.newBuilder()
                        .version(HttpClient.Version.HTTP_1_1)
                        .connectTimeout(Duration.ofMillis(ms))
                        .followRedirects(HttpClient.Redirect.NEVER)
                        .build());
    }
}
