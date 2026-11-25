package com.yuanyuan.agent.domain;

import com.yuanyuan.agent.api.PiiMode;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

/**
 * 发往 AI 模型前的个人信息守卫（AI 自动化页「护栏 → 个人信息」：默认不把买家姓名、联系方式、完整地址发给模型；平台 SPI 计划 N1 步骤 3）。
 *
 * <p>两层检查，任一命中即拒绝整次调用（不做脱敏后继续——调用方本就不该传，拦下来才能在测试与审计里发现）：
 *
 * <ul>
 *   <li><b>变量名</b>：姓名、邮箱、电话、地址、完整邮编一类的键（规范化后比较，忽略大小写、下划线、连字符）；以 {@code name} 结尾的键除商品、类目、
 *       仓库等非个人的名称外一律视为姓名。<b>姓名只能这样拦</b>：值里的人名无法可靠识别（与 common 的 {@code PiiMasker} 同一限制）。
 *   <li><b>变量值</b>：邮箱、美国电话号码（10 位，可带 +1 与分隔符）、通过 Luhn 校验的卡号、街道地址（门牌号 + 街道类型词，或 PO Box）。
 *       键名以 {@code id} / {@code no} / {@code number} 结尾且值只有数字时不查电话与卡号（内部 id、订单号）。
 * </ul>
 * 只放行内部 id、状态、金额、州、邮编前 3 位这类字段（全波次共同约定「个人信息」）。
 */
public final class PiiGuard {

    /** 命中的类别。 */
    public enum Kind {
        NAME,
        EMAIL,
        PHONE,
        ADDRESS,
        CARD
    }

    /** 一处命中：变量名与类别（不含值）。 */
    public record Finding(String variable, Kind kind) {}

    private static final Set<String> NAME_KEYS = Set.of(
            "name",
            "fullname",
            "firstname",
            "lastname",
            "middlename",
            "givenname",
            "familyname",
            "surname",
            "nickname",
            "displayname",
            "recipient",
            "recipientname",
            "contactname",
            "buyername",
            "customername",
            "username",
            "consignee",
            "addressee",
            "attention");
    private static final Set<String> EMAIL_KEYS = Set.of("email", "emailaddress", "mail", "useremail", "buyeremail");
    private static final Set<String> PHONE_KEYS =
            Set.of("phone", "phonenumber", "mobile", "mobilephone", "tel", "telephone", "cell", "cellphone", "fax");
    private static final Set<String> ADDRESS_KEYS = Set.of(
            "address",
            "streetaddress",
            "street",
            "address1",
            "address2",
            "addressline1",
            "addressline2",
            "line1",
            "line2",
            "fulladdress",
            "shippingaddress",
            "billingaddress",
            "deliveryaddress",
            "postalcode",
            "zipcode",
            "zip",
            "postcode");
    /** 以 name 结尾但不是人名的键的前缀。 */
    private static final List<String> NON_PERSON_NAME_PREFIXES = List.of(
            "product",
            "sku",
            "item",
            "offer",
            "category",
            "brand",
            "skill",
            "role",
            "warehouse",
            "carrier",
            "store",
            "shop",
            "site",
            "campaign",
            "file",
            "collection",
            "attribute",
            "tag",
            "coupon",
            "promotion",
            "model",
            "service",
            "provider",
            "plugin",
            "prompt",
            "page",
            "event",
            "job",
            "metric",
            "report",
            "region",
            "state",
            "country",
            "city",
            "column",
            "field",
            "variant",
            "listing",
            "template",
            "channel",
            "supplier");

    private static final Pattern EMAIL = Pattern.compile("[A-Za-z0-9._%+\\-]+@[A-Za-z0-9.\\-]+\\.[A-Za-z]{2,}");
    private static final Pattern US_PHONE =
            Pattern.compile("(?<![\\w])(?:\\+?1[ .-]?)?(?:\\(\\d{3}\\)|\\d{3})[ .-]?\\d{3}[ .-]?\\d{4}(?![\\w])");
    /** 对话模式的电话：带国际区号（+ 开头）或带分隔格式的美国号码；连续纯数字（HS 编码、数量）不算。 */
    private static final Pattern INTL_PHONE = Pattern.compile("(?<![\\w])\\+\\d[\\d ().-]{6,22}\\d(?![\\w])");

    private static final Pattern FORMATTED_US_PHONE = Pattern.compile(
            "(?<![\\w])(?:\\+?1[ .-]?)?(?:\\(\\d{3}\\)[ .-]?\\d{3}[ .-]?\\d{4}|\\d{3}[ .-]\\d{3}[ .-]\\d{4})(?![\\w])");
    private static final Pattern CARD_CANDIDATE = Pattern.compile("(?<![\\d-])(?:\\d[ -]?){12,18}\\d(?![\\d-])");
    private static final Pattern STREET = Pattern.compile(
            "(?i)\\b\\d{1,6}\\s+(?:[A-Za-z0-9.'#-]+\\s+){0,5}(?:st|street|ave|avenue|rd|road|blvd|boulevard|dr|drive|ln|lane"
                    + "|ct|court|way|pl|place|pkwy|parkway|hwy|highway|cir|circle|ter|terrace|trl|trail|sq|square|apt|suite)\\b");
    private static final Pattern PO_BOX = Pattern.compile("(?i)\\bp\\.?\\s*o\\.?\\s*box\\s+\\d+");
    private static final Pattern DIGITS = Pattern.compile("^\\d+$");

    private PiiGuard() {}

    /** 第一处命中（按变量名排序检查，结果稳定）；没有命中为空。 */
    public static Optional<Finding> check(Map<String, String> variables) {
        return check(variables, PiiMode.STRICT, Set.of());
    }

    /**
     * 按模式检查（b2b-#21）。{@code CONVERSATION} 只查邮箱、电话、卡号（变量名与值两条路都只认这三类）；{@code publicVariables} 里的变量不查。
     */
    public static Optional<Finding> check(Map<String, String> variables, PiiMode mode, Set<String> publicVariables) {
        for (Map.Entry<String, String> e : new TreeMap<>(variables).entrySet()) {
            if (publicVariables.contains(e.getKey())) {
                continue;
            }
            Optional<Finding> f = checkOne(e.getKey(), e.getValue(), mode);
            if (f.isPresent()) {
                return f;
            }
        }
        return Optional.empty();
    }

    static Optional<Finding> checkOne(String key, String value) {
        return checkOne(key, value, PiiMode.STRICT);
    }

    static Optional<Finding> checkOne(String key, String value, PiiMode mode) {
        String k = normalize(key);
        boolean conversation = mode == PiiMode.CONVERSATION;
        Optional<Kind> byKey = byKey(k, value).filter(kind -> !conversation || isContactOrCard(kind));
        if (byKey.isPresent()) {
            return Optional.of(new Finding(key, byKey.get()));
        }
        return byValue(k, value, !conversation, conversation).map(kind -> new Finding(key, kind));
    }

    private static boolean isContactOrCard(Kind kind) {
        return kind == Kind.EMAIL || kind == Kind.PHONE || kind == Kind.CARD;
    }

    private static Optional<Kind> byKey(String k, String value) {
        if (value == null || value.isBlank()) {
            return Optional.empty();
        }
        if (NAME_KEYS.contains(k)) {
            return Optional.of(Kind.NAME);
        }
        if (EMAIL_KEYS.contains(k)) {
            return Optional.of(Kind.EMAIL);
        }
        if (PHONE_KEYS.contains(k)) {
            return Optional.of(Kind.PHONE);
        }
        if (ADDRESS_KEYS.contains(k)) {
            // 邮编前 3 位放行（全波次共同约定）
            boolean zipKey = k.equals("postalcode") || k.equals("zipcode") || k.equals("zip") || k.equals("postcode");
            return zipKey && value.strip().matches("^\\d{3}$") ? Optional.empty() : Optional.of(Kind.ADDRESS);
        }
        if (k.endsWith("name") && NON_PERSON_NAME_PREFIXES.stream().noneMatch(k::startsWith)) {
            return Optional.of(Kind.NAME);
        }
        return Optional.empty();
    }

    private static Optional<Kind> byValue(String k, String value, boolean street, boolean conversation) {
        if (value == null || value.isBlank()) {
            return Optional.empty();
        }
        if (EMAIL.matcher(value).find()) {
            return Optional.of(Kind.EMAIL);
        }
        boolean internalNumber =
                (k.endsWith("id") || k.endsWith("no") || k.endsWith("number") || k.endsWith("ids") || k.endsWith("nos"))
                        && DIGITS.matcher(value.replaceAll("[,\\s]", "")).matches();
        if (!internalNumber) {
            if (containsCard(value)) {
                return Optional.of(Kind.CARD);
            }
            if (conversation
                    ? conversationPhone(value)
                    : US_PHONE.matcher(value).find()) {
                return Optional.of(Kind.PHONE);
            }
        }
        if (street && (STREET.matcher(value).find() || PO_BOX.matcher(value).find())) {
            return Optional.of(Kind.ADDRESS);
        }
        return Optional.empty();
    }

    private static boolean conversationPhone(String value) {
        if (FORMATTED_US_PHONE.matcher(value).find()) {
            return true;
        }
        var m = INTL_PHONE.matcher(value);
        while (m.find()) {
            int digits = m.group().replaceAll("\\D", "").length();
            if (digits >= 8 && digits <= 15) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsCard(String value) {
        var m = CARD_CANDIDATE.matcher(value);
        while (m.find()) {
            String digits = m.group().replaceAll("\\D", "");
            for (int len = Math.min(19, digits.length()); len >= 13; len--) {
                if (luhn(digits.substring(0, len))) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean luhn(String digits) {
        int sum = 0;
        boolean alt = false;
        for (int i = digits.length() - 1; i >= 0; i--) {
            int n = digits.charAt(i) - '0';
            if (alt) {
                n *= 2;
                if (n > 9) {
                    n -= 9;
                }
            }
            sum += n;
            alt = !alt;
        }
        return sum % 10 == 0;
    }

    /**
     * 只按键名判定类别（平台 SPI N3：读工具出口 {@code ToolOutputRedactor} 复用同一套键集合；守卫本身的判定不变）。值为空或邮编键的值是 3 位数字时为空。
     */
    public static Optional<Kind> kindOfKey(String key, String value) {
        return byKey(normalize(key), value == null ? "x" : value);
    }

    /** 键名是否表示内部编号（以 id / no / number 结尾）：这类键的纯数字值不查电话与卡号。 */
    public static boolean isInternalNumberKey(String key) {
        String k = normalize(key);
        return k.endsWith("id") || k.endsWith("no") || k.endsWith("number") || k.endsWith("ids") || k.endsWith("nos");
    }

    /** 把文本里的街道地址（门牌号 + 街道类型词）与 PO Box 换成 {@code ***}（平台 SPI N3 读工具出口用）。 */
    public static String maskAddresses(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        return PO_BOX.matcher(STREET.matcher(text).replaceAll("***")).replaceAll("***");
    }

    static String normalize(String key) {
        return key == null ? "" : key.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
    }
}
