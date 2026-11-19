package com.yuanyuan.analytics.domain;

import com.yuanyuan.analytics.domain.FunnelEvents.Prop;
import com.yuanyuan.common.pii.PiiMasker;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 发往第三方分析服务前的属性守卫（引流页「交易漏斗分析」隐私：事件里不带姓名、邮箱、电话、详细地址；平台 SPI 计划 K2 步骤 7）。纯函数：
 * 不在白名单的键丢弃；值按白名单类型校验与归一（数字转 {@link BigDecimal}、布尔、id / 州码 / 标识 / 错误码 / 哈希按格式）；字符串值命中邮箱、电话、卡号
 * （{@link PiiMasker#scrub}）或街道地址形态时丢弃该属性并计入 {@link Result#piiDropped()}。事件名不在白名单时整条拒收。
 */
public final class EventPropertyGuard {

    private static final Pattern ID = Pattern.compile("^[A-Za-z0-9_-]{1,40}$");
    private static final Pattern STATE = Pattern.compile("^[A-Z]{2}$");
    private static final Pattern TOKEN = Pattern.compile("^[a-z0-9._-]{1,64}$");
    private static final Pattern CODE = Pattern.compile("^[A-Z0-9_]{1,64}$");
    private static final Pattern HASH = Pattern.compile("^[0-9a-f]{64}$");
    private static final Pattern PHONE_DIGITS = Pattern.compile("^1?\\d{10}$");
    /** 街道地址形态：门牌号 + 词 + 街道类型（"123 Main St"）。 */
    private static final Pattern STREET = Pattern.compile(
            "(?i)\\b\\d{1,6}\\s+[A-Za-z0-9.'-]+(\\s+[A-Za-z0-9.'-]+)*\\s+(st|street|ave|avenue|rd|road|blvd|boulevard|dr|drive|ln|lane|ct|court|way|pl|place|hwy|highway)\\b");

    /**
     * @param accepted 事件名在白名单内
     * @param properties 清洗后的属性（值为 BigDecimal、Boolean 或 String）
     * @param dropped 被丢弃的属性数（含不在白名单的键）
     * @param piiDropped 其中因疑似个人信息被丢弃的数
     */
    public record Result(boolean accepted, Map<String, Object> properties, int dropped, int piiDropped) {}

    private EventPropertyGuard() {}

    public static Result clean(String eventName, Map<String, ?> raw) {
        FunnelEvents.Definition def = FunnelEvents.get(eventName);
        if (def == null) {
            return new Result(false, Map.of(), raw == null ? 0 : raw.size(), 0);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        int dropped = 0;
        int pii = 0;
        if (raw != null) {
            for (Map.Entry<String, ?> e : raw.entrySet()) {
                Prop prop = def.props().get(e.getKey());
                if (prop == null || e.getValue() == null) {
                    dropped++;
                    continue;
                }
                Object v = e.getValue();
                if (v instanceof String s && suspicious(prop, s)) {
                    dropped++;
                    pii++;
                    continue;
                }
                Object c = coerce(prop, v);
                if (c == null) {
                    dropped++;
                } else {
                    out.put(e.getKey(), c);
                }
            }
        }
        return new Result(true, java.util.Collections.unmodifiableMap(out), dropped, pii);
    }

    /**
     * id 与哈希只防邮箱（含 @）与电话形态（10–11 位纯数字；雪花 id 18 位以上、单号带字母前缀，不会误伤，也不跑卡号规则：
     * 19 位雪花 id 可能恰好通过卡号校验位）；其余字符串值跑完整的个人信息形态判定。
     */
    static boolean suspicious(Prop prop, String s) {
        return switch (prop.type()) {
            case ID -> PHONE_DIGITS.matcher(s.strip()).matches() || s.contains("@");
            case HASH -> false;
            default -> looksLikePii(s);
        };
    }

    /** 邮箱、电话、卡号（common 掩码组件能识别的）或街道地址形态。 */
    public static boolean looksLikePii(String s) {
        return !PiiMasker.scrub(s).equals(s) || STREET.matcher(s).find();
    }

    private static Object coerce(Prop prop, Object v) {
        return switch (prop.type()) {
            case NUMBER -> number(v);
            case BOOL -> v instanceof Boolean b ? b : null;
            case ID -> v instanceof Number n ? match(ID, String.valueOf(n.longValue())) : match(ID, str(v));
            case STATE -> match(STATE, str(v) == null ? null : str(v).toUpperCase(Locale.ROOT));
            case TOKEN -> match(TOKEN, str(v) == null ? null : str(v).toLowerCase(Locale.ROOT));
            case CODE -> match(CODE, str(v));
            case HASH -> match(HASH, str(v));
            case ENUM -> {
                String s = str(v) == null ? null : str(v).toLowerCase(Locale.ROOT);
                yield s != null && prop.values().contains(s) ? s : null;
            }
        };
    }

    private static Object number(Object v) {
        try {
            BigDecimal d = switch (v) {
                case BigDecimal b -> b;
                case Integer i -> BigDecimal.valueOf(i);
                case Long l -> BigDecimal.valueOf(l);
                case Double x -> Double.isFinite(x) ? BigDecimal.valueOf(x) : null;
                case Float x -> Float.isFinite(x) ? BigDecimal.valueOf(x) : null;
                case Number n -> new BigDecimal(n.toString());
                default -> null;
            };
            return d == null || d.abs().compareTo(new BigDecimal("1000000000")) > 0 ? null : d.stripTrailingZeros();
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String str(Object v) {
        return v instanceof String s ? s.strip() : null;
    }

    private static String match(Pattern p, String s) {
        return s != null && p.matcher(s).matches() ? s : null;
    }
}
