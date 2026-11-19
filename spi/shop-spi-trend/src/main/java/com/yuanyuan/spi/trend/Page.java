package com.yuanyuan.spi.trend;

import java.util.List;
import java.util.Optional;

/** 一页结果；{@code nextCursor} 为空表示没有下一页。 */
public record Page<T>(List<T> items, Optional<String> nextCursor) {

    public Page {
        items = items == null ? List.of() : List.copyOf(items);
        nextCursor = nextCursor == null ? Optional.empty() : nextCursor.filter(s -> !s.isBlank());
    }

    public static <T> Page<T> last(List<T> items) {
        return new Page<>(items, Optional.empty());
    }
}
