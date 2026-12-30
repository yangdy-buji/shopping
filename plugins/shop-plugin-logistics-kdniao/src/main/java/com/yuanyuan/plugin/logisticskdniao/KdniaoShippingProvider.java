package com.yuanyuan.plugin.logisticskdniao;

import com.yuanyuan.common.Money;
import com.yuanyuan.pluginkit.PluginSettings;
import com.yuanyuan.spi.Address;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.HealthStatus;
import com.yuanyuan.spi.ProviderDescriptor;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.logistics.CreateShipmentRequest;
import com.yuanyuan.spi.logistics.LabelPort;
import com.yuanyuan.spi.logistics.NotificationKind;
import com.yuanyuan.spi.logistics.ParsedWebhook;
import com.yuanyuan.spi.logistics.PurchasedLabel;
import com.yuanyuan.spi.logistics.ShipmentDirection;
import com.yuanyuan.spi.logistics.ShipmentDraft;
import com.yuanyuan.spi.logistics.ShipmentOutcome;
import com.yuanyuan.spi.logistics.ShippingCapability;
import com.yuanyuan.spi.logistics.ShippingNotification;
import com.yuanyuan.spi.logistics.ShippingParty;
import com.yuanyuan.spi.logistics.ShippingProvider;
import com.yuanyuan.spi.logistics.ShippingReasons;
import com.yuanyuan.spi.logistics.ShippingSettings;
import com.yuanyuan.spi.logistics.TrackStatus;
import com.yuanyuan.spi.logistics.TrackingEvent;
import com.yuanyuan.spi.logistics.TrackingHint;
import com.yuanyuan.spi.logistics.TrackingPort;
import com.yuanyuan.spi.logistics.VoidResult;
import com.yuanyuan.spi.logistics.VoidStatus;
import com.yuanyuan.spi.logistics.WebhookPort;
import com.yuanyuan.spi.logistics.WebhookRequest;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * 快递鸟接入包（中国站 C3-3a，cn-#33；技术文档 v6.0）：一条连接对应一家快递公司的电子面单账号（{@code shipper-code}，缺省顺丰 SF），
 * 备用快递公司另配连接。
 *
 * <ul>
 *   <li>电子面单 1007：订单编号 = 平台幂等键（{@link KdniaoCodec#orderCode}），重复下单返回第一次的结果（106），购买因此幂等，查已购不支持；
 *       不比价（快递鸟没有询价接口，运费按月结账单），postage 记 0 元
 *   <li>面单文件：顺丰下单传 {@code LogisticsRouteCode = OPEN}，经 1157 取 PDF（下单后 24 小时内有效，平台打单后即取回保存）；其他快递公司只有 HTML 打印模板，本包不留存，{@code labelFormat = HTML}、下载不支持（打印组件随后续切片）
 *   <li>取消 1147（只支持未揽件；中通 / 圆通等不支持取消的公司为被拒）
 *   <li>轨迹：下单成功自动订阅；订阅非本平台购买的运单、即时查询用增值版 8008 / 8001（连接参数 {@code tracking-tier} 缺省 {@code paid}；
 *       {@code free} 为免费测试接口 1008 / 1002，只给沙箱与付费会员开通首月，30 天后快递鸟关闭，C3-3e，cn-#49）；
 *       顺丰、中通须带寄件人或收件人手机号后四位（{@code CustomerName}，物流契约 1.2 的 {@link TrackingHint}），其他快递公司不传
 *   <li>推送 101 / 102：表单，DataSign 按 ApiKey 验签；一次最多 10 单、每单全量轨迹；回 JSON 应答（{@link ParsedWebhook#ackBody()}，契约 1.1 起）
 * </ul>
 *
 * 连接：凭证 {@code apiKey}（快递鸟 ApiKey，请求签名与推送验签共用）、{@code customerName} / {@code customerPwd}（快递公司电子面单客户号，顺丰不需要）；
 * 参数 {@code ebusiness-id}（用户 ID）、{@code shipper-code}、{@code exp-type}（缺省 2 顺丰标快）、{@code return-exp-type}（退货件，缺省同 exp-type）、{@code pay-type}（缺省 3 月结）、
 * {@code month-code}、{@code template-size}、{@code goods-name}（缺省「商品」）、{@code base-url}（填了则全部接口发到这里：沙箱或测试桩），
 * {@code connect-timeout-ms} / {@code read-timeout-ms}（3000 / 10000）、承运商映射 {@code carrier-mapping}（标准码 → 快递鸟码，缺省同码）。
 * 快递鸟应答一律 HTTP 200，以 Success / ResultCode 判定。日志不记报文（含收寄件人）。
 */
public class KdniaoShippingProvider implements ShippingProvider {

    public static final String CODE = "kdniao";

    private static final Logger log = LoggerFactory.getLogger(KdniaoShippingProvider.class);

    static final Set<String> CAPABILITIES = Set.of(
            ShippingCapability.LABEL.name(),
            ShippingCapability.RETURN_LABEL.name(),
            ShippingCapability.VOID.name(),
            ShippingCapability.TRACKING.name(),
            ShippingCapability.TRACKING_PUSH.name());

    /** 标准承运商码（与快递鸟编码相同）：顺丰、中通、圆通、申通、韵达、京东、EMS、邮政快递包裹、极兔。 */
    static final Set<String> CARRIERS = Set.of("SF", "ZTO", "YTO", "STO", "YD", "JD", "EMS", "YZPY", "JTSD");

    static final String EORDER_URL = "https://api.kdniao.com/api/EOrderService";
    /** 轨迹订阅与即时查询同一个地址（现行文档，cn-#93；免费测试接口 1008 / 1002 也走它）。 */
    static final String TRACK_URL = "https://api.kdniao.com/api/dist";

    static final int REMARK_MAX = 20;
    static final int REASON_MAX = 80;

    /** 查轨迹要带寄件人或收件人手机号后四位的快递公司（现行文档：顺丰、中通必填，cn-#93）；其他公司不可传。 */
    static final Set<String> PHONE_TAIL_SHIPPERS = Set.of("SF", "ZTO");

    /** 上门取件时段：每天 09:00–18:00（北京时间）；当天 16:00 起下的单约第二天。 */
    private static final LocalTime PICKUP_FROM = LocalTime.of(9, 0);

    private static final LocalTime PICKUP_TO = LocalTime.of(18, 0);
    private static final LocalTime PICKUP_CUTOFF = LocalTime.of(16, 0);

    static final JsonMapper JSON = JsonMapper.builder().build();

    private static final HttpClient FILE_HTTP = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(3))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    private final Clock clock;
    private final Map<Long, HttpClient> clients = new ConcurrentHashMap<>();
    private final Labels labels = new Labels();
    private final Tracking tracking = new Tracking();
    private final Webhooks webhooks = new Webhooks();

    public KdniaoShippingProvider() {
        this(Clock.systemUTC());
    }

    KdniaoShippingProvider(Clock clock) {
        this.clock = clock;
    }

    @Override
    public ProviderDescriptor descriptor() {
        return new ProviderDescriptor(CODE, "快递鸟", "1.5", CAPABILITIES);
    }

    /** 用户 ID 与 ApiKey 齐全才 UP（不访问快递鸟）。 */
    @Override
    public HealthStatus health(CallContext ctx) {
        boolean ok = PluginSettings.nonBlank(ctx, "ebusiness-id").isPresent()
                && ctx.credentials().get("apiKey").filter(s -> !s.isBlank()).isPresent();
        return ok
                ? HealthStatus.up(clock.instant())
                : HealthStatus.down("ebusiness-id or apiKey missing", clock.instant());
    }

    @Override
    public Set<String> carriers() {
        return CARRIERS;
    }

    @Override
    public Optional<com.yuanyuan.spi.logistics.RatePort> rates() {
        return Optional.empty();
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
    public Optional<com.yuanyuan.spi.logistics.HandoverPort> handover() {
        return Optional.empty();
    }

    @Override
    public Optional<com.yuanyuan.spi.logistics.AddressVerificationPort> addresses() {
        return Optional.empty();
    }

    @Override
    public WebhookPort webhooks() {
        return webhooks;
    }

    // ---------------------------------------------------------------- 面单

    private final class Labels implements LabelPort {

        @Override
        public ShipmentOutcome createShipment(CallContext ctx, CreateShipmentRequest request) {
            ShipmentDraft d = request.draft();
            String shipper = shipper(ctx);
            String orderCode = KdniaoCodec.orderCode(request.idempotencyKey());
            ObjectNode body = JSON.createObjectNode();
            body.put("OrderCode", orderCode);
            body.put("ShipperCode", shipper);
            body.put("PayType", Integer.parseInt(ctx.setting("pay-type").orElse("3")));
            PluginSettings.nonBlank(ctx, "month-code").ifPresent(v -> body.put("MonthCode", v));
            ctx.credentials().get("customerName").filter(s -> !s.isBlank()).ifPresent(v -> body.put("CustomerName", v));
            ctx.credentials().get("customerPwd").filter(s -> !s.isBlank()).ifPresent(v -> body.put("CustomerPwd", v));
            boolean ret = d.direction() == ShipmentDirection.RETURN;
            String expType = expType(ctx, ret);
            body.put("ExpType", expType);
            if ("SF".equals(shipper)) {
                // 顺丰传 OPEN 才走 PDF 面单（1157 只支持这种模式），不传返回 HTML 模板
                body.put("LogisticsRouteCode", "OPEN");
            }
            // 退货：收发件人按原发货单传入，由包对调（买家寄回仓库）
            body.set("Sender", party(ret ? d.to() : d.from()));
            body.set("Receiver", party(ret ? d.from() : d.to()));
            if (ret || (d.options() != null && d.options().courierPickup())) {
                // 退货件总是通知快递员上门取件（买家不打印面单，快递员现场打单，cn-#34）；
                // 正向件缺省由仓库按日交接，发货设置打开“打单时通知快递员上门”时也通知（cn-#119）
                body.put("IsNotice", 0);
                // IsNotice = 0 时取件时段必填
                ZonedDateTime[] slot = pickupSlot(clock.instant());
                body.put("StartDate", KdniaoCodec.ACK_TIME.format(slot[0]));
                body.put("EndDate", KdniaoCodec.ACK_TIME.format(slot[1]));
            }
            ArrayNode goods = body.putArray("Commodity");
            // 平台给的商品名（cn-#162），去掉接口不允许的字符后为空时用参数
            String goodsName = d.options() == null || d.options().goodsName() == null
                    ? ""
                    : KdniaoCodec.clean(d.options().goodsName()).strip();
            goods.addObject()
                    .put(
                            "GoodsName",
                            goodsName.isEmpty() ? ctx.setting("goods-name").orElse("商品") : goodsName);
            body.put("Quantity", 1);
            BigDecimal kg =
                    d.parcel() == null ? null : KdniaoCodec.kg(d.parcel().weightOz());
            if (kg != null) {
                body.put("Weight", kg);
            }
            if (d.options() != null && d.options().labelRemark() != null) {
                String remark = KdniaoCodec.clean(d.options().labelRemark());
                // 手册 3.4.7：Remark 最长 20 字
                body.put("Remark", remark.length() > REMARK_MAX ? remark.substring(0, REMARK_MAX) : remark);
            }
            body.put("IsReturnPrintTemplate", "1");
            PluginSettings.nonBlank(ctx, "template-size").ifPresent(v -> body.put("TemplateSize", v));
            JsonNode r = call(ctx, "1007", eorderUrl(ctx), body, true);
            String code = r.path("ResultCode").asString("");
            JsonNode order = r.path("Order");
            String logisticCode = order.path("LogisticCode").asString("");
            if ((r.path("Success").asBoolean(false) || "106".equals(code)) && !logisticCode.isBlank()) {
                return new ShipmentOutcome.Purchased(label(shipper, orderCode, logisticCode, expType, ctx));
            }
            if ("106".equals(code)) {
                // 文档：重复订单号返回第一次的结果；没带运单号时结果不明，平台下次以同一订单编号重试
                throw SpiException.unknownOutcome("kdniao 1007 duplicate order without waybill", null);
            }
            return rejectOrThrow("1007", code, reason(r, body));
        }

        /** 快递鸟没有按订单编号查电子面单的接口；以同一幂等键重新下单即返回原结果（106），平台不登记供应商运单，不会调到这里。 */
        @Override
        public Optional<PurchasedLabel> findPurchased(CallContext ctx, String providerShipmentId) {
            throw SpiException.unsupported("kdniao findPurchased (resubmit with the same idempotency key instead)");
        }

        @Override
        public byte[] downloadLabel(CallContext ctx, String labelUrl) {
            LabelRef ref = LabelRef.parse(labelUrl);
            if (!"SF".equals(ref.shipper())) {
                throw SpiException.invalidRequest("kdniao label file is only available for SF");
            }
            ObjectNode body = JSON.createObjectNode();
            body.put("OrderCode", ref.orderCode());
            body.put("ShipperCode", ref.shipper());
            body.put("LogisticCode", ref.logisticCode());
            body.putArray("Data")
                    .addObject()
                    .put("LogisticCode", ref.logisticCode())
                    .put("WaybillType", 1);
            JsonNode r = call(ctx, "1157", eorderUrl(ctx), body, false);
            String url = "";
            for (JsonNode t : r.path("Order").path("TemplateData")) {
                if ("1".equals(t.path("WaybillType").asString("1"))) {
                    url = t.path("TemplateUrl").asString("");
                    break;
                }
            }
            if (!r.path("Success").asBoolean(false) || url.isBlank()) {
                throw SpiException.retryable("kdniao 1157 returned no template ("
                        + r.path("ResultCode").asString("") + ")");
            }
            if (!url.startsWith("https://") && !url.startsWith("http://")) {
                throw SpiException.retryable("kdniao 1157 template url is not http(s)");
            }
            try {
                HttpResponse<byte[]> res = FILE_HTTP.send(
                        HttpRequest.newBuilder(URI.create(url))
                                .timeout(Duration.ofSeconds(10))
                                .GET()
                                .build(),
                        HttpResponse.BodyHandlers.ofByteArray());
                if (res.statusCode() / 100 != 2 || res.body().length == 0) {
                    throw SpiException.retryable("kdniao label file http " + res.statusCode());
                }
                return res.body();
            } catch (IOException e) {
                throw SpiException.retryable("kdniao label file io error", e);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw SpiException.retryable("kdniao label file interrupted", e);
            }
        }

        @Override
        public VoidResult voidShipment(CallContext ctx, String providerShipmentId) {
            LabelRef ref = LabelRef.parse(providerShipmentId);
            ObjectNode body = JSON.createObjectNode();
            body.put("ShipperCode", ref.shipper());
            body.put("OrderCode", ref.orderCode());
            body.put("ExpNo", ref.logisticCode());
            ctx.credentials().get("customerName").filter(s -> !s.isBlank()).ifPresent(v -> body.put("CustomerName", v));
            ctx.credentials().get("customerPwd").filter(s -> !s.isBlank()).ifPresent(v -> body.put("CustomerPwd", v));
            JsonNode r = call(ctx, "1147", eorderUrl(ctx), body, false);
            if (r.path("Success").asBoolean(false)) {
                // 快递鸟取消即回收单号，不涉及退费（月结）
                return new VoidResult(VoidStatus.REFUNDED, null);
            }
            String code = r.path("ResultCode").asString("");
            throwIfNotBusiness("1147", code);
            return new VoidResult(VoidStatus.REJECTED, "kdniao " + code);
        }
    }

    private PurchasedLabel label(
            String shipper, String orderCode, String logisticCode, String expType, CallContext ctx) {
        String ref = new LabelRef(shipper, orderCode, logisticCode).encode();
        String carrier = mapping(ctx).standard(shipper);
        boolean pdf = "SF".equals(shipper);
        return new PurchasedLabel(
                ref,
                carrier,
                carrier + "_" + expType,
                logisticCode,
                "kdniao:" + ref,
                pdf ? "PDF" : "HTML",
                null,
                Money.zero(java.util.Currency.getInstance("CNY")));
    }

    /** 快件类型：退货件用 {@code return-exp-type}（电商标快等类型不支持上门取件），没配时与正向件相同。 */
    private static String expType(CallContext ctx, boolean ret) {
        String outbound = PluginSettings.nonBlank(ctx, "exp-type").orElse("2");
        return ret ? PluginSettings.nonBlank(ctx, "return-exp-type").orElse(outbound) : outbound;
    }

    /** 取件时段（北京时间）：16:00 前约当天，从一小时后（不早于 09:00）到 18:00；之后约第二天 09:00–18:00。 */
    static ZonedDateTime[] pickupSlot(Instant now) {
        ZonedDateTime t = now.atZone(KdniaoCodec.BEIJING);
        if (!t.toLocalTime().isBefore(PICKUP_CUTOFF)) {
            ZonedDateTime next = t.plusDays(1);
            return new ZonedDateTime[] {next.with(PICKUP_FROM), next.with(PICKUP_TO)};
        }
        ZonedDateTime from = t.plusHours(1);
        ZonedDateTime open = t.with(PICKUP_FROM);
        return new ZonedDateTime[] {from.isBefore(open) ? open : from, t.with(PICKUP_TO)};
    }

    /** 被拒的业务结果；配置 / 鉴权 / 请求问题抛异常。{@code reason} 为已去掉个人信息的供应商说明，随失败原因给后台。 */
    static ShipmentOutcome rejectOrThrow(String op, String code, String reason) {
        String detail = reason.isEmpty() ? code : code + " " + reason;
        String message = "kdniao " + op + " " + detail;
        return switch (code) {
            case "204", "207" -> new ShipmentOutcome.Rejected(ShippingReasons.INSUFFICIENT_BALANCE, detail);
            case "201", "202", "225", "216" -> new ShipmentOutcome.Rejected(ShippingReasons.ADDRESS_INVALID, detail);
            case "219", "213", "209", "210", "212", "221" ->
                new ShipmentOutcome.Rejected(ShippingReasons.CARRIER_REJECTED, detail);
            case "105" -> businessFailure(detail, message, reason);
            case "104", "203", "211" -> throw SpiException.authFailed(message);
            case "224" -> throw SpiException.retryable(message);
            case "405" -> throw SpiException.rateLimited(message, null);
            case "101", "102", "103", "206", "208", "214", "215", "217", "218", "222", "223", "401" ->
                throw SpiException.invalidRequest(message);
            default -> throw SpiException.unknownOutcome(message, null);
        };
    }

    private static final Pattern BALANCE = Pattern.compile("余额|套餐|欠费|单号不足|单量不足|次数不足|次数已用完");
    private static final Pattern ACCOUNT = Pattern.compile("月结|客户号|客户编码|密码|未开通|未授权|无权限|没有权限|账号|账户");
    private static final Pattern ADDRESS = Pattern.compile("地址|省市区|手机|电话|超区|超出.{0,6}范围|不在.{0,6}范围");

    /**
     * 105：现行编码表把多数业务失败都归在这个码下，只能看 Reason（cn-#93）。余额先于账号判（“月结账号余额不足”是余额），
     * 账号先于地址判（“月结卡号与寄件地址不符”是账号）；认不出的仍按结果未知，平台以同一订单编号重试。
     */
    private static ShipmentOutcome businessFailure(String detail, String message, String reason) {
        if (BALANCE.matcher(reason).find()) {
            return new ShipmentOutcome.Rejected(ShippingReasons.INSUFFICIENT_BALANCE, detail);
        }
        if (ACCOUNT.matcher(reason).find()) {
            throw SpiException.authFailed(message);
        }
        if (ADDRESS.matcher(reason).find()) {
            return new ShipmentOutcome.Rejected(ShippingReasons.ADDRESS_INVALID, detail);
        }
        throw SpiException.unknownOutcome(message, null);
    }

    /**
     * 应答的 Reason 去掉个人信息：本次报文里收寄件人的姓名、公司、电话与详细地址原样出现的换成 ***，5 位以上连续数字（电话、卡号）
     * 换成 ***，再截到 {@value #REASON_MAX} 字。省市区保留（判断地址问题要用）。
     */
    static String reason(JsonNode response, JsonNode request) {
        String s = KdniaoCodec.clean(response.path("Reason").asString(""));
        for (String side : List.of("Sender", "Receiver")) {
            for (String field : List.of("Address", "Company", "Name", "Mobile", "Tel")) {
                String v = request.path(side).path(field).asString("");
                if (!v.isBlank()) {
                    s = s.replace(v, "***");
                }
            }
        }
        s = s.replaceAll("[0-9][0-9-]{3,}[0-9]", "***").replaceAll("\\s+", " ");
        return s.length() > REASON_MAX ? s.substring(0, REASON_MAX) : s;
    }

    /**
     * 取消与轨迹查询的失败：鉴权 / 配置、限流、临时故障与请求格式问题抛异常（与打单 {@link #rejectOrThrow} 同一张码表），
     * 只有其余业务结果（如 105 已揽件不能取消、查无轨迹）由调用方按终态处理（变更 iteration-5 #851）。
     */
    static void throwIfNotBusiness(String op, String code) {
        switch (code) {
            case "104", "203", "211" -> throw SpiException.authFailed("kdniao " + op + " " + code);
            case "405" -> throw SpiException.rateLimited("kdniao " + op + " " + code, null);
            case "", "224" ->
                throw SpiException.retryable("kdniao " + op + " " + (code.isEmpty() ? "no result code" : code));
            case "101", "102", "103", "206", "208", "214", "215", "217", "218", "222", "223", "401" ->
                throw SpiException.invalidRequest("kdniao " + op + " " + code);
            default -> {
                // 业务结果
            }
        }
    }

    private ObjectNode party(ShippingParty p) {
        ObjectNode n = JSON.createObjectNode();
        n.put("Name", KdniaoCodec.clean(p.name()));
        if (p.company() != null && !p.company().isBlank()) {
            n.put("Company", KdniaoCodec.clean(p.company()));
        }
        String phone = p.phone() == null ? "" : p.phone().replaceAll("[^0-9-]", "");
        if (phone.matches("1\\d{10}")) {
            n.put("Mobile", phone);
        } else {
            n.put("Tel", phone);
        }
        Address a = p.address();
        n.put("ProvinceName", KdniaoCodec.clean(a.state()));
        n.put("CityName", KdniaoCodec.clean(a.city()));
        n.put("ExpAreaName", KdniaoCodec.clean(a.district()));
        String street = KdniaoCodec.clean(a.line1()) + (a.line2() == null ? "" : KdniaoCodec.clean(a.line2()));
        n.put("Address", street);
        if (a.postalCode() != null && !a.postalCode().isBlank()) {
            n.put("PostCode", a.postalCode());
        }
        return n;
    }

    // ---------------------------------------------------------------- 轨迹

    private final class Tracking implements TrackingPort {

        @Override
        public void subscribe(CallContext ctx, String carrierCode, String trackingNo) {
            subscribe(ctx, carrierCode, trackingNo, TrackingHint.NONE);
        }

        @Override
        public List<TrackingEvent> query(CallContext ctx, String carrierCode, String trackingNo) {
            return query(ctx, carrierCode, trackingNo, TrackingHint.NONE);
        }

        @Override
        public void subscribe(CallContext ctx, String carrierCode, String trackingNo, TrackingHint hint) {
            String type = paid(ctx) ? "8008" : "1008";
            ObjectNode body = trackingBody(ctx, carrierCode, trackingNo, hint);
            JsonNode r = call(ctx, type, url(ctx, TRACK_URL), body, false);
            if (!r.path("Success").asBoolean(false)) {
                String reason = r.path("Reason").asString("");
                log.warn("kdniao subscribe rejected: {}", reason.length() > 60 ? reason.substring(0, 60) : reason);
                throw SpiException.businessRejected("TRACKING_REJECTED", "kdniao " + type + " rejected");
            }
        }

        @Override
        public List<TrackingEvent> query(CallContext ctx, String carrierCode, String trackingNo, TrackingHint hint) {
            String type = paid(ctx) ? "8001" : "1002";
            ObjectNode body = trackingBody(ctx, carrierCode, trackingNo, hint);
            body.put("OrderCode", "");
            JsonNode r = call(ctx, type, url(ctx, TRACK_URL), body, false);
            if (!r.path("Success").asBoolean(false)) {
                throwIfNotBusiness(type, r.path("ResultCode").asString(""));
                return List.of();
            }
            return events(r, mapping(ctx));
        }
    }

    /** 增值版轨迹（8008 / 8001）是缺省；{@code tracking-tier = free} 用免费测试接口（1008 / 1002）。 */
    static boolean paid(CallContext ctx) {
        return !"free"
                .equalsIgnoreCase(ctx.setting("tracking-tier").orElse("paid").strip());
    }

    /** 订阅与查询共用的报文；顺丰、中通带手机号后四位（{@link #PHONE_TAIL_SHIPPERS}），其他快递公司不传 CustomerName。 */
    private ObjectNode trackingBody(CallContext ctx, String carrierCode, String trackingNo, TrackingHint hint) {
        String shipper = mapping(ctx).provider(carrierCode);
        ObjectNode body = JSON.createObjectNode();
        body.put("ShipperCode", shipper);
        body.put("LogisticCode", trackingNo);
        if (PHONE_TAIL_SHIPPERS.contains(shipper) && hint != null && hint.phoneLast4() != null) {
            body.put("CustomerName", hint.phoneLast4());
        }
        return body;
    }

    /** 一单的标准化轨迹：轨迹点带 Action 用它，否则最后一点用整单状态（StateEx 优先）、其余记在途。 */
    static List<TrackingEvent> events(JsonNode item, CarrierMapping m) {
        String carrier = m.standard(item.path("ShipperCode").asString(""));
        String no = item.path("LogisticCode").asString("");
        String overall = item.path("StateEx").asString(item.path("State").asString(""));
        List<TrackingEvent> out = new ArrayList<>();
        JsonNode traces = item.path("Traces");
        for (int i = 0; i < traces.size(); i++) {
            JsonNode t = traces.get(i);
            Instant at = KdniaoCodec.time(t.path("AcceptTime").asString(""));
            if (at == null) {
                continue;
            }
            boolean last = i == traces.size() - 1;
            String raw = t.path("Action").asString("");
            if (raw.isBlank()) {
                raw = last ? overall : "2";
            }
            TrackStatus s = KdniaoCodec.status(raw);
            if (s == null) {
                s = TrackStatus.IN_TRANSIT;
            }
            String location = t.path("Location").asString("");
            out.add(new TrackingEvent(
                    carrier,
                    no,
                    at,
                    s,
                    raw,
                    t.path("AcceptStation").asString(""),
                    location.isBlank() ? null : location,
                    null,
                    false,
                    false));
        }
        return out;
    }

    // ---------------------------------------------------------------- 推送

    private final class Webhooks implements WebhookPort {

        @Override
        public ShippingNotification parse(CallContext ctx, WebhookRequest request) {
            List<ShippingNotification> all = parseAll(ctx, request).notifications();
            return all.getFirst();
        }

        @Override
        public ParsedWebhook parseAll(CallContext ctx, WebhookRequest request) {
            Map<String, String> form = KdniaoCodec.parseForm(request.body());
            String data = form.get("RequestData");
            String apiKey = ctx.credentials().get("apiKey").orElse(null);
            if (!KdniaoCodec.verify(data, apiKey, form.get("DataSign"))) {
                throw invalidSignature();
            }
            JsonNode root;
            try {
                root = JSON.readTree(data);
            } catch (JacksonException e) {
                throw invalidSignature();
            }
            String eBusinessId = ctx.setting("ebusiness-id").orElse("");
            String pushed = root.path("EBusinessID").asString("");
            if (!eBusinessId.isBlank() && !pushed.isBlank() && !eBusinessId.equals(pushed)) {
                throw invalidSignature();
            }
            String type = form.getOrDefault("RequestType", "");
            CarrierMapping m = mapping(ctx);
            List<ShippingNotification> out = new ArrayList<>();
            for (JsonNode item : root.path("Data")) {
                out.add(notification(type, item, m));
            }
            if (out.isEmpty()) {
                out.add(new ShippingNotification(
                        NotificationKind.IGNORED, "push:" + digest(data), type, null, List.of(), null, null, false));
            }
            String ack = KdniaoCodec.ack(eBusinessId.isBlank() ? pushed : eBusinessId, clock.instant(), true, "");
            return new ParsedWebhook(out, ack, "application/json");
        }
    }

    /** 一单推送 → 通知：有轨迹为 TRACKING，否则（暂无轨迹、三天无轨迹等）IGNORED；去重键 快递公司:运单号:摘要（状态、最新轨迹时间、轨迹数）。 */
    static ShippingNotification notification(String type, JsonNode item, CarrierMapping m) {
        String shipper = item.path("ShipperCode").asString("");
        String no = item.path("LogisticCode").asString("");
        String order = item.path("OrderCode").asString("");
        List<TrackingEvent> events = events(item, m);
        String state = item.path("StateEx").asString(item.path("State").asString(""));
        String lastTime = events.isEmpty()
                ? ""
                : String.valueOf(events.getLast().eventTime().toEpochMilli());
        String eventId = shipper + ":" + no + ":"
                + digest(state + "|" + lastTime + "|" + events.size() + "|"
                        + item.path("Success").asBoolean(false));
        String shipmentId = order.isBlank() || no.isBlank() ? null : new LabelRef(shipper, order, no).encode();
        return new ShippingNotification(
                events.isEmpty() ? NotificationKind.IGNORED : NotificationKind.TRACKING,
                eventId,
                type + ":" + state,
                shipmentId,
                events,
                null,
                null,
                false);
    }

    private static SpiException invalidSignature() {
        return SpiException.invalidRequest(ShippingReasons.WEBHOOK_SIGNATURE_INVALID, "kdniao push signature invalid");
    }

    static String digest(String s) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)))
                    .substring(0, 12);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    // ---------------------------------------------------------------- 调用

    JsonNode call(CallContext ctx, String requestType, String url, ObjectNode body, boolean purchase) {
        ctx.checkDeadline();
        String eBusinessId = PluginSettings.nonBlank(ctx, "ebusiness-id")
                .orElseThrow(() -> SpiException.authFailed("kdniao ebusiness-id missing"));
        String apiKey = ctx.credentials()
                .get("apiKey")
                .filter(s -> !s.isBlank())
                .orElseThrow(() -> SpiException.authFailed("kdniao apiKey missing"));
        String data = JSON.writeValueAsString(body);
        HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofMillis(longSetting(ctx, "read-timeout-ms", 10000)))
                .header("Content-Type", "application/x-www-form-urlencoded;charset=utf-8")
                .header("User-Agent", "shop-plugin-logistics-kdniao")
                .POST(HttpRequest.BodyPublishers.ofString(
                        KdniaoCodec.form(eBusinessId, requestType, data, apiKey), StandardCharsets.UTF_8))
                .build();
        HttpResponse<String> res;
        try {
            res = http(ctx).send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (HttpConnectTimeoutException | ConnectException e) {
            throw SpiException.retryable("kdniao " + requestType + " connect failed", e);
        } catch (HttpTimeoutException e) {
            throw SpiException.unknownOutcome("kdniao " + requestType + " timeout", e);
        } catch (IOException e) {
            throw purchase
                    ? SpiException.unknownOutcome("kdniao " + requestType + " io error", e)
                    : SpiException.retryable("kdniao " + requestType + " io error", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw SpiException.unknownOutcome("kdniao " + requestType + " interrupted", e);
        }
        int s = res.statusCode();
        if (s / 100 != 2) {
            log.warn("kdniao {} http status {}", requestType, s);
            if (s == 429) {
                throw SpiException.rateLimited("kdniao " + requestType + " 429", null);
            }
            if (s == 401 || s == 403) {
                throw SpiException.authFailed("kdniao " + requestType + " " + s);
            }
            throw purchase || s >= 500
                    ? SpiException.unknownOutcome("kdniao " + requestType + " http " + s, null)
                    : SpiException.retryable("kdniao " + requestType + " http " + s);
        }
        try {
            JsonNode n = JSON.readTree(res.body());
            if (n == null || !n.isObject()) {
                throw SpiException.unknownOutcome("kdniao " + requestType + " returned non-object", null);
            }
            return n;
        } catch (JacksonException e) {
            throw SpiException.unknownOutcome("kdniao " + requestType + " returned non-json", null);
        }
    }

    private HttpClient http(CallContext ctx) {
        long connect = longSetting(ctx, "connect-timeout-ms", 3000);
        return clients.computeIfAbsent(
                connect,
                ms -> HttpClient.newBuilder()
                        .version(HttpClient.Version.HTTP_1_1)
                        .connectTimeout(Duration.ofMillis(ms))
                        .followRedirects(HttpClient.Redirect.NEVER)
                        .build());
    }

    private static long longSetting(CallContext ctx, String key, long dflt) {
        return ctx.setting(key)
                .filter(s -> s.matches("\\d{1,7}"))
                .map(Long::parseLong)
                .orElse(dflt);
    }

    private static String url(CallContext ctx, String production) {
        return PluginSettings.nonBlank(ctx, "base-url").orElse(production);
    }

    private static String eorderUrl(CallContext ctx) {
        return url(ctx, EORDER_URL);
    }

    private String shipper(CallContext ctx) {
        return mapping(ctx)
                .provider(PluginSettings.nonBlank(ctx, "shipper-code").orElse("SF"));
    }

    private static CarrierMapping mapping(CallContext ctx) {
        return CarrierMapping.of(ctx.setting(ShippingSettings.CARRIER_MAPPING).orElse(null));
    }

    /** 承运商码映射（标准码 ↔ 快递鸟码），未登记的原样（收到时转大写）。 */
    record CarrierMapping(Map<String, String> toProvider, Map<String, String> toStandard) {

        static CarrierMapping of(String json) {
            Map<String, String> to = new java.util.HashMap<>();
            Map<String, String> back = new java.util.HashMap<>();
            if (json != null && !json.isBlank()) {
                try {
                    JSON.readTree(json).properties().forEach(e -> {
                        to.put(e.getKey(), e.getValue().asString());
                        back.put(e.getValue().asString().toUpperCase(Locale.ROOT), e.getKey());
                    });
                } catch (JacksonException e) {
                    log.warn("kdniao carrier-mapping is not json, ignored");
                }
            }
            return new CarrierMapping(to, back);
        }

        String provider(String standard) {
            return standard == null ? "" : toProvider.getOrDefault(standard, standard);
        }

        String standard(String provider) {
            String p = provider == null ? "" : provider.toUpperCase(Locale.ROOT);
            return toStandard.getOrDefault(p, p);
        }
    }

    /** 供应商运单号与面单引用：{@code 快递公司:订单编号:运单号}（订单编号不含冒号）。 */
    record LabelRef(String shipper, String orderCode, String logisticCode) {

        String encode() {
            return shipper + ":" + orderCode + ":" + logisticCode;
        }

        static LabelRef parse(String s) {
            String v = s != null && s.startsWith("kdniao:") ? s.substring("kdniao:".length()) : s;
            String[] p = v == null ? new String[0] : v.split(":", -1);
            if (p.length != 3 || p[0].isBlank() || p[1].isBlank() || p[2].isBlank()) {
                throw SpiException.invalidRequest("not a kdniao shipment reference");
            }
            return new LabelRef(p[0], p[1], p[2]);
        }
    }
}
