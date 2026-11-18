package com.yuanyuan.testplugin.supplymemory;

import com.yuanyuan.common.Money;
import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.supply.EventTopic;
import com.yuanyuan.spi.supply.RawWebhook;
import com.yuanyuan.spi.supply.StockLevel;
import com.yuanyuan.spi.supply.SupplierEvent;
import com.yuanyuan.spi.supply.SupplierOrderRef;
import com.yuanyuan.spi.supply.SupplierOrderStatus;
import com.yuanyuan.spi.supply.SupplierShipment;
import com.yuanyuan.spi.supply.SupplyReasons;
import com.yuanyuan.spi.supply.VerifiedMessage;
import com.yuanyuan.spi.supply.WebhookPort;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * 内存供应商的 webhook。报文是 UTF-8 的 {@code 键=值} 行，必有 {@code messageId}、{@code type}、{@code at}（ISO 时间）：
 *
 * <ul>
 *   <li>{@code type=STOCK}：{@code variant}、{@code available}
 *   <li>{@code type=COST}：{@code variant}、{@code cost}（美元）
 *   <li>{@code type=DELISTED}：{@code product}
 *   <li>{@code type=ORDER}：{@code orderId}、{@code poNo}、{@code status}（{@code SupplierOrderStatus} 名称）
 *   <li>{@code type=SHIPMENT}：{@code orderId}、{@code poNo}、{@code trackingNo}、{@code carrier}、可选 {@code previousTrackingNo}
 *   <li>其他 type：{@code Unrecognized}
 * </ul>
 *
 * 签名头 {@code x-memory-signature} = hex(HMAC-SHA256(凭证 {@code webhookSecret}, 请求体))；没有密钥一律验签失败。
 */
final class MemoryWebhooks implements WebhookPort {

    static final String SIGNATURE_HEADER = "x-memory-signature";

    static String sign(String secret, byte[] body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(body));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public VerifiedMessage verify(CallContext ctx, RawWebhook raw) {
        String secret = ctx.credentials().get("webhookSecret").orElse(null);
        String sig = raw.headers().get(SIGNATURE_HEADER);
        byte[] body = raw.body();
        if (secret == null
                || sig == null
                || !MessageDigest.isEqual(
                        sign(secret, body).getBytes(StandardCharsets.US_ASCII),
                        sig.getBytes(StandardCharsets.US_ASCII))) {
            throw SpiException.invalidRequest(SupplyReasons.WEBHOOK_SIGNATURE_INVALID, "memory: bad webhook signature");
        }
        Map<String, String> f = fields(body);
        String id = f.get("messageId");
        if (id == null || id.isBlank()) {
            throw SpiException.invalidRequest(
                    SupplyReasons.WEBHOOK_SIGNATURE_INVALID, "memory: message without messageId");
        }
        return new VerifiedMessage(id, topic(f.get("type")), body, raw.headers(), raw.receivedAt());
    }

    @Override
    public List<SupplierEvent> parse(CallContext ctx, VerifiedMessage msg) {
        Map<String, String> f = fields(msg.body());
        String key = msg.dedupKey();
        Instant at = f.containsKey("at") ? Instant.parse(f.get("at")) : msg.receivedAt();
        String type = f.getOrDefault("type", "");
        try {
            SupplierEvent e = switch (type) {
                case "STOCK" ->
                    new SupplierEvent.StockChanged(
                            key,
                            at,
                            List.of(new StockLevel(f.get("variant"), "", Long.parseLong(f.get("available")), at)));
                case "COST" -> new SupplierEvent.CostChanged(key, at, f.get("variant"), Money.usd(f.get("cost")));
                case "DELISTED" -> new SupplierEvent.ProductDelisted(key, at, f.get("product"), List.of());
                case "ORDER" ->
                    new SupplierEvent.OrderStatusChanged(
                            key,
                            at,
                            SupplierOrderRef.of(f.get("orderId"), f.get("poNo")),
                            SupplierOrderStatus.valueOf(f.get("status")),
                            "mem_" + f.get("status").toLowerCase());
                case "SHIPMENT" ->
                    new SupplierEvent.ShipmentUpdated(
                            key,
                            at,
                            SupplierOrderRef.of(f.get("orderId"), f.get("poNo")),
                            new SupplierShipment(
                                    f.get("trackingNo"),
                                    f.get("carrier"),
                                    f.get("previousTrackingNo"),
                                    List.of(),
                                    at,
                                    Map.of()));
                default -> new SupplierEvent.Unrecognized(key, at, type, "unknown memory message type");
            };
            return List.of(e);
        } catch (RuntimeException e) {
            return List.of(new SupplierEvent.Unrecognized(key, at, type, "malformed memory message"));
        }
    }

    @Override
    public void register(CallContext ctx, URI callback, Set<EventTopic> topics) {
        // 内存供应商不需要登记回调
    }

    @Override
    public byte[] ackBody() {
        return "OK".getBytes(StandardCharsets.UTF_8);
    }

    private static EventTopic topic(String type) {
        if (type == null) {
            return null;
        }
        return switch (type) {
            case "STOCK" -> EventTopic.STOCK;
            case "COST", "DELISTED" -> EventTopic.PRODUCT;
            case "ORDER" -> EventTopic.ORDER;
            case "SHIPMENT" -> EventTopic.LOGISTIC;
            default -> null;
        };
    }

    static Map<String, String> fields(byte[] body) {
        Map<String, String> out = new LinkedHashMap<>();
        for (String line : new String(body, StandardCharsets.UTF_8).split("\n")) {
            int eq = line.indexOf('=');
            if (eq > 0) {
                out.put(line.substring(0, eq).trim(), line.substring(eq + 1).trim());
            }
        }
        return out;
    }
}
