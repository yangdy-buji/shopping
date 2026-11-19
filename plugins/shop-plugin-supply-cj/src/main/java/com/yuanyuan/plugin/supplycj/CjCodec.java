package com.yuanyuan.plugin.supplycj;

import com.yuanyuan.common.Money;
import com.yuanyuan.spi.SpiException;
import com.yuanyuan.spi.supply.SupplyReasons;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * CJ 报文的 JSON 读写与取值（金额、时间、文本）。金额一律 USD：响应里带了别的币种（{@code currency} / {@code currencyCode}）时抛请求非法
 * （{@code MODEL_INVALID}），不让 {@code Money} 抛 IllegalArgumentException（运行时会把它当成结果未知，platform-spi #205）。
 */
final class CjCodec {

    static final JsonMapper JSON = JsonMapper.builder().build();

    /**
     * 供应商订单 id 变了时，{@code OrderStatusChanged.ref.attributes} 里放旧 id 的键（S5-1，platform-spi #362）。平台
     * {@code SupplierEventHandler.PREVIOUS_SUPPLIER_ORDER_ID} 写同一个名字（平台不能引用包的类，两边各写一份）。
     */
    static final String PREVIOUS_SUPPLIER_ORDER_ID = "previousSupplierOrderId";

    /** 目录变体属性：尺寸（毫米，长x宽x高）与 HS 编码；平台 {@code SourceCatalogService.VARIANT_DIMS_MM / VARIANT_HS_CODE} 同名。 */
    static final String DIMS_MM = "dimsMm";

    static final String HS_CODE = "hsCode";

    private static final DateTimeFormatter PLAIN = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private CjCodec() {}

    static JsonNode parse(String body) {
        return JSON.readTree(body);
    }

    static ObjectNode object() {
        return JSON.createObjectNode();
    }

    static String write(JsonNode n) {
        return JSON.writeValueAsString(n);
    }

    /** 文本字段（数字也转成文本）；缺失、null、空串为 null。 */
    static String text(JsonNode n, String field) {
        JsonNode v = n == null ? null : n.get(field);
        if (v == null || v.isNull() || v.isMissingNode()) {
            return null;
        }
        String s = v.isValueNode() ? v.asString() : v.toString();
        return s == null || s.isBlank() ? null : s;
    }

    static String text(JsonNode n, String field, String fallback) {
        String s = text(n, field);
        return s == null ? fallback : s;
    }

    static BigDecimal decimal(JsonNode n, String field) {
        String s = text(n, field);
        if (s == null) {
            return null;
        }
        try {
            return new BigDecimal(s.trim());
        } catch (NumberFormatException e) {
            throw SpiException.invalidRequest(SupplyReasons.MODEL_INVALID, "cj field " + field + " is not a number");
        }
    }

    static long longValue(JsonNode n, String field, long fallback) {
        BigDecimal d = decimal(n, field);
        return d == null ? fallback : d.longValue();
    }

    /** 金额（USD）；字段缺失为 null。容器上声明了非 USD 币种时抛请求非法。 */
    static Money usd(JsonNode container, String field) {
        BigDecimal d = decimal(container, field);
        if (d == null) {
            return null;
        }
        requireUsd(container);
        return Money.of(d, Money.USD);
    }

    static Money usdOrZero(JsonNode container, String field) {
        Money m = usd(container, field);
        return m == null ? Money.zero() : m;
    }

    static void requireUsd(JsonNode container) {
        String cur = text(container, "currency");
        if (cur == null) {
            cur = text(container, "currencyCode");
        }
        if (cur != null && !"USD".equalsIgnoreCase(cur.trim())) {
            throw SpiException.invalidRequest(
                    SupplyReasons.MODEL_INVALID, "cj amount in " + cur + ", only USD is supported");
        }
    }

    /** CJ 的时间：ISO 带偏移（2027-04-22T22:33:41+08:00）、{@code yyyy-MM-dd HH:mm:ss}（按 UTC+8，CJ 后台时区）或毫秒数。 */
    static Instant instant(String s) {
        if (s == null || s.isBlank()) {
            return null;
        }
        String t = s.trim();
        if (t.chars().allMatch(Character::isDigit)) {
            return Instant.ofEpochMilli(Long.parseLong(t));
        }
        try {
            return OffsetDateTime.parse(t).toInstant();
        } catch (DateTimeParseException e) {
            try {
                return Instant.parse(t);
            } catch (DateTimeParseException e2) {
                try {
                    return LocalDateTime.parse(t, PLAIN).toInstant(ZoneOffset.ofHours(8));
                } catch (DateTimeParseException e3) {
                    return null;
                }
            }
        }
    }

    /** 数组或单个对象都按列表读。 */
    static List<JsonNode> list(JsonNode n) {
        List<JsonNode> out = new ArrayList<>();
        if (n == null || n.isNull() || n.isMissingNode()) {
            return out;
        }
        if (n.isArray()) {
            n.forEach(out::add);
        } else {
            out.add(n);
        }
        return out;
    }

    /** 国家代码的英文名（CJ 的 shippingCountry 必填）。 */
    static String countryName(String code) {
        String name = Locale.of("", code).getDisplayCountry(Locale.ENGLISH);
        return name == null || name.isBlank() ? code : name;
    }

    static String upper(String s) {
        return s == null ? null : s.trim().toUpperCase(Locale.ROOT);
    }
}
