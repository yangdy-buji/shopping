package com.yuanyuan.b2b.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import com.yuanyuan.common.i18n.MessageText;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/** 采购商提交字段的清洗与校验（长度见买家接口契约）。错误只带字段名，不带内容。 */
final class B2bFields {

    static final int COMPANY = 160;
    static final int NAME = 80;
    static final int EMAIL_MAX = 254;
    static final int PHONE = 40;
    static final int MARKET = 120;
    static final int PRODUCT_NOTE = 300;
    static final int QUANTITY_NOTE = 200;
    static final int MESSAGE = 4000;
    static final int SOURCE_PAGE = 500;
    static final int UTM = 120;
    static final int CONSENT = 32;

    private static final Pattern EMAIL = Pattern.compile(
            "[A-Za-z0-9._%+\\-']{1,64}@(?:[A-Za-z0-9](?:[A-Za-z0-9\\-]{0,61}[A-Za-z0-9])?\\.)+[A-Za-z]{2,63}");

    private B2bFields() {}

    /** 单行文字：控制、格式与换行字符折成空格，首尾去空白；空为 null。 */
    static String line(String field, String raw, int max, boolean required) {
        String s = raw == null
                ? ""
                : raw.replaceAll("[\\p{Cf}\\p{Cs}&&[^\\u200c\\u200d]]", "")
                        .replaceAll("[\\p{Cc}\\p{Zl}\\p{Zp}\\p{Zs}]+", " ")
                        .strip();
        return checked(field, s, max, required);
    }

    /** 多行文字：保留换行与制表符，去掉其他控制字符。 */
    static String text(String field, String raw, int max, boolean required) {
        String s = raw == null
                ? ""
                : raw.replace("\r\n", "\n")
                        .replace('\r', '\n')
                        .replaceAll("[\\p{Cc}&&[^\\n\\t]]", "")
                        .strip();
        return checked(field, s, max, required);
    }

    /** 邮箱：去首尾空白、转小写。只收 ASCII 单个地址。 */
    static String email(String raw) {
        String s = raw == null ? "" : raw.strip().toLowerCase(Locale.ROOT);
        if (s.length() > EMAIL_MAX || !EMAIL.matcher(s).matches()) {
            throw invalid("email");
        }
        return s;
    }

    static String language(String raw) {
        if (!"en".equals(raw) && !"zh".equals(raw)) {
            throw invalid("language");
        }
        return raw;
    }

    static BizException invalid(String field) {
        return new BizException(
                CommonError.COMMON_INVALID_ARGUMENT,
                MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "b2b.field", field),
                Map.of("field", field));
    }

    private static String checked(String field, String s, int max, boolean required) {
        if (s.length() > max || (required && s.isEmpty())) {
            throw invalid(field);
        }
        return s.isEmpty() ? null : s;
    }
}
