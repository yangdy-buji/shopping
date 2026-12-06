package com.yuanyuan.plugin.logisticseasypost;

import com.yuanyuan.common.Money;
import com.yuanyuan.spi.Address;
import com.yuanyuan.spi.logistics.AddressCheck;
import com.yuanyuan.spi.logistics.AddressVerification;
import com.yuanyuan.spi.logistics.NotificationKind;
import com.yuanyuan.spi.logistics.PurchasedLabel;
import com.yuanyuan.spi.logistics.RateQuote;
import com.yuanyuan.spi.logistics.ShippingNotification;
import com.yuanyuan.spi.logistics.ShippingParty;
import com.yuanyuan.spi.logistics.TrackStatus;
import com.yuanyuan.spi.logistics.TrackingEvent;
import com.yuanyuan.spi.logistics.VoidStatus;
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
 * EasyPost v2 JSON 与契约标准模型互转（纯函数，便于单测；字段以 deploy/docker/easypost-mock/server.mjs 与官方文档一致的子集为准）。
 * 从平台迁移前的 channel-logistics {@code EasyPostCodec} 搬来（平台 SPI 计划 M3），映射逐项不变：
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

    /**
     * 平台危险品等级 → EasyPost options.hazmat（USPS 2023-07-09 起的新取值）。旧取值 PRIMARY_* / SECONDARY_* / LITHIUM / ORMD
     * 只给 FedEx、DHL eCommerce，USPS 报 “invalid hazmat value requested” 且不出报价（2026-12-06 用测试 key 实测，platform-spi #936）。
     * 装在设备内的锂电池按“带标记的设备”申报（CLASS_9_NEW_LITHIUM_DEVICE；小电芯可免标记，平台没有电芯数与瓦时字段，按保守口径，请用户确认）；
     * 单独电池只有 GroundAdvantage。UPS 启用后它的取值另有一套，到时再核实。
     */
    static final Map<String, String> HAZMAT = Map.of(
            "LIMITED_QUANTITY", "LIMITED_QUANTITY",
            "LITHIUM_ION_CONTAINED", "CLASS_9_NEW_LITHIUM_DEVICE",
            "LITHIUM_ION_PACKED_WITH", "CLASS_9_NEW_LITHIUM_DEVICE",
            "LITHIUM_ION_STANDALONE", "CLASS_9_NEW_LITHIUM_INDIVIDUAL",
            "LITHIUM_METAL_CONTAINED", "CLASS_9_NEW_LITHIUM_DEVICE");

    /** 退货面单上的锂电池（买家寄回的已用设备）按 USPS 的退货取值申报。 */
    static final String HAZMAT_LITHIUM_RETURN = "CLASS_9_USED_LITHIUM";

    /** 平台危险品等级 + 方向 → options.hazmat；未知等级按 LIMITED_QUANTITY（同迁移前）。 */
    static String hazmat(String hazmatClass, boolean isReturn) {
        if (isReturn && hazmatClass.startsWith("LITHIUM_")) {
            return HAZMAT_LITHIUM_RETURN;
        }
        return HAZMAT.getOrDefault(hazmatClass, "LIMITED_QUANTITY");
    }

    private EasyPostCodec() {}

    static String standardService(String carrier, String service) {
        for (Map.Entry<String, String[]> e : SERVICES.entrySet()) {
            if (e.getValue()[0].equalsIgnoreCase(carrier) && e.getValue()[1].equalsIgnoreCase(service)) {
                return e.getKey();
            }
        }
        return (nz(carrier) + "_" + nz(service)).toUpperCase(Locale.ROOT);
    }

    static Map<String, Object> address(ShippingParty p) {
        Address a = p.address() == null ? new Address(null, null, null, null, null, null) : p.address();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", p.name());
        m.put("company", p.company());
        m.put("street1", a.line1());
        m.put("street2", a.line2());
        m.put("city", a.city());
        m.put("state", a.state());
        m.put("zip", a.postalCode());
        m.put("country", a.country() == null ? "US" : a.country());
        m.put("phone", p.phone());
        m.put("email", p.email());
        if (p.residential() != null) {
            m.put("residential", p.residential());
        }
        return m;
    }

    static TrackStatus trackStatus(String easyPostStatus) {
        return switch (nz(easyPostStatus)) {
            case "pre_transit" -> TrackStatus.PRE_TRANSIT;
            case "in_transit" -> TrackStatus.IN_TRANSIT;
            case "out_for_delivery", "available_for_pickup" -> TrackStatus.OUT_FOR_DELIVERY;
            case "delivered" -> TrackStatus.DELIVERED;
            case "return_to_sender" -> TrackStatus.RETURN_TO_SENDER;
            case "failure", "error", "cancelled" -> TrackStatus.EXCEPTION;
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
    static PurchasedLabel purchased(JsonNode s, Function<String, String> carrierCode) {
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
        return new PurchasedLabel(
                text(s, "id"),
                carrierCode.apply(text(rate, "carrier")),
                standardService(text(rate, "carrier"), text(rate, "service")),
                text(s, "tracking_code"),
                text(label, "label_url"),
                format,
                qr,
                Money.of(labelCost(s, rate).setScale(2, RoundingMode.HALF_UP), Money.USD));
    }

    /**
     * 面单成本 = 所选运费 + 保价费（fees 里的 InsuranceFee，按保价额约 1% 另收，不在 selected_rate 里；platform-spi #937）。
     * 没有 fees（模拟服务、旧响应）时只取运费，同迁移前。
     */
    static BigDecimal labelCost(JsonNode shipment, JsonNode rate) {
        BigDecimal cost = new BigDecimal(text(rate, "rate"));
        for (JsonNode f : shipment.path("fees")) {
            String amount = text(f, "amount");
            if ("InsuranceFee".equals(text(f, "type"))
                    && amount != null
                    && !f.path("refunded").asBoolean(false)) {
                cost = cost.add(new BigDecimal(amount));
            }
        }
        return cost;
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
            TrackStatus std = trackStatus(text(d, "status"));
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
                    std == TrackStatus.DELIVERED && signed,
                    false));
        }
        out.sort(Comparator.comparing(TrackingEvent::eventTime));
        return out;
    }

    /** webhook Event → 标准通知。 */
    static ShippingNotification notification(JsonNode event, Function<String, String> carrierCode) {
        String type = nz(text(event, "description"));
        String id = text(event, "id");
        boolean test = "test".equals(text(event, "mode"));
        JsonNode result = event.path("result");
        return switch (type) {
            case "tracker.created", "tracker.updated" ->
                new ShippingNotification(
                        NotificationKind.TRACKING,
                        id,
                        type,
                        text(result, "shipment_id"),
                        trackingEvents(result, carrierCode),
                        null,
                        null,
                        test);
            case "refund.successful" ->
                new ShippingNotification(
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
                yield new ShippingNotification(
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
            default -> new ShippingNotification(NotificationKind.IGNORED, id, type, null, List.of(), null, null, test);
        };
    }

    /** 地址校验请求体的 address 部分（字段顺序同迁移前）。 */
    static Map<String, Object> verifyAddress(AddressCheck check) {
        Address a = check.address() == null ? new Address(null, null, null, null, null, null) : check.address();
        Map<String, Object> address = new LinkedHashMap<>();
        address.put("street1", a.line1());
        address.put("street2", a.line2());
        address.put("city", a.city());
        address.put("state", a.state());
        address.put("zip", a.postalCode());
        address.put("country", a.country() == null ? "US" : a.country());
        address.put("name", check.name());
        address.put("phone", check.phone());
        return address;
    }

    /** POST /v2/addresses 的响应 → 校验结果（PO Box、军邮按标准化后的地址判断，不可投递时按原地址）。 */
    static AddressVerification verification(AddressCheck original, JsonNode body) {
        Address in = original.address() == null ? new Address(null, null, null, null, null, null) : original.address();
        JsonNode delivery = body.path("verifications").path("delivery");
        boolean deliverable = delivery.path("success").asBoolean(false);
        List<String> messages = new ArrayList<>();
        for (JsonNode err : delivery.path("errors")) {
            String m = err.path("message").asString("");
            if (!m.isBlank()) {
                messages.add(m);
            }
        }
        Address suggested = deliverable
                ? new Address(
                        text(body, "street1"),
                        emptyToNull(text(body, "street2")),
                        text(body, "city"),
                        text(body, "state"),
                        text(body, "zip"),
                        text(body, "country"))
                : null;
        JsonNode res = body.path("residential");
        Boolean residential = res.isBoolean() ? res.asBoolean() : null;
        Address basis = suggested != null ? suggested : in;
        return new AddressVerification(
                deliverable,
                suggested,
                AddressClassifier.isPoBox(basis.line1(), basis.line2()),
                AddressClassifier.isMilitary(basis.city(), basis.state()),
                residential,
                messages);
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

    private static String emptyToNull(String s) {
        return s == null || s.isBlank() ? null : s;
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }
}
