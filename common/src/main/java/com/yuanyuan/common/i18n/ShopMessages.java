package com.yuanyuan.common.i18n;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.CommonError;
import java.util.List;
import java.util.Locale;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;

/**
 * 按 Locale 解析提示文案（提示文案 I18N，设计变更 iteration-4 #230–#239）。资源 {@code i18n/messages*.properties}，
 * 英文基础文件为默认与兜底；接口层（全局异常处理器、结算页组件树）调用，领域代码只给 key 与参数。
 *
 * <p>回退链：资源 key（请求 Locale → 基础文件）→ 调用方给的固定文案（BizException.getMessage / PriceWarning.message）→
 * 错误码默认文案 → 通用文案，绝不返回空。
 */
public class ShopMessages {

    private final MessageSource messageSource;

    public ShopMessages(MessageSource messageSource) {
        this.messageSource = messageSource;
    }

    /** 当前请求的 Locale（DispatcherServlet 经 localeResolver 按 Accept-Language 解析，不支持的语言为默认 en-US）。 */
    public static Locale currentLocale() {
        return LocaleContextHolder.getLocale();
    }

    /** key 的文案；key 为 null 或不存在时为 null。 */
    public String find(String key, List<String> args, Locale locale) {
        if (key == null) {
            return null;
        }
        Object[] a = args == null ? new Object[0] : args.toArray();
        String text = messageSource.getMessage(key, a, null, locale == null ? Locale.US : locale);
        return text == null || text.isBlank() ? null : text;
    }

    /** key 的文案，缺失时用 fallback；两者都空时为通用文案。 */
    public String text(String key, List<String> args, String fallback, Locale locale) {
        String text = find(key, args, locale);
        if (text != null) {
            return text;
        }
        if (fallback != null && !fallback.isBlank()) {
            return fallback;
        }
        return orGeneric(null, locale);
    }

    /** 错误体 message：异常的 key → 异常英文文案 → 错误码 key → 错误码默认文案 → 通用文案。 */
    public String text(BizException e, Locale locale) {
        String text = find(e.messageKey(), e.messageArgs(), locale);
        if (text != null) {
            return text;
        }
        if (e.getMessage() != null && !e.getMessage().isBlank()) {
            return e.getMessage();
        }
        text = find(e.code(), List.of(), locale);
        if (text != null) {
            return text;
        }
        if (e.errorCode() != null
                && e.errorCode().defaultMessage() != null
                && !e.errorCode().defaultMessage().isBlank()) {
            return e.errorCode().defaultMessage();
        }
        return orGeneric(null, locale);
    }

    private String orGeneric(String text, Locale locale) {
        if (text != null) {
            return text;
        }
        String generic = find(CommonError.COMMON_INTERNAL.code(), List.of(), locale);
        return generic != null ? generic : CommonError.COMMON_INTERNAL.defaultMessage();
    }
}
