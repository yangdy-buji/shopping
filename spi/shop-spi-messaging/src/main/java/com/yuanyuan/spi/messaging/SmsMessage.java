package com.yuanyuan.spi.messaging;

import java.util.Map;
import java.util.Objects;

/**
 * 一条待发送的短信。手机号、正文与模板变量含个人信息（如验证码），{@code toString} 不输出。
 *
 * <p>模板短信（中国站 cn-#27）：国内短信供应商（阿里云等）只发预先审核过的模板，不收自由正文。平台把通知模板编码放在 {@code templateKey}、
 * 模板变量放在 {@code params}；包按连接参数把 {@code templateKey} 映射成供应商的模板号。只收自由正文的供应商忽略这两项、发 {@code textBody}。
 * 小版本只加不改：旧的三参构造器保留，两项为空。
 *
 * @param to E.164 手机号
 * @param textBody 正文（平台按通知模板渲染好的全文）
 * @param promotional 营销类（与事务类分开发送）
 * @param templateKey 通知模板编码（如 {@code AUTH_OTP}），可空
 * @param params 模板变量（如 {@code code}），可空即空 Map
 */
public record SmsMessage(
        String to, String textBody, boolean promotional, String templateKey, Map<String, String> params) {

    public SmsMessage {
        Objects.requireNonNull(to, "to");
        Objects.requireNonNull(textBody, "textBody");
        templateKey = templateKey == null || templateKey.isBlank() ? null : templateKey.trim();
        params = params == null
                ? Map.of()
                : java.util.Collections.unmodifiableMap(params.entrySet().stream()
                        .filter(e -> e.getKey() != null && e.getValue() != null)
                        .collect(java.util.stream.Collectors.toMap(
                                java.util.Map.Entry::getKey,
                                java.util.Map.Entry::getValue,
                                (a, b) -> b,
                                java.util.LinkedHashMap::new)));
    }

    /** 自由正文短信（中国站之前的形状）。 */
    public SmsMessage(String to, String textBody, boolean promotional) {
        this(to, textBody, promotional, null, Map.of());
    }

    @Override
    public String toString() {
        return "SmsMessage[promotional=" + promotional + ", templateKey=" + templateKey + "]";
    }
}
