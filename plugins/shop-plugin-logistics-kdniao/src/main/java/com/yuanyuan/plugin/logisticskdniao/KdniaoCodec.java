package com.yuanyuan.plugin.logisticskdniao;

import com.yuanyuan.spi.logistics.TrackStatus;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 快递鸟报文工具（技术文档 v6.0 §2.2）：签名 {@code DataSign = Base64(小写十六进制 MD5(RequestData 原文 + ApiKey))}（UTF-8），
 * 请求时再 URL 编码；推送（RequestType 101 / 102）的 DataSign 不 URL 编码、按表单解码后的 RequestData 验。时间一律北京时间。
 */
final class KdniaoCodec {

    static final ZoneId BEIJING = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter DASHED = DateTimeFormatter.ofPattern("yyyy-M-d H:m[:s]");
    private static final DateTimeFormatter SLASHED = DateTimeFormatter.ofPattern("yyyy/M/d H:m[:s]");
    static final DateTimeFormatter ACK_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    /** 请求报文里不允许的字符（电子面单接口规则 1）。 */
    private static final Pattern FORBIDDEN = Pattern.compile("['\"#&+<>%\\\\]");

    private KdniaoCodec() {}

    static String sign(String requestData, String apiKey) {
        try {
            byte[] md5 =
                    MessageDigest.getInstance("MD5").digest((requestData + apiKey).getBytes(StandardCharsets.UTF_8));
            String hex = HexFormat.of().formatHex(md5);
            return Base64.getEncoder().encodeToString(hex.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** 常量时间比较。 */
    static boolean verify(String requestData, String apiKey, String dataSign) {
        if (requestData == null || apiKey == null || apiKey.isBlank() || dataSign == null) {
            return false;
        }
        return MessageDigest.isEqual(
                sign(requestData, apiKey).getBytes(StandardCharsets.UTF_8), dataSign.getBytes(StandardCharsets.UTF_8));
    }

    /** 表单请求体：RequestData、EBusinessID、RequestType、DataSign、DataType=2。 */
    static String form(String eBusinessId, String requestType, String requestData, String apiKey) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("RequestData", requestData);
        m.put("EBusinessID", eBusinessId);
        m.put("RequestType", requestType);
        m.put("DataSign", sign(requestData, apiKey));
        m.put("DataType", "2");
        StringBuilder sb = new StringBuilder();
        m.forEach((k, v) -> {
            if (!sb.isEmpty()) {
                sb.append('&');
            }
            sb.append(k).append('=').append(URLEncoder.encode(v, StandardCharsets.UTF_8));
        });
        return sb.toString();
    }

    static Map<String, String> parseForm(byte[] body) {
        Map<String, String> out = new LinkedHashMap<>();
        if (body == null) {
            return out;
        }
        for (String pair : new String(body, StandardCharsets.UTF_8).split("&")) {
            if (pair.isEmpty()) {
                continue;
            }
            int i = pair.indexOf('=');
            String k = i < 0 ? pair : pair.substring(0, i);
            String v = i < 0 ? "" : pair.substring(i + 1);
            out.put(URLDecoder.decode(k, StandardCharsets.UTF_8), URLDecoder.decode(v, StandardCharsets.UTF_8));
        }
        return out;
    }

    /** 去掉快递鸟不允许的字符（姓名、地址、备注里偶有）；为空返回空串。 */
    static String clean(String s) {
        return s == null ? "" : FORBIDDEN.matcher(s).replaceAll(" ").strip();
    }

    /**
     * 平台幂等键（{@code 发货单号#序号}）→ 快递鸟订单编号（最长 30，不含 # 等字符）：替换不允许的字符；超长时取前 18 位加 12 位摘要，同一个键总是得到同一个编号
     * （重复下单返回第一次的结果，购买因此幂等）。
     */
    static String orderCode(String idempotencyKey) {
        String s = idempotencyKey.replaceAll("[^A-Za-z0-9_-]", "-");
        if (s.length() <= 30) {
            return s;
        }
        try {
            byte[] h = MessageDigest.getInstance("SHA-256").digest(idempotencyKey.getBytes(StandardCharsets.UTF_8));
            return s.substring(0, 18) + HexFormat.of().formatHex(h).substring(0, 12);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** 轨迹时间（北京时间，{@code 2021-01-01 09:00:00} 或 {@code 2014/06/25 08:05:37}）；解析不了为空。 */
    static Instant time(String s) {
        if (s == null || s.isBlank()) {
            return null;
        }
        String t = s.strip();
        for (DateTimeFormatter f : new DateTimeFormatter[] {DASHED, SLASHED}) {
            try {
                return LocalDateTime.parse(t, f).atZone(BEIJING).toInstant();
            } catch (DateTimeParseException ignored) {
                // 试下一种
            }
        }
        return null;
    }

    /**
     * 物流状态（普通 State 或增值 StateEx / 轨迹 Action）→ 标准状态：0 / 10 未揽收；1 已揽收；2、201 在途；202 派件中、211 已放入快递柜或驿站为派送中；
     * 3、301、302、304、311 签收；404 拒收（退件）、406 退货签收、407 退货未签收为退回；4 与其余 4xx 为异常。认不出为空。
     */
    static TrackStatus status(String code) {
        if (code == null || code.isBlank()) {
            return null;
        }
        return switch (code.strip()) {
            case "0", "10" -> TrackStatus.PRE_TRANSIT;
            case "1" -> TrackStatus.PICKED_UP;
            case "2", "201", "5", "6" -> TrackStatus.IN_TRANSIT;
            case "202", "211" -> TrackStatus.OUT_FOR_DELIVERY;
            case "3", "301", "302", "304", "311" -> TrackStatus.DELIVERED;
            case "404", "406", "407" -> TrackStatus.RETURN_TO_SENDER;
            default -> code.strip().startsWith("4") ? TrackStatus.EXCEPTION : null;
        };
    }

    /** 回给快递鸟推送的应答（4.2.2：5 秒内、JSON；不符合会在 15 / 30 分钟后重推两次）。 */
    static String ack(String eBusinessId, Instant now, boolean success, String reason) {
        return "{\"EBusinessID\":\"" + jsonEscape(eBusinessId) + "\",\"UpdateTime\":\""
                + ACK_TIME.format(now.atZone(BEIJING)) + "\",\"Success\":" + success + ",\"Reason\":\""
                + jsonEscape(reason) + "\"}";
    }

    private static String jsonEscape(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    /** 盎司 → 千克（3 位小数，最少 0.001）。 */
    static java.math.BigDecimal kg(java.math.BigDecimal oz) {
        if (oz == null || oz.signum() <= 0) {
            return null;
        }
        java.math.BigDecimal kg =
                oz.multiply(new java.math.BigDecimal("0.028349523125")).setScale(3, java.math.RoundingMode.HALF_UP);
        return kg.signum() == 0 ? new java.math.BigDecimal("0.001") : kg;
    }
}
