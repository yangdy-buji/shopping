package com.yuanyuan.common.i18n;

import com.yuanyuan.common.ErrorCode;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * 提示文案的 key 与参数（提示文案 I18N，设计变更 iteration-4 #230–#239）。文案本身在资源文件 {@code i18n/messages*.properties}，
 * 接口层按请求 Locale 解析；领域代码只给出 key 与参数。
 *
 * <p>key 规则：错误码本身（如 {@code TRADE_PRICE_CHANGED}）；同一错误码有多种文案时 {@code CODE.variant}；
 * 计价警告 {@code price.warning.CODE[.variant]}。参数为 MessageFormat 占位（{0}、{1}…），在构造时转成字符串
 * （数字不经 MessageFormat 按 Locale 加千分位，JSON 往返也稳定）。<b>参数不得含个人信息</b>（邮箱、电话、地址、卡信息）。
 *
 * @param key  资源 key，非空
 * @param args 已转成字符串的参数，按位置对应 {0}、{1}…
 */
public record MessageText(String key, List<String> args) {

    public MessageText {
        Objects.requireNonNull(key, "key");
        if (key.isBlank()) {
            throw new IllegalArgumentException("message key is blank");
        }
        args = args == null ? List.of() : List.copyOf(args);
    }

    /** 任意 key + 参数（参数按 {@link String#valueOf(Object)} 转字符串，null 记为空串）。 */
    public static MessageText of(String key, Object... args) {
        return new MessageText(key, strings(args));
    }

    /** 以错误码本身为 key（错误码默认文案带参数时用）。 */
    public static MessageText of(ErrorCode code, Object... args) {
        return of(code.code(), args);
    }

    /** 同一错误码的另一种文案：key = {@code CODE.variant}。 */
    public static MessageText variant(ErrorCode code, String variant, Object... args) {
        return of(code.code() + "." + Objects.requireNonNull(variant, "variant"), args);
    }

    static List<String> strings(Object... args) {
        if (args == null || args.length == 0) {
            return List.of();
        }
        return Arrays.stream(args).map(a -> a == null ? "" : String.valueOf(a)).toList();
    }
}
