package com.yuanyuan.plugin.supplycj;

import com.yuanyuan.common.Money;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.supply.ClaimRef;
import com.yuanyuan.spi.supply.EventTopic;
import com.yuanyuan.spi.supply.RawWebhook;
import com.yuanyuan.spi.supply.StockLevel;
import com.yuanyuan.spi.supply.SupplierEvent;
import com.yuanyuan.spi.supply.SupplierOrderRef;
import com.yuanyuan.spi.supply.SupplierOrderStatus;
import com.yuanyuan.spi.supply.SupplierShipment;
import com.yuanyuan.spi.supply.SupplyReasons;
import com.yuanyuan.spi.supply.VerifiedMessage;
import com.yuanyuan.spi.supply.WalletBalance;
import com.yuanyuan.spi.supply.WebhookPort;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * CJ webhook（供应链页「Webhook 处理」，卡 S5 步骤 11）。报文 {@code {messageId, type, messageType, params}}，3 秒内回 200，CJ 不重推。
 *
 * <ul>
 *   <li>verify：{@link CjSignature}（密钥 = 凭证 {@code openId}；没配或签名不对抛 INVALID_REQUEST(WEBHOOK_SIGNATURE_INVALID)）；去重键 = messageId
 *       （缺失时为报文 SHA-256）；主题：ORDER、ORDERSPLIT → ORDER，LOGISTIC → LOGISTIC，DISPUTE_INFO / DISPUTE → DISPUTE，其余同名
 *   <li>parse：ORDER → OrderStatusChanged（{@code orderNumber} 定位采购单、带最新 cjOrderId；报文带原订单 id {@code originalOrderId} 且不同时引用属性
 *       {@code previousSupplierOrderId}，核心把旧行置 REPLACED，S5-1）；状态已发货且带运单号时另给 ShipmentUpdated。ORDERSPLIT → OrderSplit。LOGISTIC
 *       → ShipmentUpdated（报文带旧运单号 {@code oldTrackingNumber} 时作为 previousTrackingNo，核心把旧运单置 REPLACED）。STOCK → StockChanged（只取实库）。
 *       PRODUCT / VARIANT → ProductChanged / VariantChanged（DELETE → ProductDelisted；变体带新价 → CostChanged）。DISPUTE → ClaimUpdated（文字与数字两种
 *       status 都认）。WALLET → WalletChanged。注册测试消息与认不出的 → Unrecognized。报文没带采购单号时按 CJ 订单 id 查一次详情（{@code orderNum}）。
 *   <li>register：{@code webhook/set}（product 含 VARIANT、stock、order 含 ORDERSPLIT、logistics、dispute；wallet 按文档单独一次请求）
 * </ul>
 *
 * 字段名按 CJ 文档与 cj-mock；以沙箱实际报文为准（handoff「待账号到位后复演」）。
 */
final class CjWebhookPort implements WebhookPort {

    static final byte[] ACK = "{\"code\":200,\"result\":true,\"message\":\"Success\"}".getBytes(StandardCharsets.UTF_8);

    private final CjHttp http;

    CjWebhookPort(CjHttp http) {
        this.http = http;
    }

    @Override
    public VerifiedMessage verify(CallContext ctx, RawWebhook raw) {
        String openId = ctx.credentials().get("openId").orElse(null);
        if (!CjSignature.valid(raw.body(), openId, raw.headers().get("sign"))) {
            throw SpiException.invalidRequest(SupplyReasons.WEBHOOK_SIGNATURE_INVALID, "cj webhook signature invalid");
        }
        JsonNode n = parseBody(raw.body());
        String messageId = n == null ? null : CjCodec.text(n, "messageId");
        String dedup = messageId != null ? messageId : sha256(raw.body());
        return new VerifiedMessage(
                dedup, topic(n == null ? null : CjCodec.text(n, "type")), raw.body(), raw.headers(), raw.receivedAt());
    }

    static EventTopic topic(String type) {
        String t = type == null ? "" : type.trim().toUpperCase(Locale.ROOT);
        return switch (t) {
            case "ORDER", "ORDERSPLIT", "ORDER_SPLIT" -> EventTopic.ORDER;
            case "LOGISTIC", "LOGISTICS" -> EventTopic.LOGISTIC;
            case "DISPUTE", "DISPUTE_INFO" -> EventTopic.DISPUTE;
            case "PRODUCT" -> EventTopic.PRODUCT;
            case "VARIANT" -> EventTopic.VARIANT;
            case "STOCK" -> EventTopic.STOCK;
            case "WALLET" -> EventTopic.WALLET;
            default -> null;
        };
    }

    @Override
    public List<SupplierEvent> parse(CallContext ctx, VerifiedMessage msg) {
        JsonNode n = parseBody(msg.body());
        if (n == null) {
            return List.of(new SupplierEvent.Unrecognized(msg.dedupKey(), msg.receivedAt(), "", "not json"));
        }
        String type = CjCodec.upper(CjCodec.text(n, "type", ""));
        String messageType = CjCodec.upper(CjCodec.text(n, "messageType", ""));
        JsonNode p = n.get("params");
        String id = msg.dedupKey();
        try {
            List<SupplierEvent> out = switch (type) {
                case "ORDER" -> order(ctx, id, msg.receivedAt(), p);
                case "ORDERSPLIT", "ORDER_SPLIT" -> split(ctx, id, msg.receivedAt(), p);
                case "LOGISTIC", "LOGISTICS" -> logistic(ctx, id, msg.receivedAt(), p);
                case "STOCK" -> stock(id, msg.receivedAt(), p);
                case "PRODUCT" -> product(id, msg.receivedAt(), messageType, p);
                case "VARIANT" -> variant(id, msg.receivedAt(), messageType, p);
                case "DISPUTE", "DISPUTE_INFO" -> dispute(id, msg.receivedAt(), p);
                case "WALLET" -> wallet(id, msg.receivedAt(), p);
                default -> List.of();
            };
            if (!out.isEmpty()) {
                return out;
            }
        } catch (SpiException e) {
            if (e.kind() != SpiException.Kind.INVALID_REQUEST) {
                throw e;
            }
        }
        return List.of(new SupplierEvent.Unrecognized(
                id, msg.receivedAt(), type, "type=" + type + " messageType=" + messageType));
    }

    private static Instant at(JsonNode p, Instant fallback, String... fields) {
        for (String f : fields) {
            Instant t = CjCodec.instant(CjCodec.text(p, f));
            if (t != null) {
                return t;
            }
        }
        return fallback;
    }

    private String purchaseOrderNo(CallContext ctx, JsonNode p, String... orderIds) {
        String n = CjCodec.text(p, "orderNumber");
        if (n != null) {
            return n;
        }
        for (JsonNode x : CjCodec.list(p == null ? null : p.get("storeOrderNumbers"))) {
            if (x.isValueNode() && !x.asString().isBlank()) {
                return x.asString();
            }
        }
        CjHttp.Session s = http.session(ctx);
        for (String id : orderIds) {
            if (id != null) {
                var o = CjOrders.detail(s, id);
                if (o.isPresent() && CjOrders.orderNumberOf(o.get()) != null) {
                    return CjOrders.orderNumberOf(o.get());
                }
            }
        }
        return null;
    }

    private List<SupplierEvent> order(CallContext ctx, String id, Instant received, JsonNode p) {
        String orderId = CjCodec.text(p, "cjOrderId", CjCodec.text(p, "orderId"));
        if (orderId == null) {
            return List.of();
        }
        String poNo = purchaseOrderNo(ctx, p, orderId);
        if (poNo == null) {
            return List.of();
        }
        Map<String, String> attrs = new LinkedHashMap<>();
        String original = CjCodec.text(p, "originalOrderId");
        if (original != null && !original.equals(orderId)) {
            attrs.put(CjCodec.PREVIOUS_SUPPLIER_ORDER_ID, original);
        }
        SupplierOrderRef ref = new SupplierOrderRef(orderId, poNo, attrs);
        String status = CjCodec.text(p, "orderStatus", "");
        String sub = CjCodec.text(p, "subStatus");
        boolean paidBefore = CjCodec.text(p, "payDate") != null || CjCodec.text(p, "paymentDate") != null;
        Instant t = at(p, received, "updateDate", "createDate");
        SupplierOrderStatus mapped = CjStatusMapping.map(status, sub, false);
        List<SupplierEvent> out = new ArrayList<>();
        out.add(new SupplierEvent.OrderStatusChanged(
                id + ":order", t, ref, mapped, CjStatusMapping.raw(status, sub, paidBefore)));
        String track = CjCodec.text(p, "trackNumber");
        if (track != null && (mapped == SupplierOrderStatus.SHIPPED || mapped == SupplierOrderStatus.DELIVERED)) {
            out.add(new SupplierEvent.ShipmentUpdated(
                    id + ":ship",
                    t,
                    ref,
                    new SupplierShipment(
                            track,
                            CjCodec.text(p, "trackingProvider", CjCodec.text(p, "logisticName", "")),
                            CjCodec.text(p, "oldTrackNumber", ""),
                            List.of(),
                            at(p, t, "deliveryDate"),
                            Map.of())));
        }
        return out;
    }

    private List<SupplierEvent> split(CallContext ctx, String id, Instant received, JsonNode p) {
        String original = CjCodec.text(p, "originalOrderId");
        if (original == null) {
            return List.of();
        }
        List<String> parts = new ArrayList<>();
        for (JsonNode x : CjCodec.list(p.get("splitOrderList"))) {
            String part = CjCodec.text(x, "orderId", CjCodec.text(x, "orderCode"));
            if (part != null) {
                parts.add(part);
            }
        }
        if (parts.isEmpty()) {
            return List.of();
        }
        String poNo = purchaseOrderNo(ctx, p, parts.getFirst(), original);
        if (poNo == null) {
            return List.of();
        }
        return List.of(new SupplierEvent.OrderSplit(
                id + ":split",
                at(p, received, "orderSplitTime"),
                SupplierOrderRef.of(original, poNo),
                parts.stream().map(x -> SupplierOrderRef.of(x, poNo)).toList()));
    }

    private List<SupplierEvent> logistic(CallContext ctx, String id, Instant received, JsonNode p) {
        String orderId = CjCodec.text(p, "orderId", CjCodec.text(p, "cjOrderId"));
        String track = CjCodec.text(p, "trackingNumber", CjCodec.text(p, "trackNumber"));
        if (orderId == null || track == null) {
            return List.of();
        }
        String poNo = purchaseOrderNo(ctx, p, orderId);
        if (poNo == null) {
            return List.of();
        }
        return List.of(new SupplierEvent.ShipmentUpdated(
                id + ":ship",
                at(p, received, "updateDate", "trackingTime"),
                SupplierOrderRef.of(orderId, poNo),
                new SupplierShipment(
                        track,
                        CjCodec.text(p, "trackingProvider", CjCodec.text(p, "logisticName", "")),
                        CjCodec.text(p, "oldTrackingNumber", CjCodec.text(p, "oldTrackNumber", "")),
                        List.of(),
                        at(p, received, "shippedTime", "updateDate"),
                        Map.of())));
    }

    private static List<SupplierEvent> stock(String id, Instant received, JsonNode p) {
        List<StockLevel> levels = new ArrayList<>();
        List<JsonNode> entries = new ArrayList<>();
        if (p != null && p.isObject() && CjCodec.text(p, "vid") == null) {
            // {"<vid>": [ {areaEn, countryCode, cjInventoryNum}, … ]}
            for (var e : p.properties()) {
                for (JsonNode w : CjCodec.list(e.getValue())) {
                    ObjectNode copy = w.isObject() ? ((ObjectNode) w).deepCopy() : CjCodec.object();
                    copy.put("vid", e.getKey());
                    entries.add(copy);
                }
            }
        } else {
            entries.addAll(CjCodec.list(p));
        }
        for (JsonNode w : entries) {
            String vid = CjCodec.text(w, "vid");
            String country = CjCodec.text(w, "countryCode", "US");
            if (vid == null || !"US".equalsIgnoreCase(country)) {
                continue;
            }
            long qty = CjCodec.longValue(w, "cjInventoryNum", CjCodec.longValue(w, "storageNum", -1));
            if (qty < 0) {
                continue;
            }
            levels.add(new StockLevel(vid, CjCodec.text(w, "areaEn", country), qty, at(w, received, "updateDate")));
        }
        return levels.isEmpty() ? List.of() : List.of(new SupplierEvent.StockChanged(id + ":stock", received, levels));
    }

    private static List<SupplierEvent> product(String id, Instant received, String messageType, JsonNode p) {
        String pid = CjCodec.text(p, "pid");
        if (pid == null) {
            return List.of();
        }
        Instant t = at(p, received, "updateDate");
        if ("DELETE".equals(messageType)) {
            return List.of(new SupplierEvent.ProductDelisted(id + ":product", t, pid, List.of()));
        }
        Map<String, String> attrs = new LinkedHashMap<>();
        putIf(attrs, "productNameEn", CjCodec.text(p, "productNameEn"));
        return List.of(new SupplierEvent.ProductChanged(id + ":product", t, pid, attrs));
    }

    private static List<SupplierEvent> variant(String id, Instant received, String messageType, JsonNode p) {
        String vid = CjCodec.text(p, "vid");
        if (vid == null) {
            return List.of();
        }
        String pid = CjCodec.text(p, "pid");
        Instant t = at(p, received, "updateDate");
        if ("DELETE".equals(messageType) && pid != null) {
            return List.of(new SupplierEvent.ProductDelisted(id + ":variant", t, pid, List.of(vid)));
        }
        List<SupplierEvent> out = new ArrayList<>();
        out.add(new SupplierEvent.VariantChanged(id + ":variant", t, pid, vid, Map.of()));
        Money price = CjCodec.usd(p, "variantSellPrice");
        if (price != null) {
            out.add(new SupplierEvent.CostChanged(id + ":cost", t, vid, price));
        }
        return out;
    }

    private static List<SupplierEvent> dispute(String id, Instant received, JsonNode p) {
        String disputeId = CjCodec.text(p, "disputeId", CjCodec.text(p, "id"));
        String claimNo = CjCodec.text(p, "businessDisputeId");
        if (disputeId == null || claimNo == null) {
            return List.of();
        }
        String raw = CjCodec.text(p, "status", CjCodec.text(p, "disputeStatus", ""));
        return List.of(new SupplierEvent.ClaimUpdated(
                id + ":dispute",
                at(p, received, "updateDate"),
                new ClaimRef(disputeId, claimNo),
                CjClaimPort.status(raw),
                raw));
    }

    private static List<SupplierEvent> wallet(String id, Instant received, JsonNode p) {
        Money amount = CjCodec.usd(p, "amount");
        if (amount == null) {
            return List.of();
        }
        Instant t = at(p, received, "updateDate", "createDate");
        return List.of(new SupplierEvent.WalletChanged(
                id + ":wallet", t, new WalletBalance(amount, CjCodec.usdOrZero(p, "freezeAmount"), t)));
    }

    @Override
    public void register(CallContext ctx, URI callback, Set<EventTopic> topics) {
        CjHttp.Session s = http.session(ctx);
        ObjectNode body = CjCodec.object();
        Map<String, Boolean> keys = new LinkedHashMap<>();
        for (EventTopic t : topics) {
            switch (t) {
                case PRODUCT, VARIANT -> keys.put("product", true);
                case STOCK -> keys.put("stock", true);
                case ORDER -> keys.put("order", true);
                case LOGISTIC -> keys.put("logistics", true);
                case DISPUTE -> keys.put("dispute", true);
                case WALLET -> keys.put("wallet", true);
            }
        }
        boolean wallet = keys.remove("wallet") != null;
        for (String k : keys.keySet()) {
            ObjectNode e = body.putObject(k).put("type", "ENABLE");
            e.putArray("callbackUrls").add(callback.toString());
        }
        if (!keys.isEmpty()) {
            s.require(s.post("webhookSet", "webhook/set", body, 0, true), "webhookSet", true);
        }
        if (wallet) {
            ObjectNode w = CjCodec.object();
            ObjectNode e = w.putObject("wallet").put("type", "ENABLE");
            e.putArray("callbackUrls").add(callback.toString());
            s.require(s.post("webhookSetWallet", "webhook/set", w, 0, true), "webhookSetWallet", true);
        }
    }

    @Override
    public byte[] ackBody() {
        return ACK.clone();
    }

    private static JsonNode parseBody(byte[] body) {
        try {
            JsonNode n = CjCodec.parse(new String(body, StandardCharsets.UTF_8));
            return n != null && n.isObject() ? n : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static String sha256(byte[] body) {
        try {
            return "sha256:"
                    + HexFormat.of()
                            .formatHex(MessageDigest.getInstance("SHA-256").digest(body));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void putIf(Map<String, String> m, String k, String v) {
        if (v != null) {
            m.put(k, v);
        }
    }
}
