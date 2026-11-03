package com.yuanyuan.common;

import com.yuanyuan.common.i18n.MessageText;

/** 游标分页查询（买家端列表，limit ≤ 50；“API 与鉴权规范”§4）。cursor 为空表示第一页。 */
public record CursorQuery(String cursor, int limit) {

    public static final int MAX_LIMIT = 50;

    public CursorQuery {
        if (limit < 1 || limit > MAX_LIMIT) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "cursorLimit"));
        }
        cursor = cursor == null || cursor.isBlank() ? null : cursor;
    }

    public boolean firstPage() {
        return cursor == null;
    }
}
