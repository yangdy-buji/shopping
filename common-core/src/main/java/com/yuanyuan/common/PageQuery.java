package com.yuanyuan.common;

/** 页码分页查询（管理后台表格，size ≤ 200；搜索结果另由搜索模块限制 size ≤ 48）。page 从 1 开始。 */
public record PageQuery(int page, int size) {

    public static final int MAX_SIZE = 200;

    public PageQuery {
        if (page < 1 || size < 1 || size > MAX_SIZE) {
            throw new BizException(CommonError.COMMON_INVALID_ARGUMENT, "page must be >= 1 and size in [1, 200]");
        }
    }

    public long offset() {
        return (long) (page - 1) * size;
    }
}
