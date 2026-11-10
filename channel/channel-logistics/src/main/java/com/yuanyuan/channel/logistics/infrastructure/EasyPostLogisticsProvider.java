package com.yuanyuan.channel.logistics.infrastructure;

import com.yuanyuan.channel.logistics.api.ChannelLogisticsApi.CreateShipmentCommand;
import com.yuanyuan.channel.logistics.api.ChannelLogisticsApi.CreateShipmentResult;
import com.yuanyuan.channel.logistics.api.ChannelLogisticsApi.HandoverResult;
import com.yuanyuan.channel.logistics.api.ChannelLogisticsApi.RateQuote;
import com.yuanyuan.channel.logistics.api.ChannelLogisticsApi.ShipmentDraft;
import com.yuanyuan.channel.logistics.api.ChannelLogisticsApi.TrackingEvent;
import com.yuanyuan.channel.logistics.api.ChannelLogisticsApi.VoidResult;
import com.yuanyuan.channel.logistics.api.LogisticsCapability;
import com.yuanyuan.channel.logistics.api.LogisticsError;
import com.yuanyuan.channel.logistics.api.LogisticsProvider;
import com.yuanyuan.channel.logistics.api.ShipmentDirection;
import com.yuanyuan.channel.logistics.api.VoidStatus;
import com.yuanyuan.channel.logistics.domain.PurchaseLookup;
import com.yuanyuan.common.BizException;
import com.yuanyuan.common.i18n.MessageText;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * EasyPost 适配器（履约“EasyPost 适配器映射”）：开发期对接本地模拟服务 easypost-mock，拿到测试 key 后只改 base-url / api-key（用户决定 #1）。
 *
 * <ul>
 *   <li>quote：POST /v2/shipments 返回 rates；rateId 编码为 "shp|rate"，购买时定位 Shipment
 *   <li>createShipment：POST /v2/shipments/{id}/buy（可带 insurance）；退货 is_return = true，地址按原发货单传入，由 EasyPost 对调收发件人
 *   <li>voidShipment：POST /v2/shipments/{id}/refund（submitted / rejected，退款结果经 refund.successful webhook）
 *   <li>subscribeTracking / queryTracking：POST /v2/trackers（同一运单号返回已有 tracker，真实接口与模拟服务一致）
 *   <li>createHandover：POST /v2/scan_forms（USPS ScanForm）；模拟服务未实现（404）或 UPS 时返回空引用，由履约本地生成交接批次
 *   <li>parseWebhook：X-Hmac-Signature 验签 + 标准化
 * </ul>
 * 错误映射：402 → LABEL_REJECTED(INSUFFICIENT_BALANCE)；422 地址类 → LABEL_REJECTED(ADDRESS_INVALID)；422 其他 → LABEL_REJECTED(CARRIER_REJECTED)；
 * 超时、5xx → CHANNEL_LOGISTICS_UNAVAILABLE。日志不打印请求体（含收件人）。
 */
final class EasyPostLogisticsProvider implements LogisticsProvider, PurchaseLookup {

    static final String CODE = "easypost";
    private static final Logger log = LoggerFactory.getLogger(EasyPostLogisticsProvider.class);
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Duration MAPPING_TTL = Duration.ofMinutes(5);

    private final RestClient http;
    /**
     * 面单下载单独一个客户端：面单地址在第三方主机上，不能带 EasyPost 的 Basic 认证（所以不复用 http）。
     * 原来的 RestClient.create() 按类路径挑到 Apache HttpClient 5（AWS SDK 带进来的，本来就是 HTTP/1.1），但没有超时，且实际用哪个客户端取决于类路径。
     * 改为显式 JDK 客户端：HTTP/1.1（dev 为明文 easypost-mock，JDK 默认 HTTP_2 会发 h2c 升级）、连接 3 秒、读取 10 秒、跟随重定向（同 HttpClient 5 的缺省）
     * （验证修复 iteration-5 #591）。
     */
    private static final RestClient LABEL_HTTP = labelClient();

    private final String webhookSecret;
    private final String labelFetchBaseUrl;
    private final CarrierMappingMapper mappings;
    private volatile Map<String, String> toStandard = Map.of();
    private volatile Map<String, String> toProvider = Map.of();
    private volatile Instant mappingsLoadedAt = Instant.EPOCH;

    EasyPostLogisticsProvider(
            RestClient http, String webhookSecret, String labelFetchBaseUrl, CarrierMappingMapper mappings) {
        this.http = http;
        this.webhookSecret = webhookSecret;
        this.labelFetchBaseUrl = labelFetchBaseUrl;
        this.mappings = mappings;
    }

    @Override
    public String code() {
        return CODE;
    }

    @Override
    public LogisticsCapabilities capabilities() {
        return new LogisticsCapabilities(
                Set.of(
                        LogisticsCapability.LABEL,
                        LogisticsCapability.RETURN_LABEL,
                        LogisticsCapability.VOID,
                        LogisticsCapability.TRACKING,
                        LogisticsCapability.TRACKING_PUSH,
                        LogisticsCapability.RATE,
                        LogisticsCapability.HANDOVER),
                Set.of("USPS", "UPS"));
    }

    @Override
    public List<RateQuote> quote(ShipmentDraft draft) {
        JsonNode shipment = post("/v2/shipments", Map.of("shipment", shipmentBody(draft)), "quote");
        return EasyPostCodec.rates(shipment, draft.candidateServices(), this::standardCarrier);
    }

    @Override
    public CreateShipmentResult createShipment(CreateShipmentCommand cmd) {
        String rateRef = cmd.rateId();
        if (rateRef == null || !rateRef.contains("|")) {
            List<RateQuote> rates = quote(cmd.draft());
            if (rates.isEmpty()) {
                throw rejected("NO_RATE", "No rate available for this package.");
            }
            rateRef = rates.getFirst().rateId();
        }
        String shipmentId = rateRef.substring(0, rateRef.indexOf('|'));
        String rateId = rateRef.substring(rateRef.indexOf('|') + 1);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("rate", Map.of("id", rateId));
        if (cmd.draft() != null
                && cmd.draft().options() != null
                && cmd.draft().options().insuranceAmount() != null) {
            body.put("insurance", cmd.draft().options().insuranceAmount().toPlainString());
        }
        JsonNode bought = post("/v2/shipments/" + shipmentId + "/buy", body, "buy");
        CreateShipmentResult r = EasyPostCodec.purchased(bought, this::standardCarrier);
        if (r == null) {
            throw new BizException(
                    LogisticsError.CHANNEL_LOGISTICS_UNAVAILABLE,
                    MessageText.variant(
                            LogisticsError.CHANNEL_LOGISTICS_UNAVAILABLE, "easyPostReturnedNoPostageLabel"));
        }
        return r;
    }

    /** create_shipment 第一步登记用：解析 rateRef 中的 Shipment id。 */
    static String shipmentIdOf(String rateRef) {
        return rateRef == null || !rateRef.contains("|") ? null : rateRef.substring(0, rateRef.indexOf('|'));
    }

    @Override
    public Optional<CreateShipmentResult> findPurchased(String providerShipmentId) {
        try {
            JsonNode s = http.get()
                    .uri("/v2/shipments/{id}", providerShipmentId)
                    .retrieve()
                    .body(JsonNode.class);
            return Optional.ofNullable(s == null ? null : EasyPostCodec.purchased(s, this::standardCarrier));
        } catch (RestClientResponseException e) {
            if (e.getStatusCode().value() == 404) {
                return Optional.empty();
            }
            throw unavailable("lookup", e);
        } catch (RestClientException e) {
            throw unavailable("lookup", e);
        }
    }

    private static RestClient labelClient() {
        JdkClientHttpRequestFactory rf = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(3))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build());
        rf.setReadTimeout(Duration.ofSeconds(10));
        return RestClient.builder().requestFactory(rf).build();
    }

    @Override
    public byte[] downloadLabel(String labelUrl) {
        String url = labelUrl;
        if (labelFetchBaseUrl != null && !labelFetchBaseUrl.isBlank()) {
            URI u = URI.create(labelUrl);
            url = labelFetchBaseUrl.replaceAll("/+$", "") + u.getRawPath();
        }
        try {
            byte[] b = LABEL_HTTP.get().uri(URI.create(url)).retrieve().body(byte[].class);
            return b == null ? new byte[0] : b;
        } catch (RestClientException e) {
            throw unavailable("label", e);
        }
    }

    @Override
    public VoidResult voidShipment(String providerShipmentId) {
        try {
            JsonNode s = http.post()
                    .uri("/v2/shipments/{id}/refund", providerShipmentId)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of())
                    .retrieve()
                    .body(JsonNode.class);
            VoidStatus st = EasyPostCodec.voidStatus(s == null ? null : EasyPostCodec.text(s, "refund_status"));
            return new VoidResult(st == VoidStatus.NONE ? VoidStatus.SUBMITTED : st, null);
        } catch (RestClientResponseException e) {
            String code = errorCode(e);
            if ("SHIPMENT.REFUND.UNAVAILABLE".equals(code)) {
                return new VoidResult(VoidStatus.SUBMITTED, "refund already requested");
            }
            if (e.getStatusCode().is4xxClientError()) {
                return new VoidResult(VoidStatus.REJECTED, code);
            }
            throw unavailable("void", e);
        } catch (RestClientException e) {
            throw unavailable("void", e);
        }
    }

    @Override
    public void subscribeTracking(String carrierCode, String trackingNo) {
        tracker(carrierCode, trackingNo);
    }

    @Override
    public List<TrackingEvent> queryTracking(String carrierCode, String trackingNo) {
        return EasyPostCodec.trackingEvents(tracker(carrierCode, trackingNo), this::standardCarrier);
    }

    private JsonNode tracker(String carrierCode, String trackingNo) {
        Map<String, Object> t = new LinkedHashMap<>();
        t.put("tracking_code", trackingNo);
        if (carrierCode != null && !carrierCode.isBlank() && !"OTHER".equals(carrierCode)) {
            t.put("carrier", providerCarrier(carrierCode));
        }
        return post("/v2/trackers", Map.of("tracker", t), "tracker");
    }

    @Override
    public TrackingNotification parseWebhook(WebhookRequest request) {
        String header = request.headers() == null ? null : request.headers().get(EasyPostSignature.HEADER);
        if (!EasyPostSignature.verify(webhookSecret, header, request.body())) {
            throw new BizException(LogisticsError.CHANNEL_LOGISTICS_WEBHOOK_SIGNATURE_INVALID);
        }
        JsonNode event;
        try {
            event = JSON.readTree(request.body());
        } catch (RuntimeException e) {
            throw new BizException(
                    LogisticsError.CHANNEL_LOGISTICS_WEBHOOK_SIGNATURE_INVALID,
                    MessageText.variant(
                            LogisticsError.CHANNEL_LOGISTICS_WEBHOOK_SIGNATURE_INVALID, "malformedWebhookBody"));
        }
        return EasyPostCodec.notification(event, this::standardCarrier);
    }

    @Override
    public HandoverResult createHandover(List<String> providerShipmentIds) {
        List<Map<String, String>> shipments =
                providerShipmentIds.stream().map(id -> Map.of("id", id)).toList();
        try {
            JsonNode f = http.post()
                    .uri("/v2/scan_forms")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("shipments", shipments))
                    .retrieve()
                    .body(JsonNode.class);
            return f == null
                    ? new HandoverResult(null, null)
                    : new HandoverResult(EasyPostCodec.text(f, "id"), EasyPostCodec.text(f, "form_url"));
        } catch (RestClientResponseException e) {
            // 模拟服务未实现 scan_forms（404）；UPS 包裹不适用 ScanForm（422）：返回空引用，履约照常生成本地交接批次
            log.info(
                    "easypost scan form not created: status={} code={}",
                    e.getStatusCode().value(),
                    errorCode(e));
            return new HandoverResult(null, null);
        } catch (RestClientException e) {
            throw unavailable("handover", e);
        }
    }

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
                        "hazmat", EasyPostCodec.HAZMAT.getOrDefault(d.options().hazmatClass(), "LIMITED_QUANTITY"));
            }
            if (d.options().labelRemark() != null && !d.options().labelRemark().isBlank()) {
                String remark = d.options().labelRemark().trim();
                options.put("print_custom_1", remark.length() > 30 ? remark.substring(0, 30) : remark);
            }
        }
        s.put("options", options);
        return s;
    }

    private JsonNode post(String path, Object body, String op) {
        try {
            JsonNode n = http.post()
                    .uri(path)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(JsonNode.class);
            if (n == null) {
                throw new BizException(
                        LogisticsError.CHANNEL_LOGISTICS_UNAVAILABLE,
                        MessageText.variant(LogisticsError.CHANNEL_LOGISTICS_UNAVAILABLE, "emptyEasyPostResponse"));
            }
            return n;
        } catch (RestClientResponseException e) {
            HttpStatusCode status = e.getStatusCode();
            String code = errorCode(e);
            log.info("easypost {} failed: status={} code={}", op, status.value(), code);
            if (status.value() == 402) {
                throw rejected("INSUFFICIENT_BALANCE", code);
            }
            if (status.value() == 422 || status.value() == 400) {
                String reason = code != null
                                && (code.startsWith("ADDRESS") || ("SHIPMENT.INVALID".equals(code) && addressError(e)))
                        ? "ADDRESS_INVALID"
                        : "CARRIER_REJECTED";
                throw rejected(reason, code);
            }
            throw unavailable(op, e);
        } catch (RestClientException e) {
            throw unavailable(op, e);
        }
    }

    private static boolean addressError(RestClientResponseException e) {
        String body = e.getResponseBodyAsString();
        return body.contains("to_address") || body.contains("from_address");
    }

    static String errorCode(RestClientResponseException e) {
        try {
            JsonNode n = JSON.readTree(e.getResponseBodyAsString());
            return EasyPostCodec.text(n.path("error"), "code");
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private static BizException rejected(String reason, String providerCode) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("reason", reason);
        if (providerCode != null) {
            details.put("providerCode", providerCode);
        }
        return new BizException(
                LogisticsError.CHANNEL_LOGISTICS_LABEL_REJECTED,
                LogisticsError.CHANNEL_LOGISTICS_LABEL_REJECTED.defaultMessage(),
                details);
    }

    private static BizException unavailable(String op, Exception e) {
        log.warn("easypost {} unavailable: {}", op, e.getClass().getSimpleName());
        return new BizException(
                LogisticsError.CHANNEL_LOGISTICS_UNAVAILABLE,
                LogisticsError.CHANNEL_LOGISTICS_UNAVAILABLE.defaultMessage(),
                e);
    }

    String standardCarrier(String providerCarrier) {
        if (providerCarrier == null) {
            return null;
        }
        loadMappings();
        return toStandard.getOrDefault(providerCarrier, providerCarrier.toUpperCase(Locale.ROOT));
    }

    String providerCarrier(String carrierCode) {
        loadMappings();
        return toProvider.getOrDefault(carrierCode, carrierCode);
    }

    private void loadMappings() {
        Instant now = Instant.now();
        if (Duration.between(mappingsLoadedAt, now).compareTo(MAPPING_TTL) < 0 && !toStandard.isEmpty()) {
            return;
        }
        Map<String, String> std = new HashMap<>();
        Map<String, String> prov = new HashMap<>();
        for (CarrierMappingRow r : mappings.list(CODE)) {
            std.put(r.providerCarrierCode, r.carrierCode);
            prov.put(r.carrierCode, r.providerCarrierCode);
        }
        toStandard = Map.copyOf(std);
        toProvider = Map.copyOf(prov);
        mappingsLoadedAt = now;
    }
}
