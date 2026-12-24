package com.yuanyuan.config.domain;

import java.time.Duration;
import java.util.Locale;
import java.util.regex.Pattern;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * 运行参数的类型校验、规范化与敏感值掩码（管理后台“系统设置 / 参数与功能开关”，一期收尾切片 F，变更 iteration-4 #396）。
 * 类型取 sys_config.value_type：STRING / DECIMAL / INT / LONG / BOOL / DURATION（ISO-8601，如 P7D、PT30M）/ JSON；值最长 2048。
 * 敏感键（键名含 secret / password / token / api-key / private-key）在列表与审计中掩码；密钥本应放 Secrets Manager，这里是兜底。
 */
public final class ConfigValues {

    public static final int MAX_LENGTH = 2048;

    private static final Pattern SENSITIVE =
            Pattern.compile("(secret|password|passwd|token|api-key|apikey|private-key)");

    private static final Pattern PHONE = Pattern.compile("1[3-9]\\d{9}|\\+[1-9]\\d{6,14}");

    /**
     * FAIL_ON_UNKNOWN_PROPERTIES 打开：开关规则写错字段名时拒绝，而不是静默当作全量开启；FAIL_ON_TRAILING_TOKENS 打开：
     * 合法 JSON 后面跟多余内容（如粘贴两段）时拒绝。
     */
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build();

    private ConfigValues() {}

    /**
     * @return 不合法时的原因变体（资源 key 后缀，见 messages.properties 的 CONFIG_VALUE_INVALID.*），合法返回 null
     */
    public static String invalidReason(String type, String value) {
        if (value == null) {
            return "required";
        }
        if (value.length() > MAX_LENGTH) {
            return "tooLong";
        }
        String v = value.strip();
        String t = type == null ? "" : type.toUpperCase(Locale.ROOT);
        try {
            switch (t) {
                case "STRING" -> {}
                case "INT" -> Integer.parseInt(v);
                case "LONG" -> Long.parseLong(v);
                case "DECIMAL" -> {
                    // 金额、比率（变更 iteration-5 #326）：写错会让售后试算、打单、风控评分每次都抛异常，所以入库前挡住
                    if (new java.math.BigDecimal(v).signum() < 0) {
                        return "number";
                    }
                }
                case "BOOL" -> {
                    if (!"true".equalsIgnoreCase(v) && !"false".equalsIgnoreCase(v)) {
                        return "bool";
                    }
                }
                case "DURATION" -> Duration.parse(v.toUpperCase(Locale.ROOT));
                case "JSON" -> JSON.readTree(v);
                default -> {
                    return "type";
                }
            }
        } catch (RuntimeException e) {
            return switch (t) {
                case "INT", "LONG", "DECIMAL" -> "number";
                case "DURATION" -> "duration";
                default -> "json";
            };
        }
        return null;
    }

    /** 已校验的值规范化后入库：去首尾空白，BOOL 小写，DURATION 大写。 */
    public static String normalize(String type, String value) {
        String v = value.strip();
        return switch (type == null ? "" : type.toUpperCase(Locale.ROOT)) {
            case "BOOL" -> v.toLowerCase(Locale.ROOT);
            case "DURATION" -> v.toUpperCase(Locale.ROOT);
            default -> v;
        };
    }

    /** 开关规则 JSON（为空 = 开启后全量）：须能解析为 {@link FlagRule}；不合法返回原因变体。 */
    public static String invalidRules(String rules) {
        if (rules == null || rules.isBlank()) {
            return null;
        }
        if (rules.length() > MAX_LENGTH) {
            return "tooLong";
        }
        try {
            JSON.readValue(rules, FlagRule.class);
            return null;
        } catch (RuntimeException e) {
            return "rules";
        }
    }

    /** 手机号名单：空，或逗号、分号、空白分隔的大陆手机号 / 带国家码的号码。 */
    public static boolean phoneList(String value) {
        return value.isBlank()
                || java.util.Arrays.stream(value.strip().split("[,，;；\\s]+"))
                        .allMatch(p -> PHONE.matcher(p).matches());
    }

    public static boolean sensitive(String key) {
        return key != null && SENSITIVE.matcher(key.toLowerCase(Locale.ROOT)).find();
    }

    /** 掩码：只保留末 4 位（长度不超过 8 时全部隐藏）。 */
    public static String mask(String value) {
        if (value == null) {
            return null;
        }
        return value.length() <= 8 ? "****" : "****" + value.substring(value.length() - 4);
    }
}
