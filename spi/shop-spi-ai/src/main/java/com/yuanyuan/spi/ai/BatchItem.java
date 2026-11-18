package com.yuanyuan.spi.ai;

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * 批量里的一条请求。
 *
 * @param customId 调用方给的对应键（字母、数字、下划线、连字符，1–64 位，同批唯一）；结果按它对应
 * @param request 请求
 */
public record BatchItem(String customId, CompletionRequest request) {

    private static final Pattern CUSTOM_ID = Pattern.compile("^[a-zA-Z0-9_-]{1,64}$");

    public BatchItem {
        if (customId == null || !CUSTOM_ID.matcher(customId).matches()) {
            throw new IllegalArgumentException("customId must match " + CUSTOM_ID.pattern());
        }
        Objects.requireNonNull(request, "request");
    }
}
