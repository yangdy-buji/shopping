package com.yuanyuan.pluginkit;

import com.yuanyuan.spi.CallContext;
import com.yuanyuan.spi.SpiException;
import java.time.Duration;
import java.util.Locale;
import java.util.Optional;

/** 连接参数（{@link CallContext#setting}）的读取：空白按未配置。 */
public final class PluginSettings {

    private PluginSettings() {}

    /** 非空白的参数值（原样返回，不去首尾空白）。 */
    public static Optional<String> nonBlank(CallContext ctx, String key) {
        return ctx.setting(key).filter(s -> !s.isBlank());
    }

    /** 值存在且非空白（参数与凭证都可用）。 */
    public static boolean present(Optional<String> value) {
        return value.filter(s -> !s.isBlank()).isPresent();
    }

    /**
     * 必填参数：缺失或空白时抛 {@link SpiException#authFailed}，消息为 {@code "<channel> setting missing: <key>"}（只含参数名，不含值）。
     */
    public static String required(CallContext ctx, String key, String channel) {
        return nonBlank(ctx, key).orElseThrow(() -> SpiException.authFailed(channel + " setting missing: " + key));
    }

    /** 整数参数：缺失或空白用 fallback；不是整数时抛 {@link NumberFormatException}（配置错误不静默吞掉）。 */
    public static long longValue(CallContext ctx, String key, long fallback) {
        return nonBlank(ctx, key).map(s -> Long.parseLong(s.trim())).orElse(fallback);
    }

    /** 时长参数：纯数字按毫秒，否则按 ISO-8601（如 {@code PT3S}，大小写不限）；缺失或空白用 fallback。 */
    public static Duration duration(CallContext ctx, String key, Duration fallback) {
        return nonBlank(ctx, key)
                .map(String::trim)
                .map(s -> s.chars().allMatch(Character::isDigit)
                        ? Duration.ofMillis(Long.parseLong(s))
                        : Duration.parse(s.toUpperCase(Locale.ROOT)))
                .orElse(fallback);
    }

    /** 接口根地址：缺失或空白用 fallback，去掉首尾空白与末尾所有斜杠。 */
    public static String baseUrl(CallContext ctx, String key, String fallback) {
        return nonBlank(ctx, key).orElse(fallback).strip().replaceAll("/+$", "");
    }
}
