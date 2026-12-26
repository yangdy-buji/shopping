package com.yuanyuan.plugin.logisticssf;

import com.yuanyuan.spi.logistics.DeliveryTimeRequest;
import com.yuanyuan.spi.logistics.TrackStatus;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** 顺丰开放平台报文的纯函数部分：签名、表单、时间、重量与地名。 */
final class SfCodec {

    /** 顺丰接口里的时间都是北京时间。 */
    static final ZoneId BEIJING = ZoneId.of("Asia/Shanghai");

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final Pattern TIME_TEXT =
            Pattern.compile("(\\d{4})-(\\d{1,2})-(\\d{1,2})\\s+(\\d{1,2}):\\s*(\\d{1,2})(?::\\s*(\\d{1,2}))?");
    private static final Set<String> MUNICIPALITIES = Set.of("北京市", "上海市", "天津市", "重庆市");
    /** 1 盎司 = 0.028349523125 千克（精确值）。接入包不能用平台的 Units。 */
    private static final BigDecimal KG_PER_OUNCE = new BigDecimal("0.028349523125");

    private static final BigDecimal MIN_KG = new BigDecimal("0.01");

    /** 操作码 → 标准状态（官方操作码页，只在应答没有一级状态码时用）；没列的按在途。 */
    private static final Map<String, TrackStatus> OP_CODES = opCodes();

    private SfCodec() {}

    /**
     * 数字签名：对 {@code msgData + timestamp + checkWord} 取 MD5 再 Base64。{@code standard}（标准 MD5）先对拼接串做一次 URL 编码，
     * 否则为简易 MD5（不编码）。用哪种由顺丰控制台里应用的签名方式决定。
     */
    static String sign(String msgData, String timestamp, String checkWord, boolean standard) {
        String text = msgData + timestamp + checkWord;
        if (standard) {
            text = URLEncoder.encode(text, StandardCharsets.UTF_8);
        }
        try {
            return Base64.getEncoder()
                    .encodeToString(MessageDigest.getInstance("MD5").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("MD5 unavailable", e);
        }
    }

    static String form(Map<String, String> fields) {
        return fields.entrySet().stream()
                .map(e -> e.getKey() + "=" + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8))
                .collect(Collectors.joining("&"));
    }

    static String time(Instant t) {
        return TIME.format(t.atZone(BEIJING));
    }

    /** {@code deliverTime}（两个时间用逗号隔开，也可能只有一个）里能识别的时间，按先后排序；识别不出返回空列表。 */
    static List<Instant> times(String text) {
        List<Instant> out = new ArrayList<>();
        Matcher m = TIME_TEXT.matcher(text == null ? "" : text);
        while (m.find()) {
            try {
                out.add(LocalDateTime.of(
                                Integer.parseInt(m.group(1)),
                                Integer.parseInt(m.group(2)),
                                Integer.parseInt(m.group(3)),
                                Integer.parseInt(m.group(4)),
                                Integer.parseInt(m.group(5)),
                                m.group(6) == null ? 0 : Integer.parseInt(m.group(6)))
                        .atZone(BEIJING)
                        .toInstant());
            } catch (DateTimeException e) {
                return List.of();
            }
        }
        out.sort(null);
        return out;
    }

    /** 盎司 → 千克，两位小数、至少 0.01（顺丰要求大于 0）；空或不大于 0 返回空。 */
    static BigDecimal kg(BigDecimal ounces) {
        if (ounces == null || ounces.signum() <= 0) {
            return null;
        }
        return ounces.multiply(KG_PER_OUNCE).setScale(2, RoundingMode.HALF_UP).max(MIN_KG);
    }

    /** 千克 → 盎司，两位小数。 */
    static BigDecimal ounces(BigDecimal kg) {
        return kg == null || kg.signum() <= 0 ? null : kg.divide(KG_PER_OUNCE, 2, RoundingMode.HALF_UP);
    }

    /** 直辖市的省名不带“市”（接口要求传“北京”“上海”），其余原样。 */
    static String province(DeliveryTimeRequest.Place p) {
        return MUNICIPALITIES.contains(p.province())
                ? p.province().substring(0, p.province().length() - 1)
                : p.province();
    }

    /** 进日志与异常说明的错误码：只留字母、数字、下划线与连字符，最长 20 位（官方示例带前导空格）；顺丰的错误文字会回显顾客编码，一律不带。 */
    static String code(String raw) {
        String c = raw == null ? "" : raw.replaceAll("[^A-Za-z0-9_-]", "");
        return c.length() > 20 ? c.substring(0, 20) : c;
    }

    /**
     * 客户订单号（最长 43 位：与运单号合成的引用要放进平台 64 位的列；同一顾客编码下唯一）：平台幂等键的可读部分加摘要。摘要覆盖收寄件信息：重试时不变，改过地址后换新号，
     * 顺丰对用过的订单号只会返回第一次的结果。
     */
    static String orderId(String idempotencyKey, String contacts) {
        String s = idempotencyKey.replaceAll("[^A-Za-z0-9_-]", "-");
        return (s.length() > 30 ? s.substring(0, 30) : s) + "-" + digest(idempotencyKey + "|" + contacts);
    }

    static String digest(String s) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)))
                    .substring(0, 12);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    /** 一级状态码优先；没有时按操作码。认不出的记在途。 */
    static TrackStatus status(String firstStatusCode, String opCode) {
        return switch (firstStatusCode) {
            case "1" -> TrackStatus.PICKED_UP;
            case "3", "11" -> TrackStatus.OUT_FOR_DELIVERY;
            case "4" -> TrackStatus.DELIVERED;
            case "5", "6" -> TrackStatus.EXCEPTION;
            case "7" -> TrackStatus.PRE_TRANSIT;
            case "8" -> TrackStatus.RETURN_TO_SENDER;
            case "2", "9", "10", "13" -> TrackStatus.IN_TRANSIT;
            default -> OP_CODES.getOrDefault(opCode, TrackStatus.IN_TRANSIT);
        };
    }

    private static Map<String, TrackStatus> opCodes() {
        Map<String, TrackStatus> m = new HashMap<>();
        put(m, TrackStatus.PRE_TRANSIT, "127", "138", "202", "647", "651", "655");
        put(m, TrackStatus.PICKED_UP, "43", "46", "50", "51", "54", "129", "135", "141", "188", "607", "950");
        put(m, TrackStatus.OUT_FOR_DELIVERY, "34", "122", "123", "151", "152", "153", "154", "204", "211", "229");
        put(m, TrackStatus.OUT_FOR_DELIVERY, "411", "412", "630", "634", "933", "5005");
        put(m, TrackStatus.OUT_FOR_DELIVERY, "125", "126", "218", "632", "642", "657", "681", "6421");
        put(m, TrackStatus.DELIVERED, "80", "658", "701", "935", "980", "6422", "8000");
        put(m, TrackStatus.RETURN_TO_SENDER, "631", "659", "707");
        put(m, TrackStatus.EXCEPTION, "128", "131", "207", "660");
        return Map.copyOf(m);
    }

    private static void put(Map<String, TrackStatus> m, TrackStatus s, String... codes) {
        for (String c : codes) {
            m.put(c, s);
        }
    }
}
