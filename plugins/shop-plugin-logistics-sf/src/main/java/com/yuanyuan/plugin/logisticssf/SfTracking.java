package com.yuanyuan.plugin.logisticssf;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.logistics.NotificationKind;
import com.yuanyuan.spi.logistics.ParsedWebhook;
import com.yuanyuan.spi.logistics.ShippingNotification;
import com.yuanyuan.spi.logistics.ShippingReasons;
import com.yuanyuan.spi.logistics.TrackingEvent;
import com.yuanyuan.spi.logistics.TrackingHint;
import com.yuanyuan.spi.logistics.TrackingPort;
import com.yuanyuan.spi.logistics.WebhookPort;
import com.yuanyuan.spi.logistics.WebhookRequest;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * 顺丰路由：查询 {@code EXP_RECE_SEARCH_ROUTES} 与推送 RoutePushService。
 *
 * <p>推送报文没有签名，所以做两道检查：推送地址最后一段是不可猜的密钥（凭证 {@code pushToken}）；推送内容只用来知道哪一单有变化，
 * 轨迹一律按订单号回查，以查询结果为准。
 */
final class SfTracking implements TrackingPort, WebhookPort {

    static final String ROUTES = "EXP_RECE_SEARCH_ROUTES";

    /** 密钥短于这个长度当作没配置。 */
    static final int TOKEN_MIN = 24;

    /** 路由推送每次最多 10 条；查询每次最多 10 个单号。 */
    static final int BATCH = 10;

    private static final String ACK = "{\"return_code\":\"0000\",\"return_msg\":\"成功\"}";

    private final SfClient client;

    SfTracking(SfClient client) {
        this.client = client;
    }

    /** 经本应用下的单，顺丰自动推送；别的运单没有订阅接口，靠平台定时查询。非顺丰运单顺丰查不到。 */
    @Override
    public void subscribe(CallContext ctx, String carrierCode, String trackingNo) {
        if (!SfShippingProvider.CARRIER.equals(carrierCode)) {
            throw SpiException.businessRejected("TRACKING_REJECTED", "sf only tracks SF waybills");
        }
    }

    @Override
    public List<TrackingEvent> query(CallContext ctx, String carrierCode, String trackingNo) {
        return query(ctx, carrierCode, trackingNo, TrackingHint.NONE);
    }

    @Override
    public List<TrackingEvent> query(CallContext ctx, String carrierCode, String trackingNo, TrackingHint hint) {
        if (!SfShippingProvider.CARRIER.equals(carrierCode)) {
            return List.of();
        }
        return routes(ctx, "1", List.of(trackingNo), hint == null ? null : hint.phoneLast4())
                .getOrDefault(trackingNo, List.of());
    }

    /** 按运单号（1）或订单号（2）查，结果按运单号分组、时间升序。 */
    private Map<String, List<TrackingEvent>> routes(
            CallContext ctx, String type, Collection<String> numbers, String phoneLast4) {
        ObjectNode body = SfClient.JSON.createObjectNode();
        body.put("language", "zh-CN");
        body.put("trackingType", type);
        ArrayNode list = body.putArray("trackingNumber");
        numbers.forEach(list::add);
        body.put("methodType", "1");
        if (phoneLast4 != null && !phoneLast4.isBlank()) {
            body.put("checkPhoneNo", phoneLast4);
        }
        JsonNode r = client.call(ctx, ROUTES, body, SfClient.timeout(ctx));
        String error = SfClient.businessError(r);
        if (error != null) {
            throw SfClient.failure(ROUTES, error);
        }
        Map<String, List<TrackingEvent>> out = new LinkedHashMap<>();
        for (JsonNode resp : SfClient.msgData(r).path("routeResps")) {
            String no = resp.path("mailNo").asString("").trim();
            List<TrackingEvent> events = new ArrayList<>();
            for (JsonNode n : resp.path("routes")) {
                List<Instant> at = SfCodec.times(n.path("acceptTime").asString(""));
                if (at.isEmpty()) {
                    continue;
                }
                String op = SfCodec.code(n.path("opCode").asString(""));
                String place = n.path("acceptAddress").asString("").trim();
                events.add(new TrackingEvent(
                        SfShippingProvider.CARRIER,
                        no,
                        at.getFirst(),
                        SfCodec.status(SfCodec.code(n.path("firstStatusCode").asString("")), op),
                        op,
                        n.path("remark").asString(""),
                        place.isEmpty() ? null : place,
                        null,
                        false,
                        false));
            }
            events.sort(Comparator.comparing(TrackingEvent::eventTime));
            out.put(no, List.copyOf(events));
        }
        return out;
    }

    // ---------------------------------------------------------------- 推送

    @Override
    public ShippingNotification parse(CallContext ctx, WebhookRequest request) {
        return parseAll(ctx, request).notifications().getFirst();
    }

    @Override
    public ParsedWebhook parseAll(CallContext ctx, WebhookRequest request) {
        String token = ctx.credentials().get("pushToken").orElse("").trim();
        String given = request.headers().getOrDefault(WebhookRequest.PATH_TOKEN, "");
        if (token.length() < TOKEN_MIN
                || !MessageDigest.isEqual(
                        token.getBytes(StandardCharsets.UTF_8), given.getBytes(StandardCharsets.UTF_8))) {
            throw invalid("push address key");
        }
        // 运单号 → 客户订单号
        Map<String, String> orders = new TreeMap<>();
        for (JsonNode n : pushed(request.body())) {
            String no = n.path("mailno").asString("").trim();
            String order = n.path("orderid").asString("").trim();
            if (LabelRef.validWaybill(no) && LabelRef.valid(order)) {
                orders.put(no, order);
            }
        }
        if (orders.size() > BATCH) {
            throw invalid("too many waybills");
        }
        String digest = SfCodec.digest(new String(request.body(), StandardCharsets.UTF_8));
        Map<String, List<TrackingEvent>> found = orders.isEmpty() ? Map.of() : confirm(ctx, orders);
        List<ShippingNotification> out = new ArrayList<>();
        orders.forEach((no, order) -> {
            List<TrackingEvent> events = found.getOrDefault(no, List.of());
            if (!events.isEmpty()) {
                TrackingEvent last = events.getLast();
                String id = no + ":" + SfCodec.digest(events.size() + "|" + last.eventTime() + "|" + last.rawCode());
                out.add(notification(NotificationKind.TRACKING, id, new LabelRef(order, no).encode(), events));
            }
        });
        if (out.isEmpty()) {
            // 查不到（沙箱的模拟推送、还没入库）：收下不处理，平台定时查询兜底
            out.add(notification(NotificationKind.IGNORED, "push:" + digest, null, List.of()));
        }
        return new ParsedWebhook(out, ACK, "application/json");
    }

    /** 按订单号回查。失败一律按可重试抛出：平台回 5xx；INVALID_REQUEST 会被平台当成验签失败。 */
    private Map<String, List<TrackingEvent>> confirm(CallContext ctx, Map<String, String> orders) {
        try {
            return routes(ctx, "2", List.copyOf(new LinkedHashSet<>(orders.values())), null);
        } catch (SpiException e) {
            throw SpiException.retryable("sf push not confirmed: " + e.getMessage(), e);
        }
    }

    private static ShippingNotification notification(
            NotificationKind kind, String id, String shipment, List<TrackingEvent> events) {
        return new ShippingNotification(kind, id, "RoutePushService", shipment, events, null, null, false);
    }

    /** {@code Body.WaybillRoute}：数组，只有一条时也可能是对象。 */
    private static List<JsonNode> pushed(byte[] body) {
        JsonNode root;
        try {
            root = SfClient.JSON.readTree(body);
        } catch (JacksonException e) {
            throw invalid("body");
        }
        JsonNode list = root == null ? null : root.path("Body").path("WaybillRoute");
        if (list == null || !(list.isArray() || list.isObject())) {
            throw invalid("body");
        }
        List<JsonNode> out = new ArrayList<>();
        if (list.isObject()) {
            out.add(list);
        } else {
            list.forEach(out::add);
        }
        return out;
    }

    private static SpiException invalid(String what) {
        return SpiException.invalidRequest(ShippingReasons.WEBHOOK_SIGNATURE_INVALID, "sf push rejected: " + what);
    }
}
