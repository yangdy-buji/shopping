package com.yuanyuan.common.pii;

import java.util.Locale;
import java.util.Map;
import net.logstash.logback.mask.ValueMasker;
import tools.jackson.core.TokenStreamContext;

/**
 * logback JSON 编码器的掩码器（logstash-logback-encoder MaskingJsonGeneratorDecorator）。
 * 第一层：按字段名掩码（email、phone、name、address 等）；第二层：对所有字符串值做 {@link PiiMasker#scrub} 兜底。
 * 在 logback-spring.xml 中配置，见 shop-app。
 */
public class PiiLogValueMasker implements ValueMasker {

    /** 字段名（小写、去掉下划线）→ 类别。 */
    private static final Map<String, PiiType> FIELD_TYPES = Map.ofEntries(
            Map.entry("email", PiiType.EMAIL),
            Map.entry("emailaddress", PiiType.EMAIL),
            Map.entry("phone", PiiType.PHONE),
            Map.entry("phonenumber", PiiType.PHONE),
            Map.entry("mobile", PiiType.PHONE),
            Map.entry("name", PiiType.NAME),
            Map.entry("fullname", PiiType.NAME),
            Map.entry("firstname", PiiType.NAME),
            Map.entry("lastname", PiiType.NAME),
            Map.entry("receivername", PiiType.NAME),
            Map.entry("address", PiiType.ADDRESS),
            Map.entry("addressline1", PiiType.ADDRESS),
            Map.entry("addressline2", PiiType.ADDRESS),
            Map.entry("line1", PiiType.ADDRESS),
            Map.entry("line2", PiiType.ADDRESS),
            Map.entry("street", PiiType.ADDRESS),
            Map.entry("cardnumber", PiiType.CARD),
            Map.entry("pan", PiiType.CARD),
            Map.entry("cvc", PiiType.GENERIC),
            Map.entry("cvv", PiiType.GENERIC),
            Map.entry("password", PiiType.GENERIC),
            Map.entry("token", PiiType.GENERIC),
            Map.entry("secret", PiiType.GENERIC),
            Map.entry("authorization", PiiType.GENERIC),
            // 微信身份标识与各类令牌（全局 review 2026-12-19 S-08）
            Map.entry("openid", PiiType.GENERIC),
            Map.entry("unionid", PiiType.GENERIC),
            Map.entry("sessiontoken", PiiType.GENERIC),
            Map.entry("accesstoken", PiiType.GENERIC),
            Map.entry("refreshtoken", PiiType.GENERIC),
            Map.entry("apikey", PiiType.GENERIC),
            Map.entry("clientip", PiiType.IP),
            Map.entry("ip", PiiType.IP));

    @Override
    public Object mask(TokenStreamContext context, Object value) {
        if (!(value instanceof CharSequence cs)) {
            return value;
        }
        String field = context == null ? null : context.currentName();
        if (field != null) {
            PiiType type = FIELD_TYPES.get(field.replace("_", "").toLowerCase(Locale.ROOT));
            if (type != null) {
                return PiiMasker.mask(cs.toString(), type);
            }
        }
        String scrubbed = PiiMasker.scrub(cs.toString());
        return scrubbed.contentEquals(cs) ? value : scrubbed;
    }
}
