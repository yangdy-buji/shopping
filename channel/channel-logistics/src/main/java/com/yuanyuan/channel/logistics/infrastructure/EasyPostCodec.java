package com.yuanyuan.channel.logistics.infrastructure;

import com.yuanyuan.channel.logistics.api.ChannelLogisticsApi.CreateShipmentResult;
import com.yuanyuan.channel.logistics.api.ChannelLogisticsApi.PostalAddress;
import com.yuanyuan.channel.logistics.api.ChannelLogisticsApi.RateQuote;
import com.yuanyuan.channel.logistics.api.ChannelLogisticsApi.TrackingEvent;
import com.yuanyuan.channel.logistics.api.LogisticsProvider.TrackingNotification;
import com.yuanyuan.channel.logistics.api.NotificationKind;
import com.yuanyuan.channel.logistics.api.StandardTrackStatus;
import com.yuanyuan.channel.logistics.api.VoidStatus;
import com.yuanyuan.common.Money;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import tools.jackson.databind.JsonNode;

/**
 * EasyPost v2 JSON 与标准模型互转（纯函数，便于单测；字段以 deploy/docker/easypost-mock/server.mjs 与官方文档一致的子集为准）。
 *
 * <ul>
 *   <li>服务编码：平台标准码（USPS_GROUND_ADVANTAGE …）↔ EasyPost carrier + service（USPS / GroundAdvantage …），未登记的组合按 CARRIER_SERVICE 大写
 *   <li>轨迹状态：pre_transit → PRE_TRANSIT；in_transit → IN_TRANSIT（“首次即揽收”由履约按包裹是否已有揽收判断，渠道无状态）；
 *       out_for_delivery / available_for_pickup → OUT_FOR_DELIVERY；delivered；return_to_sender；failure / error / cancelled → EXCEPTION；
 *       unknown 不产生标准轨迹点（保持原状态）
 *   <li>签收证明：delivered 且 tracker.signed_by 非空时 signatureObtained = true（不输出签收人姓名）；EasyPost tracker 无投递照片字段，恒为 false
 * </ul>
 */
final class EasyPostCodec {

    /** 标准服务码 → {EasyPost carrier, service}。 */
    static final Map<String, String[]> SERVICES = Map.of(
            "USPS_GROUND_ADVANTAGE", new String[] {"USPS", "GroundAdvantage"},
            "USPS_PRIORITY", new String[] {"USPS", "Priority"},
            "USPS_EXPRESS", new String[] {"USPS", "Express"},
            "UPS_GROUND", new String[] {"UPS", "Ground"},
            "UPS_2ND_DAY_AIR", new String[] {"UPS", "2ndDayAir"},
            "FEDEX_GROUND", new String[] {"FedEx", "FEDEX_GROUND"});

    /** 平台危险品等级 → EasyPost options.hazmat。 */
    static final Map<String, String> HAZMAT = Map.of(
            "LIMITED_QUANTITY", "LIMITED_QUANTITY",
            "LITHIUM_ION_CONTAINED", "SECONDARY_CONTAINED",
            "LITHIUM_ION_PACKED_WITH", "SECONDARY_PACKED",
            "LITHIUM_ION_STANDALONE", "SECONDARY",
            "LITHIUM_METAL_CONTAINED", "PRIMARY_CONTAINED");

    private EasyPostCodec() {}

    static String standardService(String carrier, String service) {
        for (Map.Entry<String, String[]> e : SERVICES.entrySet()) {
            if (e.getValue()[0].equalsIgnoreCase(carrier) && e.getValue()[1].equalsIgnoreCase(service)) {
                return e.getKey();
            }
        }
        return (nz(carrier) + "_" + nz(service)).toUpperCase(Locale.ROOT);
    }

    static Map<String, Object> address(PostalAddress a) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", a.name());
        m.put("company", a.company());
        m.put("street1", a.street1());
        m.put("street2", a.street2());
        m.put("city", a.city());
        m.put("state", a.state());
        m.put("zip", a.zip());
        m.put("country", a.country() == null ? "US" : a.country());
        m.put("phone", a.phone());
        m.put("email", a.email());
        if (a.residential() != null) {
            m.put("residential", a.residential());
        }
        return m;
    }

    static StandardTrackStatus trackStatus(String easyPostStatus) {
        return switch (nz(easyPostStatus)) {
            case "pre_transit" -> StandardTrackStatus.PRE_TRANSIT;
            case "in_transit" -> StandardTrackStatus.IN_TRANSIT;
            case "out_for_delivery", "available_for_pickup" -> StandardTrackStatus.OUT_FOR_DELIVERY;
            case "delivered" -> StandardTrackStatus.DELIVERED;
            case "return_to_sender" -> StandardTrackStatus.RETURN_TO_SENDER;
            case "failure", "error", "cancelled" -> StandardTrackStatus.EXCEPTION;
            default -> null;
        };
    }

    /** 报价：rateId 编码为 "shp_…|rate_…"，购买时据此定位 Shipment（EasyPost 的 rate 只能在所属 Shipment 上购买）。 */
    static List<RateQuote> rates(JsonNode shipment, List<String> candidates, Function<String, String> carrierCode) {
        List<RateQuote> out = new ArrayList<>();
        String shipmentId = text(shipment, "id");
        for (JsonNode r : shipment.path("rates")) {
            String level = standardService(text(r, "carrier"), text(r, "service"));
            if (candidates != null && !candidates.isEmpty() && !candidates.contains(level)) {
                continue;
            }
            JsonNode days = r.path("delivery_days");
            out.add(new RateQuote(
                    shipmentId + "|" + text(r, "id"),
                    carrierCode.apply(text(r, "carrier")),
                    level,
                    Money.of(new BigDecimal(text(r, "rate")).setScale(2, RoundingMode.HALF_UP), Money.USD),
                    days.isNumber() ? days.asInt() : null));
        }
        out.sort(Comparator.comparing(q -> q.rate().amount()));
        return out;
    }

    /** 已购买的 Shipment；未购买（postage_label 为空）返回 null。 */
    static CreateShipmentResult purchased(JsonNode s, Function<String, String> carrierCode) {
        JsonNode label = s.path("postage_label");
        if (label.isMissingNode() || label.isNull() || text(s, "tracking_code") == null) {
            return null;
        }
        JsonNode rate = s.path("selected_rate");
        String qr = null;
        for (JsonNode f : s.path("forms")) {
            if ("label_qr_code".equals(text(f, "form_type"))) {
                qr = text(f, "form_url");
            }
        }
        String fileType = nz(text(label, "label_file_type"));
        String format = fileType.contains("zpl") ? "ZPL" : "PDF";
        return new CreateShipmentResult(
                text(s, "id"),
                carrierCode.apply(text(rate, "carrier")),
                standardService(text(rate, "carrier"), text(rate, "service")),
                text(s, "tracking_code"),
                text(label, "label_url"),
                format,
                qr,
                Money.of(new BigDecimal(text(rate, "rate")).setScale(2, RoundingMode.HALF_UP), Money.USD));
    }

    static VoidStatus voidStatus(String refundStatus) {
        return switch (nz(refundStatus)) {
            case "refunded" -> VoidStatus.REFUNDED;
            case "rejected", "not_applicable" -> VoidStatus.REJECTED;
            case "submitted" -> VoidStatus.SUBMITTED;
            default -> VoidStatus.NONE;
        };
    }

    /** tracker → 标准轨迹点（按时间升序；unknown 状态跳过）。 */
    static List<TrackingEvent> trackingEvents(JsonNode tracker, Function<String, String> carrierCode) {
        String code = text(tracker, "tracking_code");
        String carrier = carrierCode.apply(text(tracker, "carrier"));
        boolean signed = text(tracker, "signed_by") != null;
        List<TrackingEvent> out = new ArrayList<>();
        for (JsonNode d : tracker.path("tracking_details")) {
            StandardTrackStatus std = trackStatus(text(d, "status"));
            Instant at = instant(text(d, "datetime"));
            if (std == null || at == null) {
                continue;
            }
            String detail = text(d, "status_detail");
            String raw = detail == null ? text(d, "status") : text(d, "status") + "/" + detail;
            JsonNode loc = d.path("tracking_location");
            String city = text(loc, "city");
            String state = text(loc, "state");
            String location =
                    city == null && state == null ? null : (nz(city) + (state == null ? "" : ", " + state)).trim();
            String message = text(d, "message");
            out.add(new TrackingEvent(
                    carrier,
                    code,
                    at,
                    std,
                    raw.length() > 64 ? raw.substring(0, 64) : raw,
                    message == null || message.length() <= 512 ? message : message.substring(0, 512),
                    location,
                    text(loc, "zip"),
                    std == StandardTrackStatus.DELIVERED && signed,
                    false));
        }
        out.sort(Comparator.comparing(TrackingEvent::eventTime));
        return out;
    }

    /** webhook Event → 标准通知。 */
    static TrackingNotification notification(JsonNode event, Function<String, String> carrierCode) {
        String type = nz(text(event, "description"));
        String id = text(event, "id");
        boolean test = "test".equals(text(event, "mode"));
        JsonNode result = event.path("result");
        return switch (type) {
            case "tracker.created", "tracker.updated" ->
                new TrackingNotification(
                        NotificationKind.TRACKING,
                        id,
                        type,
                        text(result, "shipment_id"),
                        trackingEvents(result, carrierCode),
                        null,
                        null,
                        test);
            case "refund.successful" ->
                new TrackingNotification(
                        NotificationKind.VOID_RESULT,
                        id,
                        type,
                        text(result, "shipment_id"),
                        List.of(),
                        null,
                        voidStatus(text(result, "status")) == VoidStatus.NONE
                                ? VoidStatus.REFUNDED
                                : voidStatus(text(result, "status")),
                        test);
            case "shipment.invoice.updated" -> {
                String amount = text(result, "amount");
                yield new TrackingNotification(
                        NotificationKind.COST_ADJUSTMENT,
                        id,
                        type,
                        text(result, "shipment_id"),
                        List.of(),
                        amount == null
                                ? null
                                : Money.of(new BigDecimal(amount).setScale(2, RoundingMode.HALF_UP), Money.USD),
                        null,
                        test);
            }
            default -> new TrackingNotification(NotificationKind.IGNORED, id, type, null, List.of(), null, null, test);
        };
    }

    static String trackingCode(JsonNode event) {
        return text(event.path("result"), "tracking_code");
    }

    static String carrier(JsonNode event) {
        return text(event.path("result"), "carrier");
    }

    static Instant instant(String iso) {
        if (iso == null) {
            return null;
        }
        try {
            return Instant.parse(iso);
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    static String text(JsonNode n, String field) {
        JsonNode v = n.path(field);
        return v.isNull() || v.isMissingNode() ? null : v.asString();
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }
}
