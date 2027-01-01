package com.yuanyuan.plugin.instantkdniao;

import com.yuanyuan.pluginkit.PluginDigests;
import com.yuanyuan.spi.instant.CancelInstantOrderRequest;
import com.yuanyuan.spi.instant.InstantCouriers;
import com.yuanyuan.spi.instant.InstantReasons;
import com.yuanyuan.spi.instant.InstantStatus;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 快递鸟即时配送的报文工具（即时配送接口文档 V20260409）：签名 {@code dataSign = Base64(小写十六进制 MD5(requestData 原文 + ApiKey))}，请求时再 URL 编码；
 * 推送的 dataSign 按表单解码后的 requestData 原文验。字段名是小驼峰（电子面单接口是大驼峰），没有 DataType。时间一律北京时间。
 */
final class KdniaoInstantCodec {

    private static final ZoneId BEIJING = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    /** 报文里不允许的字符（与快递鸟电子面单相同）。 */
    private static final Pattern FORBIDDEN = Pattern.compile("['\"#&+<>%/\\\\]");

    /** 平台运力标准码 → 快递鸟 intraCode。 */
    private static final Map<String, String> COURIERS = Map.of(
            InstantCouriers.SF_INTRA_CITY, "SFTC",
            InstantCouriers.SHANSONG, "SS",
            InstantCouriers.DADA, "DD",
            InstantCouriers.UU, "UU",
            InstantCouriers.FENGNIAO, "FN");

    private KdniaoInstantCodec() {}

    static String sign(String requestData, String apiKey) {
        String hex = HexFormat.of().formatHex(digest("MD5", requestData + apiKey));
        return Base64.getEncoder().encodeToString(hex.getBytes(StandardCharsets.UTF_8));
    }

    /** 常量时间比较。 */
    static boolean verify(String requestData, String apiKey, String dataSign) {
        if (requestData == null || apiKey == null || apiKey.isBlank() || dataSign == null) {
            return false;
        }
        return PluginDigests.constantTimeEquals(sign(requestData, apiKey), dataSign);
    }

    static String form(String customerCode, String interfaceType, String requestData, String apiKey) {
        return "requestData=" + encode(requestData) + "&customerCode=" + encode(customerCode) + "&interfaceType="
                + encode(interfaceType) + "&dataSign=" + encode(sign(requestData, apiKey));
    }

    private static String encode(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

    /** @throws IllegalArgumentException 不是合法的 URL 编码 */
    static Map<String, String> parseForm(byte[] body) {
        Map<String, String> out = new LinkedHashMap<>();
        if (body == null) {
            return out;
        }
        for (String pair : new String(body, StandardCharsets.UTF_8).split("&")) {
            int i = pair.indexOf('=');
            if (i > 0) {
                out.put(
                        URLDecoder.decode(pair.substring(0, i), StandardCharsets.UTF_8),
                        URLDecoder.decode(pair.substring(i + 1), StandardCharsets.UTF_8));
            }
        }
        return out;
    }

    /** 去掉不允许的字符并截到 {@code max} 个字符；为空返回空串。 */
    static String clean(String s, int max) {
        if (s == null) {
            return "";
        }
        String v = FORBIDDEN.matcher(s).replaceAll(" ").strip();
        return v.codePointCount(0, v.length()) <= max
                ? v
                : v.substring(0, v.offsetByCodePoints(0, max)).strip();
    }

    static String time(Instant at) {
        return TIME.format(at.atZone(BEIJING));
    }

    /** 推送的去重键用：收件箱的事件 id 最长 64 位。 */
    static String shortDigest(String s) {
        return HexFormat.of().formatHex(digest("SHA-256", s)).substring(0, 32);
    }

    private static byte[] digest(String algorithm, String s) {
        try {
            return MessageDigest.getInstance(algorithm).digest(s.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static String toIntraCode(String courier) {
        return COURIERS.getOrDefault(courier, courier);
    }

    static String toCourier(String intraCode) {
        if (intraCode == null || intraCode.isBlank()) {
            return null;
        }
        return COURIERS.entrySet().stream()
                .filter(e -> e.getValue().equals(intraCode))
                .map(Map.Entry::getKey)
                .findFirst()
                .orElse(intraCode);
    }

    /** 订单状态码 → 标准状态；206（费用推送）、701（门店审核）等与配送状态无关的为空。 */
    static InstantStatus status(String code) {
        return switch (code == null ? "" : code) {
            case "100" -> InstantStatus.PENDING;
            case "201" -> InstantStatus.ACCEPTED;
            case "202" -> InstantStatus.ARRIVED;
            case "300" -> InstantStatus.DELIVERING;
            case "401" -> InstantStatus.DELIVERED;
            case "402" -> InstantStatus.RETURNED;
            case "500" -> InstantStatus.CANCELLED;
            case "600" -> InstantStatus.FAILED;
            default -> null;
        };
    }

    /** 业务错误码 → 标准原因码。 */
    static String reason(String resultCode) {
        return switch (resultCode == null ? "" : resultCode) {
            case "2002" -> InstantReasons.INSUFFICIENT_BALANCE;
            case "2001", "2003", "2006" -> InstantReasons.NOT_ENABLED;
            case "2054" -> InstantReasons.STORE_NOT_APPROVED;
            case "2012" -> InstantReasons.OUT_OF_RANGE;
            case "2008" -> InstantReasons.OVERWEIGHT;
            case "2007", "2013", "2015", "2021" -> InstantReasons.NO_COURIER;
            case "2018" -> InstantReasons.NOT_FOUND;
            default -> InstantReasons.OTHER;
        };
    }

    /** 取消推送里的 cancelCode：70 无人接单、90 暂无运力。 */
    static String cancelReason(String cancelCode) {
        return "70".equals(cancelCode) || "90".equals(cancelCode) ? InstantReasons.NO_COURIER : InstantReasons.OTHER;
    }

    static int cancelType(CancelInstantOrderRequest.By by) {
        return switch (by) {
            case BUYER -> 1;
            case PLATFORM -> 2;
            case MERCHANT -> 3;
        };
    }

    static int cancelCode(CancelInstantOrderRequest.Reason reason) {
        return switch (reason) {
            case CHANGED_MIND -> 10;
            case WRONG_INFO -> 20;
            case RIDER_REQUEST -> 30;
            case OUT_OF_STOCK -> 40;
            case TOO_SLOW -> 60;
            case NO_RIDER -> 70;
            case OTHER -> 80;
        };
    }
}
