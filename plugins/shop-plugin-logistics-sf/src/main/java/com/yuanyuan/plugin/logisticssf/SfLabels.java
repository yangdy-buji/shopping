package com.yuanyuan.plugin.logisticssf;

import com.yuanyuan.common.Money;
import com.yuanyuan.pluginkit.PluginSettings;
import com.yuanyuan.spi.Address;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.logistics.CreateShipmentRequest;
import com.yuanyuan.spi.logistics.LabelPort;
import com.yuanyuan.spi.logistics.PurchasedLabel;
import com.yuanyuan.spi.logistics.ShipmentDirection;
import com.yuanyuan.spi.logistics.ShipmentDraft;
import com.yuanyuan.spi.logistics.ShipmentOutcome;
import com.yuanyuan.spi.logistics.ShippingParty;
import com.yuanyuan.spi.logistics.ShippingReasons;
import com.yuanyuan.spi.logistics.VoidResult;
import com.yuanyuan.spi.logistics.VoidStatus;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.util.Currency;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * 顺丰电子面单：下单、取消、取面单 PDF。
 *
 * <p>防重复下单：客户订单号由平台幂等键与收寄件信息算出，同一张单重试时不变。公开文档对重复订单号有两种说法——返回第一次的运单号、或报 8016，
 * 两种都处理：8016 时用 {@code EXP_RECE_SEARCH_ORDER_RESP} 取回第一次的结果。收寄件信息改过之后订单号跟着变，免得取回按旧地址下的单。
 */
final class SfLabels implements LabelPort {

    static final String CREATE = "EXP_RECE_CREATE_ORDER";
    static final String SEARCH = "EXP_RECE_SEARCH_ORDER_RESP";
    static final String UPDATE = "EXP_RECE_UPDATE_ORDER";
    static final String PRINT = "COM_RECE_CLOUD_PRINT_WAYBILLS";

    static final int REMARK_MAX = 100;

    /** 查不到这个订单号。 */
    private static final Set<String> NOT_FOUND = Set.of("8018", "6150");

    /** 取消时已经是取消状态。 */
    private static final Set<String> ALREADY_CANCELLED = Set.of("8037", "8253");

    /** 月结卡号与协议问题：改配置才能好，不是这一单的问题。 */
    private static final Map<String, String> ACCOUNT_ERRORS = Map.of(
            "6126", "月结卡号不合法",
            "8114", "没有使用这个月结卡号的权限",
            "8119", "月结卡号不存在或已失效",
            "8179", "月结卡号没有对应的协议",
            "8256", "不支持这种付款方式",
            "20052", "月结卡号不匹配");

    /** 20004 是必填项为空；其余必填项由接入包固定填写，只有收寄件人的电话、地址等可能为空。 */
    private static final Map<String, String> ADDRESS_ERRORS = Map.of(
            "1010", "寄件地址不完整",
            "1011", "寄件联系人不完整",
            "1012", "寄件电话不完整",
            "1014", "收件地址不完整",
            "1015", "收件联系人不完整",
            "1016", "收件电话不完整",
            "8196", "电话号码异常",
            "20004", "收寄件人信息缺少必填项");

    private static final Map<String, String> CARRIER_ERRORS = Map.of(
            "1023", "托寄物信息不完整",
            "8057", "快件产品类型错误",
            "8096", "超出营业时间",
            "8177", "高峰管控，暂不收件",
            "20035", "托寄物是违禁品",
            "20036", "不满足所选快件产品的条件");

    private static final LocalTime PICKUP_FROM = LocalTime.of(9, 0);
    private static final LocalTime PICKUP_TO = LocalTime.of(18, 0);
    private static final LocalTime PICKUP_CUTOFF = LocalTime.of(16, 0);

    private final SfClient client;
    private final Clock clock;

    SfLabels(SfClient client, Clock clock) {
        this.client = client;
        this.clock = clock;
    }

    @Override
    public ShipmentOutcome createShipment(CallContext ctx, CreateShipmentRequest request) {
        ShipmentDraft d = request.draft();
        boolean ret = d.direction() == ShipmentDirection.RETURN;
        // 退货：收发件人按原发货单传入，由包对调（买家寄回仓库）
        ArrayNode contacts = SfClient.JSON.createArrayNode();
        contacts.add(contact(1, ret ? d.to() : d.from()));
        contacts.add(contact(2, ret ? d.from() : d.to()));
        String orderId = SfCodec.orderId(request.idempotencyKey(), contacts.toString());
        String product = product(ctx, ret);

        ObjectNode body = SfClient.JSON.createObjectNode();
        body.put("language", "zh-CN");
        body.put("orderId", orderId);
        body.putArray("cargoDetails").addObject().put("name", goodsName(ctx, d));
        body.set("contactInfoList", contacts);
        body.put("monthlyCard", SfClient.credential(ctx, "monthlyCard"));
        body.put("payMethod", 1);
        body.put("expressTypeId", Integer.parseInt(product));
        body.put("parcelQty", 1);
        BigDecimal kg = d.parcel() == null ? null : SfCodec.kg(d.parcel().weightOz());
        if (kg != null) {
            body.put("totalWeight", kg);
        }
        pickup(body, ret || (d.options() != null && d.options().courierPickup()));
        if (d.options() != null && d.options().labelRemark() != null) {
            String remark = d.options().labelRemark().strip();
            body.put("remark", remark.length() > REMARK_MAX ? remark.substring(0, REMARK_MAX) : remark);
        }
        body.put("isReturnRoutelabel", 1);
        body.put("isGenWaybillNo", 1);
        body.put("isUnifiedWaybillNo", 1);

        JsonNode r = client.order(ctx, CREATE, body, SfClient.timeout(ctx));
        String error = SfClient.businessError(r);
        if ("8016".equals(error)) {
            r = client.order(
                    ctx,
                    SEARCH,
                    SfClient.JSON
                            .createObjectNode()
                            .put("searchType", "1")
                            .put("orderId", orderId)
                            .put("language", "zh-CN"),
                    SfClient.timeout(ctx));
            error = SfClient.businessError(r);
            if (error != null && ALREADY_CANCELLED.contains(error)) {
                // 这个订单号在顺丰已取消（如在控制台取消）：没有有效运单，订单号也不能再用，重试没有意义
                return new ShipmentOutcome.Rejected(
                        ShippingReasons.CARRIER_REJECTED, error + " 这一单在顺丰已取消，不能用原订单号重下，请手工录运单号发货");
            }
            if (error != null) {
                // 说重复又查不到：不能当成没下单
                throw SpiException.unknownOutcome(
                        "sf " + SEARCH + " code " + error
                                + (NOT_FOUND.contains(error) ? " after a duplicate order" : ""),
                        null);
            }
        }
        return error != null ? rejectOrThrow(error) : outcome(SfClient.msgData(r), orderId, product);
    }

    /** 托寄物名称：平台给的商品名（cn-#162），没有时用参数 {@code goods-name}。 */
    private static String goodsName(CallContext ctx, ShipmentDraft d) {
        String name = d.options() == null ? null : d.options().goodsName();
        return name != null && !name.isBlank()
                ? name.strip()
                : ctx.setting("goods-name").filter(s -> !s.isBlank()).orElse("商品");
    }

    /** 下单与查单的应答：不可收派是被拒；没有母单号时结果未知（人工确认中），平台以后用同一订单号再试。 */
    private static ShipmentOutcome outcome(JsonNode data, String orderId, String product) {
        if ("3".equals(data.path("filterResult").asString("").trim())) {
            return switch (data.path("remark").asString("").trim()) {
                case "1" -> new ShipmentOutcome.Rejected(ShippingReasons.ADDRESS_INVALID, "收件地址超出顺丰服务范围");
                case "2" -> new ShipmentOutcome.Rejected(ShippingReasons.ADDRESS_INVALID, "寄件地址超出顺丰服务范围");
                default -> new ShipmentOutcome.Rejected(ShippingReasons.CARRIER_REJECTED, "顺丰不收派这一单");
            };
        }
        String waybill = "";
        for (JsonNode n : data.path("waybillNoInfoList")) {
            if ("1".equals(n.path("waybillType").asString("1").trim())) {
                waybill = n.path("waybillNo").asString("").trim();
                break;
            }
        }
        if (!LabelRef.validWaybill(waybill)) {
            throw SpiException.unknownOutcome("sf order has no waybill yet", null);
        }
        LabelRef ref = new LabelRef(orderId, waybill);
        return new ShipmentOutcome.Purchased(new PurchasedLabel(
                ref.encode(),
                SfShippingProvider.CARRIER,
                SfShippingProvider.CARRIER + "_" + product,
                waybill,
                LabelRef.URL_PREFIX + ref.encode(),
                "PDF",
                null,
                // 月结，下单时不知道运费；实际运费按清单另查
                Money.zero(Currency.getInstance("CNY"))));
    }

    private static ShipmentOutcome rejectOrThrow(String code) {
        String account = ACCOUNT_ERRORS.get(code);
        if (account != null) {
            throw SpiException.authFailed("sf " + CREATE + " " + code + " " + account);
        }
        String address = ADDRESS_ERRORS.get(code);
        if (address != null) {
            return new ShipmentOutcome.Rejected(ShippingReasons.ADDRESS_INVALID, code + " " + address);
        }
        String carrier = CARRIER_ERRORS.get(code);
        if (carrier != null) {
            return new ShipmentOutcome.Rejected(ShippingReasons.CARRIER_REJECTED, code + " " + carrier);
        }
        // 认不出的错误码按结果未知：重试用同一订单号，不会重复下单
        throw SpiException.unknownOutcome("sf " + CREATE + " code " + code, null);
    }

    /** 同一订单号重新下单就能取回第一次的结果，平台不登记供应商运单，不会调到这里。 */
    @Override
    public Optional<PurchasedLabel> findPurchased(CallContext ctx, String providerShipmentId) {
        throw SpiException.unsupported("sf findPurchased (resubmit with the same idempotency key instead)");
    }

    /** 每次现取：同步打印接口返回文件链接与令牌，只向顺丰域名（或配置的网关地址）下载。 */
    @Override
    public byte[] downloadLabel(CallContext ctx, String labelUrl) {
        LabelRef ref = LabelRef.parse(labelUrl);
        ObjectNode body = SfClient.JSON.createObjectNode();
        String template = PluginSettings.nonBlank(ctx, "label-template").orElse("fm_150_standard");
        // 模板编码以顾客编码结尾，运行时拼，不写进配置与日志
        body.put("templateCode", template + "_" + SfClient.credential(ctx, "partnerId"));
        body.put("version", "2.0");
        body.put("fileType", "pdf");
        body.put("sync", true);
        body.putArray("documents").addObject().put("masterWaybillNo", ref.waybillNo());
        long timeout = Math.min(SfClient.timeout(ctx), 7_000);
        JsonNode r = client.call(ctx, PRINT, body, timeout);
        if (!Boolean.parseBoolean(r.path("success").asString("false").trim())) {
            throw SfClient.failure(PRINT, SfClient.businessError(r));
        }
        JsonNode file = r.path("obj").path("files").path(0);
        URI uri = fileUri(ctx, file.path("url").asString(""));
        try {
            HttpResponse<byte[]> res = client.http(ctx)
                    .send(
                            HttpRequest.newBuilder(uri)
                                    .timeout(Duration.ofMillis(timeout))
                                    .header("X-Auth-token", file.path("token").asString(""))
                                    .GET()
                                    .build(),
                            HttpResponse.BodyHandlers.ofByteArray());
            if (res.statusCode() / 100 != 2 || res.body().length == 0) {
                throw SpiException.retryable("sf label file http " + res.statusCode());
            }
            return res.body();
        } catch (IOException e) {
            throw SpiException.retryable("sf label file io error", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw SpiException.retryable("sf label file interrupted", e);
        }
    }

    /** 令牌只发给顺丰：https 且是 sf-express.com 的域名；配置了 base-url（测试或代理）时也允许同一主机。 */
    private static URI fileUri(CallContext ctx, String url) {
        URI uri;
        try {
            uri = URI.create(url);
        } catch (IllegalArgumentException e) {
            // 不带原异常：里面有链接
            throw SpiException.retryable("sf label file url is not valid");
        }
        String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(java.util.Locale.ROOT);
        boolean sf = "https".equalsIgnoreCase(uri.getScheme())
                && (host.equals("sf-express.com") || host.endsWith(".sf-express.com"));
        boolean configured = PluginSettings.nonBlank(ctx, "base-url")
                .map(URI::create)
                .filter(b -> host.equalsIgnoreCase(b.getHost()) && b.getPort() == uri.getPort())
                .isPresent();
        if (!sf && !configured) {
            throw SpiException.retryable("sf label file url is not an sf address");
        }
        return uri;
    }

    @Override
    public VoidResult voidShipment(CallContext ctx, String providerShipmentId) {
        LabelRef ref = LabelRef.parse(providerShipmentId);
        ObjectNode body = SfClient.JSON.createObjectNode();
        body.put("orderId", ref.orderId());
        body.put("dealType", 2);
        body.put("language", "zh-CN");
        body.putArray("waybillNoInfoList").addObject().put("waybillType", 1).put("waybillNo", ref.waybillNo());
        JsonNode r = client.call(ctx, UPDATE, body, SfClient.timeout(ctx));
        String error = SfClient.businessError(r);
        if (error == null) {
            String status = SfClient.msgData(r).path("resStatus").asString("").trim();
            // 月结没有预付的钱，取消成功就算完成
            return "2".equals(status)
                    ? new VoidResult(VoidStatus.REFUNDED, null)
                    : new VoidResult(VoidStatus.REJECTED, "sf resStatus " + SfCodec.code(status));
        }
        if (ALREADY_CANCELLED.contains(error)) {
            return new VoidResult(VoidStatus.REFUNDED, null);
        }
        if ("S0003".equals(error) || "NO_CODE".equals(error)) {
            throw SfClient.failure(UPDATE, error);
        }
        if (ACCOUNT_ERRORS.containsKey(error)) {
            throw SpiException.authFailed("sf " + UPDATE + " " + error);
        }
        return new VoidResult(VoidStatus.REJECTED, "sf " + error);
    }

    /** 快件产品：发货件 {@code express-type}（缺省同时效用的 {@code business-type}），退货件 {@code return-express-type}（缺省同发货件）。 */
    private static String product(CallContext ctx, boolean ret) {
        String out = PluginSettings.nonBlank(ctx, "express-type")
                .or(() -> PluginSettings.nonBlank(ctx, "business-type"))
                .orElse("2");
        String v = ret ? PluginSettings.nonBlank(ctx, "return-express-type").orElse(out) : out;
        if (!v.matches("\\d{1,6}")) {
            throw SpiException.invalidRequest("sf express type must be a number");
        }
        return v;
    }

    /** 通知快递员上门时带取件时段；否则由仓库按日交接，不通知。 */
    private void pickup(ObjectNode body, boolean courier) {
        body.put("isDocall", courier ? 1 : 0);
        if (courier) {
            ZonedDateTime[] slot = pickupSlot(clock.instant());
            body.put("sendStartTm", SfCodec.time(slot[0].toInstant()));
            body.putArray("extraInfoList")
                    .addObject()
                    .put("attrName", "pickupAppointEndTime")
                    .put("attrVal", SfCodec.time(slot[1].toInstant()));
        }
    }

    /** 取件时段（北京时间，与快递鸟接入包一致）：16:00 前约当天，从一小时后（不早于 09:00）到 18:00；之后约第二天 09:00–18:00。 */
    static ZonedDateTime[] pickupSlot(Instant now) {
        ZonedDateTime t = now.atZone(SfCodec.BEIJING);
        if (!t.toLocalTime().isBefore(PICKUP_CUTOFF)) {
            ZonedDateTime next = t.plusDays(1);
            return new ZonedDateTime[] {next.with(PICKUP_FROM), next.with(PICKUP_TO)};
        }
        ZonedDateTime from = t.plusHours(1);
        ZonedDateTime open = t.with(PICKUP_FROM);
        return new ZonedDateTime[] {from.isBefore(open) ? open : from, t.with(PICKUP_TO)};
    }

    private static ObjectNode contact(int type, ShippingParty p) {
        ObjectNode n = SfClient.JSON.createObjectNode();
        n.put("contactType", type);
        if (p.company() != null && !p.company().isBlank()) {
            n.put("company", p.company().strip());
        }
        n.put("contact", text(p.name()));
        String phone = p.phone() == null ? "" : p.phone().replaceAll("[^0-9-]", "");
        n.put(phone.matches("1\\d{10}") ? "mobile" : "tel", phone);
        Address a = p.address();
        n.put("country", "CN");
        n.put("province", text(a.state()));
        n.put("city", text(a.city()));
        n.put("county", text(a.district()));
        n.put("address", text(a.line1()) + text(a.line2()));
        if (a.postalCode() != null && !a.postalCode().isBlank()) {
            n.put("postCode", a.postalCode());
        }
        return n;
    }

    private static String text(String s) {
        return s == null ? "" : s.strip();
    }
}
