package com.yuanyuan.plugin.logisticseasypost;

import com.yuanyuan.pluginkit.PluginSettings;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.HealthStatus;
import com.yuanyuan.spi.ProviderDescriptor;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.logistics.AddressCheck;
import com.yuanyuan.spi.logistics.AddressVerification;
import com.yuanyuan.spi.logistics.AddressVerificationPort;
import com.yuanyuan.spi.logistics.CreateShipmentRequest;
import com.yuanyuan.spi.logistics.HandoverPort;
import com.yuanyuan.spi.logistics.HandoverResult;
import com.yuanyuan.spi.logistics.LabelPort;
import com.yuanyuan.spi.logistics.PurchasedLabel;
import com.yuanyuan.spi.logistics.RatePort;
import com.yuanyuan.spi.logistics.RateQuote;
import com.yuanyuan.spi.logistics.ShipmentDirection;
import com.yuanyuan.spi.logistics.ShipmentDraft;
import com.yuanyuan.spi.logistics.ShipmentOutcome;
import com.yuanyuan.spi.logistics.ShippingCapability;
import com.yuanyuan.spi.logistics.ShippingNotification;
import com.yuanyuan.spi.logistics.ShippingProvider;
import com.yuanyuan.spi.logistics.ShippingReasons;
import com.yuanyuan.spi.logistics.ShippingSettings;
import com.yuanyuan.spi.logistics.TrackingEvent;
import com.yuanyuan.spi.logistics.TrackingPort;
import com.yuanyuan.spi.logistics.VoidResult;
import com.yuanyuan.spi.logistics.VoidStatus;
import com.yuanyuan.spi.logistics.WebhookPort;
import com.yuanyuan.spi.logistics.WebhookRequest;
import java.io.IOException;
import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * EasyPost 接入包（平台 SPI 计划 M3）：从平台迁移前的 channel-logistics {@code EasyPostLogisticsProvider} 与 {@code EasyPostAddressVerifier} 移植，
 * 请求形态逐项不变（{@code EasyPostWireParityTest} 对照迁移前录制的 {@code easypost/wire-golden.txt}）：
 *
 * <ul>
 *   <li>比价：POST /v2/shipments 返回 rates；rateId 编码为 "shp|rate"，购买时定位 Shipment
 *   <li>购买：POST /v2/shipments/{id}/buy（可带 insurance）；未带报价时先比价取最低价；退货 is_return = true，地址按原发货单传入，由 EasyPost 对调收发件人
 *   <li>查已购：GET /v2/shipments/{id}（404 为没买到）；面单下载用不带认证的独立客户端（按 {@code label-fetch-base-url} 改写 host，跟随重定向）
 *   <li>作废：POST /v2/shipments/{id}/refund（SHIPMENT.REFUND.UNAVAILABLE 视为已提交，其余 4xx 为被拒）
 *   <li>轨迹：POST /v2/trackers（订阅与查询共用；同一运单号返回已有 tracker）
 *   <li>交接：POST /v2/scan_forms；模拟服务未实现（404）或 UPS（422）时返回空引用，由履约本地生成交接批次
 *   <li>地址校验：POST /v2/addresses，verify = ["delivery"]
 *   <li>webhook：X-Hmac-Signature 验签（连接凭证 {@code webhookSecret}）+ 标准化
 * </ul>
 *
 * 错误分类：面单被拒（402 → INSUFFICIENT_BALANCE；400 / 422 地址类 → ADDRESS_INVALID；其他 400 / 422 → CARRIER_REJECTED）是购买的结果，
 * 在比价与轨迹上是 {@code BUSINESS_REJECTED}；401 / 403 → AUTH_FAILED；429 → RATE_LIMITED；连不上 → RETRYABLE；购买的超时、5xx、空响应与「没有面单」
 * → UNKNOWN_OUTCOME（可能已经买到，平台下次先查已购），其余操作 → 超时 UNKNOWN_OUTCOME、其他 RETRYABLE。地址校验的 400 / 404 / 422 →
 * INVALID_REQUEST（不计入熔断）。HTTP 用 JDK {@link HttpClient}，固定 HTTP/1.1（dev 为明文 easypost-mock，默认 HTTP_2 会发 h2c 升级，iteration-5 #591）；
 * 不重试。日志不打印请求体（含收件人）。
 *
 * <p>连接：凭证 {@code apiKey}（为空时仍发出请求，认证为 {@code missing}，与迁移前一致）、{@code webhookSecret}；参数 {@code base-url}（缺省
 * https://api.easypost.com）、{@code label-fetch-base-url}、{@code connect-timeout} / {@code read-timeout}（缺省 3 / 10 秒）、
 * {@code address-connect-timeout} / {@code address-read-timeout}（缺省 2 / 3 秒），时长写 ISO-8601（如 {@code PT3S}）或毫秒数；
 * 承运商映射 {@code carrier-mapping}（平台下发的 JSON，标准码 → EasyPost 码）。
 */
public class EasyPostShippingProvider implements ShippingProvider {

    /** 提供方 code（= 运行时熔断名，与迁移前的渠道名一致；收件箱与外呼日志也按它作键）。 */
    public static final String CODE = "easypost";

    private static final Logger log = LoggerFactory.getLogger(EasyPostShippingProvider.class);

    /** 逐项列出：契约以后加新能力时不会被误当成 EasyPost 也有（cn-#126）。 */
    static final Set<String> CAPABILITIES = Stream.of(
                    ShippingCapability.LABEL,
                    ShippingCapability.RETURN_LABEL,
                    ShippingCapability.VOID,
                    ShippingCapability.TRACKING,
                    ShippingCapability.TRACKING_PUSH,
                    ShippingCapability.RATE,
                    ShippingCapability.ADDRESS,
                    ShippingCapability.HANDOVER)
            .map(Enum::name)
            .collect(Collectors.toUnmodifiableSet());

    static final Set<String> CARRIERS = Set.of("USPS", "UPS");
    static final String DEFAULT_BASE_URL = "https://api.easypost.com";

    /**
     * 面单下载单独一个客户端：面单地址在第三方主机上，不能带 EasyPost 的 Basic 认证。HTTP/1.1、连接 3 秒、读取 10 秒、跟随重定向
     * （同迁移前，验证修复 iteration-5 #591）。
     */
    private static final HttpClient LABEL_HTTP = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(3))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    private static final Duration LABEL_READ_TIMEOUT = Duration.ofSeconds(10);

    private final Clock clock;
    private final JsonMapper json = JsonMapper.builder().build();
    private final Map<Duration, HttpClient> clients = new ConcurrentHashMap<>();
    private final Map<String, CarrierMapping> mappings = new ConcurrentHashMap<>();
    private final Rates rates = new Rates();
    private final Labels labels = new Labels();
    private final Tracking tracking = new Tracking();
    private final Handover handover = new Handover();
    private final Addresses addresses = new Addresses();
    private final Webhooks webhooks = new Webhooks();

    /** ServiceLoader 用的无参构造。 */
    public EasyPostShippingProvider() {
        this(Clock.systemUTC());
    }

    EasyPostShippingProvider(Clock clock) {
        this.clock = clock;
    }

    @Override
    public ProviderDescriptor descriptor() {
        return new ProviderDescriptor(CODE, "EasyPost", "1.0", CAPABILITIES);
    }

    /** 只看本连接的 API 密钥是否配置（不访问 EasyPost）。 */
    @Override
    public HealthStatus health(CallContext ctx) {
        return ctx.credentials().get("apiKey").filter(s -> !s.isBlank()).isPresent()
                ? HealthStatus.up(clock.instant())
                : HealthStatus.down("apiKey missing", clock.instant());
    }

    @Override
    public Set<String> carriers() {
        return CARRIERS;
    }

    @Override
    public Optional<RatePort> rates() {
        return Optional.of(rates);
    }

    @Override
    public Optional<LabelPort> labels() {
        return Optional.of(labels);
    }

    @Override
    public Optional<TrackingPort> tracking() {
        return Optional.of(tracking);
    }

    @Override
    public Optional<HandoverPort> handover() {
        return Optional.of(handover);
    }

    @Override
    public Optional<AddressVerificationPort> addresses() {
        return Optional.of(addresses);
    }

    @Override
    public WebhookPort webhooks() {
        return webhooks;
    }

    // ---------------------------------------------------------------- 端口

    private final class Rates implements RatePort {
        @Override
        public List<RateQuote> quote(CallContext ctx, ShipmentDraft draft) {
            try {
                return doQuote(ctx, draft);
            } catch (Rejection r) {
                throw r.toSpi();
            }
        }
    }

    private List<RateQuote> doQuote(CallContext ctx, ShipmentDraft draft) {
        CarrierMapping m = mapping(ctx);
        JsonNode shipment = post(ctx, "/v2/shipments", Map.of("shipment", shipmentBody(draft)), "quote", false);
        return EasyPostCodec.rates(shipment, draft.candidateServices(), m::standard);
    }

    private final class Labels implements LabelPort {

        @Override
        public ShipmentOutcome createShipment(CallContext ctx, CreateShipmentRequest request) {
            CarrierMapping m = mapping(ctx);
            try {
                String rateRef = request.rateId();
                if (rateRef == null || !rateRef.contains("|")) {
                    List<RateQuote> quotes = doQuote(ctx, request.draft());
                    if (quotes.isEmpty()) {
                        return new ShipmentOutcome.Rejected(ShippingReasons.NO_RATE, null);
                    }
                    rateRef = quotes.getFirst().rateId();
                }
                String shipmentId = rateRef.substring(0, rateRef.indexOf('|'));
                String rateId = rateRef.substring(rateRef.indexOf('|') + 1);
                Map<String, Object> body = new LinkedHashMap<>();
                body.put("rate", Map.of("id", rateId));
                if (request.draft() != null
                        && request.draft().options() != null
                        && request.draft().options().insuranceAmount() != null) {
                    body.put(
                            "insurance",
                            request.draft().options().insuranceAmount().toPlainString());
                }
                JsonNode bought = post(ctx, "/v2/shipments/" + shipmentId + "/buy", body, "buy", true);
                PurchasedLabel label = EasyPostCodec.purchased(bought, m::standard);
                if (label == null) {
                    log.warn("easypost buy returned no postage label: shipment={}", shipmentId);
                    throw SpiException.unknownOutcome("easypost returned no postage label for " + shipmentId, null);
                }
                return new ShipmentOutcome.Purchased(label);
            } catch (Rejection r) {
                return new ShipmentOutcome.Rejected(r.reason, r.providerCode);
            }
        }

        @Override
        public Optional<PurchasedLabel> findPurchased(CallContext ctx, String providerShipmentId) {
            CarrierMapping m = mapping(ctx);
            Reply reply = send(ctx, "GET", "/v2/shipments/" + providerShipmentId, null, labelTimeouts(ctx), "lookup");
            if (reply.status() == 404) {
                return Optional.empty();
            }
            if (!reply.ok()) {
                throw failure("lookup", reply, false);
            }
            JsonNode s = parse(reply, "lookup", false);
            return Optional.ofNullable(s == null ? null : EasyPostCodec.purchased(s, m::standard));
        }

        @Override
        public byte[] downloadLabel(CallContext ctx, String labelUrl) {
            String url = labelUrl;
            String fetchBase = ctx.setting("label-fetch-base-url").orElse("");
            if (!fetchBase.isBlank()) {
                URI u = URI.create(labelUrl);
                url = fetchBase.replaceAll("/+$", "") + u.getRawPath();
            }
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                    .timeout(LABEL_READ_TIMEOUT)
                    .GET()
                    .build();
            try {
                HttpResponse<byte[]> response = LABEL_HTTP.send(request, HttpResponse.BodyHandlers.ofByteArray());
                if (response.statusCode() >= 400) {
                    log.warn("easypost label unavailable: status={}", response.statusCode());
                    throw SpiException.retryable("label download failed with status " + response.statusCode());
                }
                return response.body() == null ? new byte[0] : response.body();
            } catch (IOException e) {
                throw transport("label", e, false);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw SpiException.unknownOutcome("interrupted", e);
            }
        }

        @Override
        public VoidResult voidShipment(CallContext ctx, String providerShipmentId) {
            Reply reply = send(
                    ctx,
                    "POST",
                    "/v2/shipments/" + providerShipmentId + "/refund",
                    Map.of(),
                    labelTimeouts(ctx),
                    "void");
            if (reply.ok()) {
                JsonNode s = parse(reply, "void", false);
                VoidStatus st = EasyPostCodec.voidStatus(s == null ? null : EasyPostCodec.text(s, "refund_status"));
                return new VoidResult(st == VoidStatus.NONE ? VoidStatus.SUBMITTED : st, null);
            }
            String code = errorCode(reply);
            if ("SHIPMENT.REFUND.UNAVAILABLE".equals(code)) {
                return new VoidResult(VoidStatus.SUBMITTED, "refund already requested");
            }
            if (reply.status() >= 400 && reply.status() < 500) {
                return new VoidResult(VoidStatus.REJECTED, code);
            }
            throw failure("void", reply, false);
        }
    }

    private final class Tracking implements TrackingPort {
        @Override
        public void subscribe(CallContext ctx, String carrierCode, String trackingNo) {
            tracker(ctx, mapping(ctx), carrierCode, trackingNo);
        }

        @Override
        public List<TrackingEvent> query(CallContext ctx, String carrierCode, String trackingNo) {
            CarrierMapping m = mapping(ctx);
            return EasyPostCodec.trackingEvents(tracker(ctx, m, carrierCode, trackingNo), m::standard);
        }
    }

    private JsonNode tracker(CallContext ctx, CarrierMapping m, String carrierCode, String trackingNo) {
        Map<String, Object> t = new LinkedHashMap<>();
        t.put("tracking_code", trackingNo);
        if (carrierCode != null && !carrierCode.isBlank() && !"OTHER".equals(carrierCode)) {
            t.put("carrier", m.provider(carrierCode));
        }
        try {
            return post(ctx, "/v2/trackers", Map.of("tracker", t), "tracker", false);
        } catch (Rejection r) {
            throw r.toSpi();
        }
    }

    private final class Handover implements HandoverPort {
        @Override
        public HandoverResult createHandover(CallContext ctx, List<String> providerShipmentIds) {
            List<Map<String, String>> shipments =
                    providerShipmentIds.stream().map(id -> Map.of("id", id)).toList();
            Reply reply =
                    send(ctx, "POST", "/v2/scan_forms", Map.of("shipments", shipments), labelTimeouts(ctx), "handover");
            if (!reply.ok()) {
                // 模拟服务未实现 scan_forms（404）；UPS 包裹不适用 ScanForm（422）：返回空引用，履约照常生成本地交接批次
                log.info("easypost scan form not created: status={} code={}", reply.status(), errorCode(reply));
                return new HandoverResult(null, null);
            }
            JsonNode f = parse(reply, "handover", false);
            return f == null
                    ? new HandoverResult(null, null)
                    : new HandoverResult(EasyPostCodec.text(f, "id"), EasyPostCodec.text(f, "form_url"));
        }
    }

    private final class Addresses implements AddressVerificationPort {
        @Override
        public AddressVerification verify(CallContext ctx, AddressCheck address) {
            Reply reply = send(
                    ctx,
                    "POST",
                    "/v2/addresses",
                    Map.of("address", EasyPostCodec.verifyAddress(address), "verify", List.of("delivery")),
                    addressTimeouts(ctx),
                    "address");
            if (!reply.ok()) {
                int status = reply.status();
                if (status == 401 || status == 403) {
                    throw SpiException.authFailed("easypost address verification: status " + status);
                }
                if (status == 429) {
                    throw SpiException.rateLimited("easypost address verification: status 429", null);
                }
                if (status >= 500) {
                    throw SpiException.retryable("easypost address verification: status " + status);
                }
                // 请求本身有问题（400、404、422……）：不是渠道故障，不计入熔断；平台照常跳过校验
                throw SpiException.invalidRequest("easypost address verification: status " + status);
            }
            JsonNode body = parse(reply, "address", false);
            if (body == null) {
                throw SpiException.retryable("easypost address verification: empty response");
            }
            return EasyPostCodec.verification(address, body);
        }
    }

    private final class Webhooks implements WebhookPort {
        @Override
        public ShippingNotification parse(CallContext ctx, WebhookRequest request) {
            String secret = ctx.credentials().get("webhookSecret").orElse(null);
            String header = request.headers().get(EasyPostSignature.HEADER);
            if (!EasyPostSignature.verify(secret, header, request.body())) {
                throw SpiException.invalidRequest(
                        ShippingReasons.WEBHOOK_SIGNATURE_INVALID, "easypost webhook signature invalid");
            }
            JsonNode event;
            try {
                event = json.readTree(request.body());
            } catch (JacksonException e) {
                throw SpiException.invalidRequest(
                        ShippingReasons.WEBHOOK_SIGNATURE_INVALID, "easypost webhook body is not an event");
            }
            if (event == null || !event.isObject()) {
                throw SpiException.invalidRequest(
                        ShippingReasons.WEBHOOK_SIGNATURE_INVALID, "easypost webhook body is not an event");
            }
            return EasyPostCodec.notification(event, mapping(ctx)::standard);
        }
    }

    // ---------------------------------------------------------------- 请求组装

    private Map<String, Object> shipmentBody(ShipmentDraft d) {
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("to_address", EasyPostCodec.address(d.to()));
        s.put("from_address", EasyPostCodec.address(d.from()));
        Map<String, Object> parcel = new LinkedHashMap<>();
        if (d.parcel().lengthIn() != null) {
            parcel.put("length", d.parcel().lengthIn());
            parcel.put("width", d.parcel().widthIn());
            parcel.put("height", d.parcel().heightIn());
        }
        parcel.put("weight", d.parcel().weightOz());
        s.put("parcel", parcel);
        s.put("is_return", d.direction() == ShipmentDirection.RETURN);
        Map<String, Object> options = new HashMap<>();
        options.put("label_format", "PDF");
        options.put("label_size", "4x6");
        if (d.options() != null) {
            if (d.options().signature()) {
                options.put("delivery_confirmation", "SIGNATURE");
            }
            if (d.options().hazmatClass() != null) {
                options.put(
                        "hazmat",
                        EasyPostCodec.hazmat(d.options().hazmatClass(), d.direction() == ShipmentDirection.RETURN));
            }
            if (d.options().labelRemark() != null && !d.options().labelRemark().isBlank()) {
                String remark = d.options().labelRemark().trim();
                options.put("print_custom_1", remark.length() > 30 ? remark.substring(0, 30) : remark);
            }
        }
        s.put("options", options);
        return s;
    }

    // ---------------------------------------------------------------- HTTP

    record Reply(int status, String body) {
        boolean ok() {
            return status >= 200 && status < 300;
        }
    }

    record Timeouts(Duration connect, Duration read) {}

    /** 面单被拒（地址、余额、承运商）：在购买里是结果，在比价与轨迹里是 BUSINESS_REJECTED。 */
    static final class Rejection extends RuntimeException {
        final String reason;
        final String providerCode;

        Rejection(String reason, String providerCode) {
            super(reason + (providerCode == null ? "" : " (" + providerCode + ")"), null, false, false);
            this.reason = reason;
            this.providerCode = providerCode;
        }

        /** 原因码进 {@code reasonCode}，EasyPost 的错误码作消息（平台放进错误详情的 providerCode）。 */
        SpiException toSpi() {
            return SpiException.businessRejected(reason, providerCode == null ? reason : providerCode);
        }
    }

    /** POST 返回 JSON；被拒抛 {@link Rejection}，其余失败按分类抛 {@link SpiException}。{@code buy} 为购买（失败一律视为结果未知）。 */
    private JsonNode post(CallContext ctx, String path, Object body, String op, boolean buy) {
        Reply reply = send(ctx, "POST", path, body, labelTimeouts(ctx), op);
        if (!reply.ok()) {
            int status = reply.status();
            String code = errorCode(reply);
            log.info("easypost {} failed: status={} code={}", op, status, code);
            if (status == 402) {
                throw new Rejection(ShippingReasons.INSUFFICIENT_BALANCE, code);
            }
            if (status == 422 || status == 400) {
                String reason = code != null
                                && (code.startsWith("ADDRESS")
                                        || ("SHIPMENT.INVALID".equals(code) && addressError(reply)))
                        ? ShippingReasons.ADDRESS_INVALID
                        : ShippingReasons.CARRIER_REJECTED;
                throw new Rejection(reason, code);
            }
            throw failure(op, reply, buy);
        }
        JsonNode n = parse(reply, op, buy);
        if (n == null) {
            log.warn("easypost {} returned an empty response", op);
            throw buy
                    ? SpiException.unknownOutcome("empty easypost response to " + op, null)
                    : SpiException.retryable("empty easypost response to " + op);
        }
        return n;
    }

    private Reply send(CallContext ctx, String method, String path, Object body, Timeouts timeouts, String op) {
        String apiKey =
                ctx.credentials().get("apiKey").filter(s -> !s.isBlank()).orElse("missing");
        String auth =
                "Basic " + Base64.getEncoder().encodeToString((apiKey + ":").getBytes(StandardCharsets.ISO_8859_1));
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(baseUrl(ctx) + path))
                .timeout(timeouts.read())
                .header("Authorization", auth)
                .header("Accept", "application/json");
        if (body == null) {
            b.GET();
        } else {
            b.header("Content-Type", "application/json")
                    .method(method, HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(body)));
        }
        try {
            HttpResponse<String> r = http(timeouts.connect()).send(b.build(), HttpResponse.BodyHandlers.ofString());
            return new Reply(r.statusCode(), r.body());
        } catch (IOException e) {
            throw transport(op, e, "buy".equals(op));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw SpiException.unknownOutcome("interrupted during easypost " + op, e);
        }
    }

    /** 传输层失败：连不上 RETRYABLE（没发出）；超时与连接中断 UNKNOWN_OUTCOME（购买）或超时 UNKNOWN_OUTCOME、其他 RETRYABLE。 */
    private static SpiException transport(String op, IOException e, boolean buy) {
        log.warn("easypost {} unavailable: {}", op, e.getClass().getSimpleName());
        if (e instanceof HttpConnectTimeoutException || e instanceof ConnectException) {
            return SpiException.retryable("easypost " + op + ": cannot connect", e);
        }
        if (e instanceof HttpTimeoutException || buy) {
            return SpiException.unknownOutcome(
                    "easypost " + op + ": " + e.getClass().getSimpleName(), e);
        }
        return SpiException.retryable("easypost " + op + ": " + e.getClass().getSimpleName(), e);
    }

    /** HTTP 失败应答（被拒以外）：401 / 403 AUTH_FAILED，429 RATE_LIMITED，购买的其余失败 UNKNOWN_OUTCOME，其他 RETRYABLE。 */
    private static SpiException failure(String op, Reply reply, boolean buy) {
        int status = reply.status();
        log.warn("easypost {} unavailable: status={}", op, status);
        if (status == 401 || status == 403) {
            return SpiException.authFailed("easypost " + op + ": status " + status);
        }
        if (status == 429) {
            return SpiException.rateLimited("easypost " + op + ": status 429", null);
        }
        return buy
                ? SpiException.unknownOutcome("easypost " + op + ": status " + status, null)
                : SpiException.retryable("easypost " + op + ": status " + status);
    }

    /** 2xx 的 JSON；空响应为 null，不是 JSON 按渠道故障处理。 */
    private JsonNode parse(Reply reply, String op, boolean buy) {
        if (reply.body() == null || reply.body().isBlank()) {
            return null;
        }
        try {
            JsonNode n = json.readTree(reply.body());
            return n == null || n.isNull() || n.isMissingNode() ? null : n;
        } catch (JacksonException e) {
            log.warn("easypost {} returned a non-JSON response", op);
            throw buy
                    ? SpiException.unknownOutcome("non-JSON easypost response to " + op, e)
                    : SpiException.retryable("non-JSON easypost response to " + op, e);
        }
    }

    private static boolean addressError(Reply reply) {
        String body = reply.body() == null ? "" : reply.body();
        return body.contains("to_address") || body.contains("from_address");
    }

    String errorCode(Reply reply) {
        try {
            JsonNode n = json.readTree(reply.body() == null ? "" : reply.body());
            return n == null ? null : EasyPostCodec.text(n.path("error"), "code");
        } catch (RuntimeException e) {
            return null;
        }
    }

    private HttpClient http(Duration connectTimeout) {
        return clients.computeIfAbsent(
                connectTimeout,
                t -> HttpClient.newBuilder()
                        .version(HttpClient.Version.HTTP_1_1)
                        .connectTimeout(t)
                        .followRedirects(HttpClient.Redirect.NEVER)
                        .build());
    }

    static String baseUrl(CallContext ctx) {
        return PluginSettings.baseUrl(ctx, "base-url", DEFAULT_BASE_URL);
    }

    static Timeouts labelTimeouts(CallContext ctx) {
        return new Timeouts(
                PluginSettings.duration(ctx, "connect-timeout", Duration.ofSeconds(3)),
                PluginSettings.duration(ctx, "read-timeout", Duration.ofSeconds(10)));
    }

    static Timeouts addressTimeouts(CallContext ctx) {
        return new Timeouts(
                PluginSettings.duration(ctx, "address-connect-timeout", Duration.ofSeconds(2)),
                PluginSettings.duration(ctx, "address-read-timeout", Duration.ofSeconds(3)));
    }

    // ---------------------------------------------------------------- 承运商映射

    /** 平台下发的映射（标准码 → EasyPost 码），按 JSON 原文缓存。 */
    record CarrierMapping(Map<String, String> toProvider, Map<String, String> toStandard) {

        String standard(String providerCarrier) {
            if (providerCarrier == null) {
                return null;
            }
            return toStandard.getOrDefault(providerCarrier, providerCarrier.toUpperCase(Locale.ROOT));
        }

        String provider(String carrierCode) {
            return toProvider.getOrDefault(carrierCode, carrierCode);
        }
    }

    CarrierMapping mapping(CallContext ctx) {
        String raw = ctx.setting(ShippingSettings.CARRIER_MAPPING).orElse("");
        return mappings.computeIfAbsent(raw, this::parseMapping);
    }

    private CarrierMapping parseMapping(String raw) {
        Map<String, String> toProvider = new HashMap<>();
        Map<String, String> toStandard = new HashMap<>();
        if (!raw.isBlank()) {
            try {
                JsonNode n = json.readTree(raw);
                for (Map.Entry<String, JsonNode> e : n.properties()) {
                    String provider = e.getValue().asString();
                    toProvider.put(e.getKey(), provider);
                    toStandard.put(provider, e.getKey());
                }
            } catch (JacksonException e) {
                log.warn("easypost carrier mapping is not valid JSON; using codes as-is");
            }
        }
        return new CarrierMapping(Map.copyOf(toProvider), Map.copyOf(toStandard));
    }

    /** 测试用：同一个映射的标准化函数。 */
    Function<String, String> standardCarrier(CallContext ctx) {
        return mapping(ctx)::standard;
    }
}
