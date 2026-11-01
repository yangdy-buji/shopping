package com.yuanyuan.common;

import java.util.List;

/** 游标分页结果；nextCursor 为 null 表示没有下一页。 */
public record CursorPage<T>(List<T> items, String nextCursor) {

    public CursorPage {
        items = List.copyOf(items);
    }
}
