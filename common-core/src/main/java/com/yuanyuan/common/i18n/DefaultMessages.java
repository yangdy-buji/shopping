package com.yuanyuan.common.i18n;

import java.text.MessageFormat;
import java.util.List;
import java.util.Locale;
import java.util.MissingResourceException;
import java.util.Optional;
import java.util.ResourceBundle;

/**
 * 默认（英文）文案：直接读基础资源文件 {@code i18n/messages.properties}，不依赖 Spring，供纯 Java 代码在构造时填英文兜底
 * （BizException.getMessage、PriceWarning.message）。接口层的本地化解析用 shop-common 的 {@code ShopMessages}（Spring MessageSource，同一组资源）。
 *
 * <p>格式约定与 Spring 侧一致：一律按 {@link MessageFormat} 处理（含无参数时），所以撇号写成 {@code ''}（如 {@code can''t}）。
 */
public final class DefaultMessages {

    /** 资源基名（classpath 下 i18n/messages.properties；加语言只加 i18n/messages_{locale}.properties）。 */
    public static final String BASENAME = "i18n/messages";

    private static final ResourceBundle.Control NO_FALLBACK =
            ResourceBundle.Control.getNoFallbackControl(ResourceBundle.Control.FORMAT_PROPERTIES);

    private DefaultMessages() {}

    /** 基础资源文件中的 key 是否存在。 */
    public static boolean contains(String key) {
        return bundle().map(b -> b.containsKey(key)).orElse(false);
    }

    /** 按基础资源文件格式化；key 不存在时为空。 */
    public static Optional<String> find(String key, List<String> args) {
        Optional<ResourceBundle> b = bundle();
        if (key == null || b.isEmpty() || !b.get().containsKey(key)) {
            return Optional.empty();
        }
        return Optional.of(format(b.get().getString(key), args));
    }

    public static Optional<String> find(MessageText text) {
        return text == null ? Optional.empty() : find(text.key(), text.args());
    }

    /**
     * 按指定语言的资源文件格式化（如 messages_zh_CN，缺的 key 回落基础文件；不回落 JVM 默认语言）。locale 为空同 {@link #find(MessageText)}。
     * 给领域代码里随错误详情（字段错误）一起返回的文案用：错误体 message 仍由接口层 ShopMessages 按请求语言解析。
     */
    public static Optional<String> find(MessageText text, Locale locale) {
        if (text == null) {
            return Optional.empty();
        }
        if (locale == null || Locale.ROOT.equals(locale)) {
            return find(text);
        }
        try {
            ResourceBundle b =
                    ResourceBundle.getBundle(BASENAME, locale, DefaultMessages.class.getClassLoader(), NO_FALLBACK);
            return b.containsKey(text.key())
                    ? Optional.of(format(b.getString(text.key()), text.args()))
                    : Optional.empty();
        } catch (MissingResourceException e) {
            return Optional.empty();
        }
    }

    /** 与 Spring MessageSource（alwaysUseMessageFormat）相同的格式化。 */
    public static String format(String pattern, List<String> args) {
        Object[] a = args == null ? new Object[0] : args.toArray();
        return new MessageFormat(pattern, Locale.US).format(a);
    }

    private static Optional<ResourceBundle> bundle() {
        try {
            return Optional.of(ResourceBundle.getBundle(
                    BASENAME, Locale.ROOT, DefaultMessages.class.getClassLoader(), NO_FALLBACK));
        } catch (MissingResourceException e) {
            return Optional.empty();
        }
    }
}
