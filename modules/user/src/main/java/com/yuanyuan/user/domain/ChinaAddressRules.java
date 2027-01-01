package com.yuanyuan.user.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.regex.Pattern;

/**
 * 中国地址的格式规则（中国站设计 §5.5，变更 cn-#6、cn-#24）：手机号按中国大陆 11 位，邮编可空、填则 6 位，行政区划代码 6 位数字。
 * 区划代码是否存在、是否叶子由 geo_region 判定（应用层）。美国地址不走这里。
 */
public final class ChinaAddressRules {

    private static final Pattern MOBILE = Pattern.compile("^1[3-9]\\d{9}$");
    private static final Pattern POSTAL = Pattern.compile("^\\d{6}$");
    private static final Pattern REGION_CODE = Pattern.compile("^\\d{6}$");
    private static final Pattern SEPARATORS = Pattern.compile("[\\s\\-()（）]");

    private ChinaAddressRules() {}

    /** 去空格、连字符与括号，去掉国家码 +86 / 0086 / 86 前缀；空值原样返回。 */
    public static String normalizePhone(String phone) {
        if (phone == null) {
            return null;
        }
        String p = SEPARATORS.matcher(phone).replaceAll("");
        if (p.startsWith("+86")) {
            p = p.substring(3);
        } else if (p.startsWith("0086")) {
            p = p.substring(4);
        } else if (p.startsWith("86") && p.length() == 13) {
            p = p.substring(2);
        }
        return p;
    }

    /** 中国大陆手机号（规范化之后）：1 开头、第二位 3–9、共 11 位。 */
    public static boolean validMobile(String normalizedPhone) {
        return normalizedPhone != null && MOBILE.matcher(normalizedPhone).matches();
    }

    /** 邮编可不填；填了须是 6 位数字。 */
    public static boolean validPostalCode(String postalCode) {
        return postalCode == null
                || postalCode.isBlank()
                || POSTAL.matcher(postalCode.strip()).matches();
    }

    public static boolean validRegionCode(String regionCode) {
        return regionCode != null && REGION_CODE.matcher(regionCode).matches();
    }

    /** 坐标存 6 位小数（约 0.1 米），多余的位数没有意义。 */
    public static BigDecimal coordinate(BigDecimal v) {
        return v == null ? null : v.setScale(6, RoundingMode.HALF_UP);
    }

    /** 地图位置选填；填了须成对且落在中国范围内（经纬度填反也会被拦下）。与门店坐标同一口径。 */
    public static boolean validLocation(BigDecimal longitude, BigDecimal latitude) {
        if (longitude == null && latitude == null) {
            return true;
        }
        return longitude != null && latitude != null && between(longitude, 73, 136) && between(latitude, 3, 54);
    }

    private static boolean between(BigDecimal v, int min, int max) {
        return v.compareTo(BigDecimal.valueOf(min)) >= 0 && v.compareTo(BigDecimal.valueOf(max)) <= 0;
    }
}
