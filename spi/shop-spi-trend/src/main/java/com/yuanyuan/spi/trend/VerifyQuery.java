package com.yuanyuan.spi.trend;

import java.util.List;
import java.util.Objects;

/**
 * 验证请求：对给定关键词各返回 0 到多条信号。关键词个数不超过来源声明的 {@link QuotaModel#maxKeywordsPerVerify()}（超出时提供方抛
 * INVALID_REQUEST，原因码 {@link TrendReasons#TOO_MANY_KEYWORDS}）。
 */
public record VerifyQuery(List<String> keywords, String region, Window window) {

    public VerifyQuery {
        keywords = keywords == null
                ? List.of()
                : keywords.stream()
                        .filter(Objects::nonNull)
                        .map(String::strip)
                        .filter(s -> !s.isEmpty())
                        .distinct()
                        .toList();
        if (keywords.isEmpty()) {
            throw new IllegalArgumentException("at least one keyword is required");
        }
        if (region == null || region.isBlank()) {
            throw new IllegalArgumentException("region is required");
        }
        Objects.requireNonNull(window, "window");
    }
}
