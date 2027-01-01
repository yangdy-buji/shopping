package com.yuanyuan.plugin.instantkdniao;

import com.yuanyuan.common.Money;
import com.yuanyuan.pluginkit.PluginSettings;
import com.yuanyuan.spi.Address;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.HealthStatus;
import com.yuanyuan.spi.ProviderDescriptor;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.instant.CallbackPort;
import com.yuanyuan.spi.instant.CancelInstantOrderRequest;
import com.yuanyuan.spi.instant.CreateInstantOrderRequest;
import com.yuanyuan.spi.instant.DeliveryPort;
import com.yuanyuan.spi.instant.GeoPoint;
import com.yuanyuan.spi.instant.InstantCancelResult;
import com.yuanyuan.spi.instant.InstantCapability;
import com.yuanyuan.spi.instant.InstantDraft;
import com.yuanyuan.spi.instant.InstantItem;
import com.yuanyuan.spi.instant.InstantOrder;
import com.yuanyuan.spi.instant.InstantOrderOutcome;
import com.yuanyuan.spi.instant.InstantParty;
import com.yuanyuan.spi.instant.InstantProvider;
import com.yuanyuan.spi.instant.InstantQuoteRequest;
import com.yuanyuan.spi.instant.InstantQuotes;
import com.yuanyuan.spi.instant.InstantReasons;
import com.yuanyuan.spi.instant.InstantStatus;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Currency;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * 快递鸟即时配送接入包（中国站，cn-#170；即时配送接口文档 V20260409）：一个账号下多家运力（顺丰同城、闪送、达达……），所有接口同一个地址，按 interfaceType 区分。
 *
 * <ul>
 *   <li>询价 2201：一次问多家，各家单独给价或给原因；报价是预估，实际运费以状态 206 推送或查单的 actualTotalFee 为准
 *   <li>下单 2202：orderCode 一次性；重复时快递鸟只报 2004、不给原单号，查单又只认快递鸟单号，所以按结果未知处理，靠推送（带两个单号）认回来
 *   <li>取消试算 2203、取消 2204：被拒时再查一次单，分清“已取货”和“其实已取消”；接口取消成功后快递鸟不再推 500，由平台自己落状态
 *   <li>查单 2205、推送 103：状态可能从已接单倒退回待接单（骑手取消后重新派单）
 * </ul>
 *
 * 连接：凭证 {@code apiKey}（请求签名与推送验签共用）；参数 {@code customer-code}（用户 ID）、{@code couriers}（询价的运力，缺省 {@code SF_INTRA_CITY,SHANSONG}，
 * 这两家按个人业务下单，不用先建门店）、{@code goods-type} / {@code goods-category}（货品类型与三级类目，缺省 99 / 2197 其他）、{@code notify-url}（状态推送地址，随单下发，不用在快递鸟后台登记）、
 * {@code base-url}（沙箱或测试桩）、
 * {@code connect-timeout-ms} / {@code read-timeout-ms}（2000 / 5000）。日志不记报文（含收发件人与骑手信息）。
 */
public class KdniaoInstantProvider implements InstantProvider {

    public static final String CODE = "kdniao-instant";

    static final String URL = "https://api.kdniao.com/tcpapi/orderdist";
    static final String OK = "100";
    static final String FEE_PUSH = "206";

    private static final Logger log = LoggerFactory.getLogger(KdniaoInstantProvider.class);
    private static final Currency CNY = Currency.getInstance("CNY");
    private static final JsonMapper JSON = JsonMapper.builder().build();

    /** 体积必填；平台没有商品尺寸时按每千克 5000 立方厘米估。 */
    private static final BigDecimal CM3_PER_KG = new BigDecimal("5000");

    private static final int GOODS_MAX = 50;
    private static final int GOODS_NUM_MAX = 99;

    private final Clock clock;
    private final Map<Long, HttpClient> clients = new ConcurrentHashMap<>();
    private final Deliveries deliveries = new Deliveries();

    public KdniaoInstantProvider() {
        this(Clock.systemUTC());
    }

    KdniaoInstantProvider(Clock clock) {
        this.clock = clock;
    }

    @Override
    public ProviderDescriptor descriptor() {
        return new ProviderDescriptor(
                CODE,
                "快递鸟即时配送",
                "1.0",
                Set.of(
                        InstantCapability.QUOTE.name(),
                        InstantCapability.ORDER.name(),
                        InstantCapability.CANCEL.name(),
                        InstantCapability.CALLBACK.name()));
    }

    @Override
    public HealthStatus health(CallContext ctx) {
        boolean ok = PluginSettings.nonBlank(ctx, "customer-code").isPresent()
                && apiKey(ctx).isPresent();
        return ok
                ? HealthStatus.up(clock.instant())
                : HealthStatus.down("customer-code or apiKey missing", clock.instant());
    }

    @Override
    public DeliveryPort deliveries() {
        return deliveries;
    }

    @Override
    public Optional<CallbackPort> callbacks() {
        return Optional.of(this::parseCallback);
    }

    // ---------------------------------------------------------------- 询价、下单、取消、查单

    private final class Deliveries implements DeliveryPort {

        @Override
        public InstantQuotes quote(CallContext ctx, InstantQuoteRequest request) {
            List<String> couriers = request.couriers().isEmpty() ? couriers(ctx) : request.couriers();
            ObjectNode body = draft(ctx, request.draft());
            body.put(
                    "intraCode",
                    String.join(
                            ",",
                            couriers.stream()
                                    .map(KdniaoInstantCodec::toIntraCode)
                                    .toList()));
            JsonNode r = call(ctx, "2201", body, false);
            String code = text(r, "resultCode");
            List<InstantQuotes.Quote> quotes = new ArrayList<>();
            List<InstantQuotes.Unavailable> unavailable = new ArrayList<>();
            if (!OK.equals(code)) {
                String reason = businessReason("2201", code, r, false);
                couriers.forEach(c -> unavailable.add(new InstantQuotes.Unavailable(c, reason)));
                return new InstantQuotes(quotes, unavailable);
            }
            for (JsonNode item : r.path("data")) {
                String courier = KdniaoInstantCodec.toCourier(text(item, "intraCode"));
                String itemCode = text(item, "resultCode");
                Money price = money(item, "actualTotalFee")
                        .or(() -> money(item, "totalAmount"))
                        .orElse(null);
                if (courier != null && price != null && (itemCode.isEmpty() || OK.equals(itemCode))) {
                    Integer distance = number(item, "totalDistance")
                            .map(BigDecimal::intValue)
                            .orElse(null);
                    String ref = text(item, "kdnPreOrderCode");
                    quotes.add(new InstantQuotes.Quote(courier, price, distance, ref.isEmpty() ? null : ref));
                } else {
                    unavailable.add(new InstantQuotes.Unavailable(
                            courier,
                            itemCode.isEmpty() || OK.equals(itemCode)
                                    ? InstantReasons.NO_COURIER
                                    : KdniaoInstantCodec.reason(itemCode)));
                }
            }
            return new InstantQuotes(quotes, unavailable);
        }

        @Override
        public InstantOrderOutcome create(CallContext ctx, CreateInstantOrderRequest request) {
            ObjectNode body = draft(ctx, request.draft());
            body.put("orderCode", request.clientOrderNo());
            body.put("intraCode", KdniaoInstantCodec.toIntraCode(request.courier()));
            putText(body, "kdnPreOrderCode", request.quoteRef());
            putText(body, "pickupCode", request.pickupCode());
            putText(body, "remark", KdniaoInstantCodec.clean(request.remark(), 100));
            putText(
                    body,
                    "notifyUrl",
                    PluginSettings.nonBlank(ctx, "notify-url").orElse(null));
            JsonNode r = call(ctx, "2202", body, true);
            String code = text(r, "resultCode");
            String orderNo = text(r.path("data"), "kdnOrderCode");
            if (OK.equals(code)) {
                if (orderNo.isEmpty()) {
                    throw SpiException.unknownOutcome("kdniao 2202 succeeded without an order number", null);
                }
                return new InstantOrderOutcome.Created(orderNo);
            }
            if ("2004".equals(code)) {
                throw SpiException.unknownOutcome("kdniao 2202 order code was already used", null);
            }
            String reason = businessReason("2202", code, r, true);
            return new InstantOrderOutcome.Rejected(reason, "快递鸟 " + code + "：" + safeText(text(r, "reason"), body));
        }

        @Override
        public InstantCancelResult previewCancel(CallContext ctx, CancelInstantOrderRequest request) {
            return cancel(ctx, "2203", request, false);
        }

        @Override
        public InstantCancelResult cancel(CallContext ctx, CancelInstantOrderRequest request) {
            return cancel(ctx, "2204", request, true);
        }

        private InstantCancelResult cancel(
                CallContext ctx, String type, CancelInstantOrderRequest request, boolean write) {
            ObjectNode body = JSON.createObjectNode();
            body.put("kdnOrderCode", request.providerOrderNo());
            body.put("cancelType", KdniaoInstantCodec.cancelType(request.by()));
            body.put("cancelCode", KdniaoInstantCodec.cancelCode(request.reason()));
            putText(body, "cancelReason", KdniaoInstantCodec.clean(request.note(), 50));
            JsonNode r = call(ctx, type, body, write);
            String code = text(r, "resultCode");
            if (OK.equals(code)) {
                return new InstantCancelResult(
                        true, money(r.path("data"), "totalFee").orElse(null), null);
            }
            // 105 系统异常、2999 其他：可能是“当前状态不能取消”，也可能没处理完，都要查单才知道
            boolean unclear = "105".equals(code) || "2999".equals(code);
            String reason = unclear ? InstantReasons.OTHER : businessReason(type, code, r, write);
            if (InstantReasons.NOT_FOUND.equals(reason)) {
                return new InstantCancelResult(false, null, reason);
            }
            return refusedCancel(ctx, request.providerOrderNo(), reason, write && unclear);
        }

        /** 取消被拒：文档没给“已取货”的专门错误码，查一次单分清；查不到时，取消结果不明的报结果未知，其余按原来的原因返回。 */
        private InstantCancelResult refusedCancel(
                CallContext ctx, String providerOrderNo, String reason, boolean unclear) {
            InstantOrder now;
            try {
                now = query(ctx, providerOrderNo).orElse(null);
            } catch (SpiException e) {
                log.warn("kdniao order lookup after refused cancel failed: {}", e.kind());
                now = null;
            }
            if (now == null || now.status() == null) {
                if (unclear) {
                    throw SpiException.unknownOutcome("kdniao cancel result unclear and order lookup failed", null);
                }
                return new InstantCancelResult(false, null, reason);
            }
            return switch (now.status()) {
                case CANCELLED, FAILED -> new InstantCancelResult(true, now.penalty(), null);
                case DELIVERING, DELIVERED, RETURNED -> new InstantCancelResult(false, null, InstantReasons.TOO_LATE);
                case PENDING, ACCEPTED, ARRIVED -> new InstantCancelResult(false, null, reason);
            };
        }

        @Override
        public Optional<InstantOrder> query(CallContext ctx, String providerOrderNo) {
            ObjectNode body = JSON.createObjectNode();
            body.put("kdnOrderCode", providerOrderNo);
            JsonNode r = call(ctx, "2205", body, false);
            String code = text(r, "resultCode");
            if (OK.equals(code)) {
                JsonNode data = r.path("data");
                // 查单把骑手字段平铺在 data 里，推送放在 courierInfo 里
                return Optional.of(order(data, data, providerOrderNo));
            }
            String reason = businessReason("2205", code, r, false);
            if (InstantReasons.NOT_FOUND.equals(reason)) {
                return Optional.empty();
            }
            throw SpiException.businessRejected(reason, "kdniao 2205 result " + code);
        }
    }

    // ---------------------------------------------------------------- 推送

    private CallbackPort.Parsed parseCallback(CallContext ctx, Map<String, String> headers, byte[] body) {
        Map<String, String> form;
        try {
            form = KdniaoInstantCodec.parseForm(body);
        } catch (IllegalArgumentException e) {
            throw invalidCallback();
        }
        String data = form.get("requestData");
        String customerCode = PluginSettings.nonBlank(ctx, "customer-code").orElse(null);
        if (!KdniaoInstantCodec.verify(data, apiKey(ctx).orElse(null), form.get("dataSign"))
                || customerCode == null
                || !customerCode.equals(form.get("customerCode"))) {
            throw invalidCallback();
        }
        JsonNode n;
        try {
            n = JSON.readTree(data);
        } catch (JacksonException e) {
            throw invalidCallback();
        }
        if (n == null || !n.isObject()) {
            throw invalidCallback();
        }
        String status = text(n, "orderStatus");
        String orderNo = text(n, "kdnOrderCode");
        Instant now = clock.instant();
        boolean known = KdniaoInstantCodec.status(status) != null || FEE_PUSH.equals(status);
        InstantOrder order = known && !orderNo.isEmpty() ? order(n, n.path("courierInfo"), orderNo) : null;
        Instant at = number(n, "requestTime")
                .filter(ms -> ms.signum() > 0)
                .map(ms -> Instant.ofEpochMilli(ms.longValue()))
                .orElse(now);
        ObjectNode ack = JSON.createObjectNode();
        ack.put("resultCode", 100);
        ack.put("reason", "接收成功");
        ack.put("responseTime", KdniaoInstantCodec.time(now));
        ack.put("kdnOrderCode", orderNo);
        return new CallbackPort.Parsed(
                List.of(new CallbackPort.Notice(
                        status + ":" + KdniaoInstantCodec.shortDigest(data), status, at, order)),
                JSON.writeValueAsString(ack),
                "application/json");
    }

    private static SpiException invalidCallback() {
        return SpiException.invalidRequest(
                InstantReasons.CALLBACK_SIGNATURE_INVALID, "kdniao instant callback signature invalid");
    }

    // ---------------------------------------------------------------- 报文

    private static InstantOrder order(JsonNode n, JsonNode rider, String providerOrderNo) {
        InstantStatus status = KdniaoInstantCodec.status(text(n, "orderStatus"));
        String reason = null;
        String note = null;
        if (status == InstantStatus.CANCELLED) {
            reason = KdniaoInstantCodec.cancelReason(text(n, "cancelCode"));
            note = blankToNull(text(n, "cancelReason"));
        } else if (status == InstantStatus.FAILED) {
            reason = KdniaoInstantCodec.reason(text(n, "failCode"));
            note = blankToNull(text(n, "failReason"));
        }
        String name = text(rider, "courierName");
        String phone = text(rider, "courierMobile");
        return new InstantOrder(
                providerOrderNo,
                blankToNull(text(n, "orderCode")),
                status,
                KdniaoInstantCodec.toCourier(text(n, "intraCode")),
                name.isEmpty() && phone.isEmpty()
                        ? null
                        : new InstantOrder.Rider(blankToNull(name), blankToNull(phone), point(rider)),
                money(n, "actualTotalFee").orElse(null),
                money(n, "punishAmount").filter(m -> m.amount().signum() > 0).orElse(null),
                reason,
                note);
    }

    /** 骑手位置只认 GCJ-02（lbsType 2 高德、3 腾讯）；百度坐标（1）不换算，当作没有。 */
    private static GeoPoint point(JsonNode n) {
        BigDecimal lng = number(n, "longitude").orElse(null);
        BigDecimal lat = number(n, "latitude").orElse(null);
        if (lng == null || lat == null || lng.signum() == 0 || "1".equals(text(n, "lbsType"))) {
            return null;
        }
        try {
            return new GeoPoint(lng, lat);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static ObjectNode draft(CallContext ctx, InstantDraft d) {
        ObjectNode b = JSON.createObjectNode();
        if (d.storeRef() == null || d.storeRef().isBlank()) {
            // 个人业务：不用先建门店，merchantCode 按文档固定传这个字面量
            b.put("storeBusinessType", 2);
            b.put("merchantCode", "merchantCode");
        } else {
            b.put("storeBusinessType", 1);
            b.put("storeCode", d.storeRef());
        }
        b.put("productTypeCode", "B");
        b.put("appointmentType", d.pickupAt() == null ? 0 : 1);
        if (d.pickupAt() != null) {
            b.put("appointmentTime", KdniaoInstantCodec.time(d.pickupAt()));
        }
        b.put("travelWay", 0);
        b.put("deliveryType", 1);
        // 2 = 高德坐标，与平台的 GCJ-02 相同
        b.put("lbsType", 2);
        String category =
                ctx.setting("goods-category").filter(s -> s.matches("\\d{1,8}")).orElse("2197");
        b.put("goodsType", PluginSettings.longValue(ctx, "goods-type", 99));
        b.put(
                "goodsNum",
                Math.min(
                        GOODS_NUM_MAX,
                        d.items().stream().mapToInt(InstantItem::quantity).sum()));
        b.put("totalWeight", d.weightKg().setScale(2, RoundingMode.UP));
        b.put(
                "totalVolume",
                (d.volumeCm3() == null ? d.weightKg().multiply(CM3_PER_KG) : d.volumeCm3())
                        .setScale(0, RoundingMode.UP));
        b.put("insured", 0);
        putText(b, "orderName", KdniaoInstantCodec.clean(d.from().name(), 50));
        putPhone(b, "orderMobile", "orderPhone", d.from().phone());
        ArrayNode goods = b.putArray("goodsList");
        for (InstantItem i : d.items().stream().limit(GOODS_MAX).toList()) {
            String name = KdniaoInstantCodec.clean(i.name(), 50);
            goods.addObject()
                    .put("categoryThree", category)
                    .put("goodsName", name.isEmpty() ? "商品" : name)
                    .put("unit", "件")
                    .put("quantity", i.quantity())
                    .put("goodsPrice", i.unitPrice().amount());
        }
        b.set("sender", party(d.from()));
        b.set("receiver", party(d.to()));
        return b;
    }

    private static ObjectNode party(InstantParty p) {
        Address a = p.address();
        ObjectNode n = JSON.createObjectNode();
        n.put("provinceName", nullToEmpty(a.state()));
        n.put("cityName", nullToEmpty(a.city()));
        n.put("areaName", nullToEmpty(a.district()));
        n.put("address", KdniaoInstantCodec.clean(nullToEmpty(a.line1()) + " " + nullToEmpty(a.line2()), 200));
        n.put("name", KdniaoInstantCodec.clean(p.name(), 50));
        putPhone(n, "mobile", "phone", p.phone());
        n.put("longitude", p.point().longitude().setScale(5, RoundingMode.HALF_UP));
        n.put("latitude", p.point().latitude().setScale(5, RoundingMode.HALF_UP));
        return n;
    }

    private static void putPhone(ObjectNode n, String mobileField, String phoneField, String phone) {
        String digits = phone.replaceAll("^\\+?86[- ]?(?=1\\d{10}$)", "");
        n.put(digits.matches("1\\d{10}") ? mobileField : phoneField, digits);
    }

    private static void putText(ObjectNode n, String field, String value) {
        if (value != null && !value.isBlank()) {
            n.put(field, value);
        }
    }

    private static List<String> couriers(CallContext ctx) {
        return Arrays.stream(PluginSettings.nonBlank(ctx, "couriers")
                        .orElse("SF_INTRA_CITY,SHANSONG")
                        .split(","))
                .map(String::strip)
                .filter(s -> !s.isEmpty())
                .toList();
    }

    // ---------------------------------------------------------------- 调用

    /**
     * 不成功的应答：系统异常、参数不合格与签名错误抛异常，其余是业务结果，返回标准原因码。
     *
     * @param write 下单、取消：系统异常时不知道有没有生效
     */
    private static String businessReason(String type, String code, JsonNode r, boolean write) {
        // 文档没有列签名错误的错误码，按说明文字认
        if (text(r, "reason").contains("签名")) {
            throw SpiException.authFailed("kdniao " + type + " signature refused (" + code + ")");
        }
        return switch (code) {
            case "105", "2999", "" ->
                throw write
                        ? SpiException.unknownOutcome("kdniao " + type + " result " + code, null)
                        : SpiException.retryable("kdniao " + type + " result " + code);
            case "1001", "1002", "1999" ->
                throw SpiException.invalidRequest("kdniao " + type + " refused parameters (" + code + ")");
            default -> KdniaoInstantCodec.reason(code);
        };
    }

    private JsonNode call(CallContext ctx, String type, ObjectNode body, boolean write) {
        ctx.checkDeadline();
        String customerCode = PluginSettings.nonBlank(ctx, "customer-code")
                .orElseThrow(() -> SpiException.authFailed("kdniao customer-code missing"));
        String apiKey = apiKey(ctx).orElseThrow(() -> SpiException.authFailed("kdniao apiKey missing"));
        HttpRequest req = HttpRequest.newBuilder(
                        URI.create(PluginSettings.nonBlank(ctx, "base-url").orElse(URL)))
                .timeout(PluginSettings.duration(ctx, "read-timeout-ms", Duration.ofSeconds(5)))
                .header("Content-Type", "application/x-www-form-urlencoded;charset=utf-8")
                .header("User-Agent", "shop-plugin-instant-kdniao")
                .POST(HttpRequest.BodyPublishers.ofString(
                        KdniaoInstantCodec.form(customerCode, type, JSON.writeValueAsString(body), apiKey),
                        StandardCharsets.UTF_8))
                .build();
        HttpResponse<String> res;
        try {
            res = http(ctx).send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (HttpConnectTimeoutException | ConnectException e) {
            throw SpiException.notSent("kdniao " + type + " connect failed", e);
        } catch (IOException e) {
            throw failure(write, "kdniao " + type + " " + e.getClass().getSimpleName(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw failure(write, "kdniao " + type + " interrupted", e);
        }
        int s = res.statusCode();
        if (s == 429) {
            throw SpiException.rateLimited("kdniao " + type + " 429", null);
        }
        if (s == 401 || s == 403) {
            throw SpiException.authFailed("kdniao " + type + " " + s);
        }
        if (s / 100 != 2) {
            throw failure(write, "kdniao " + type + " http " + s, null);
        }
        try {
            JsonNode n = JSON.readTree(res.body());
            if (n != null && n.isObject()) {
                return n;
            }
        } catch (JacksonException e) {
            // 异常里带报文片段，不往外传
            log.warn("kdniao {} returned non-json", type);
        }
        throw failure(write, "kdniao " + type + " returned an unexpected body", null);
    }

    private static SpiException failure(boolean write, String message, Throwable cause) {
        return write ? SpiException.unknownOutcome(message, cause) : SpiException.retryable(message, cause);
    }

    private HttpClient http(CallContext ctx) {
        return clients.computeIfAbsent(
                PluginSettings.longValue(ctx, "connect-timeout-ms", 2000),
                ms -> HttpClient.newBuilder()
                        .version(HttpClient.Version.HTTP_1_1)
                        .connectTimeout(Duration.ofMillis(ms))
                        .followRedirects(HttpClient.Redirect.NEVER)
                        .build());
    }

    private static Optional<String> apiKey(CallContext ctx) {
        return ctx.credentials().get("apiKey").filter(s -> !s.isBlank());
    }

    /** 服务商说明给运营看：去掉请求里的姓名、地址与长数字，免得把收件人信息带出来。 */
    private static String safeText(String text, ObjectNode body) {
        String out = text;
        for (String side : List.of("sender", "receiver")) {
            for (String field : List.of("address", "name", "mobile", "phone")) {
                String v = text(body.path(side), field);
                if (!v.isEmpty()) {
                    out = out.replace(v, "***");
                }
            }
        }
        return KdniaoInstantCodec.clean(out.replaceAll("\\d{7,}", "***"), 80);
    }

    private static String text(JsonNode n, String field) {
        return n.path(field).asString("").strip();
    }

    private static Optional<BigDecimal> number(JsonNode n, String field) {
        try {
            String s = text(n, field);
            return s.isEmpty() ? Optional.empty() : Optional.of(new BigDecimal(s));
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }

    private static Optional<Money> money(JsonNode n, String field) {
        return number(n, field)
                .filter(v -> v.signum() >= 0)
                .map(v -> Money.of(v.setScale(2, RoundingMode.HALF_UP), CNY));
    }

    private static String blankToNull(String s) {
        return s.isEmpty() ? null : s;
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }
}
