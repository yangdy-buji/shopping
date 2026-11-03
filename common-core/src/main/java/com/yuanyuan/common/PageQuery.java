package com.yuanyuan.common;

import com.yuanyuan.common.i18n.MessageText;

/**
 * 页码分页查询。page 从 1 开始；size ≥ 1，超过 {@link #MAX_SIZE}（100）时按 100 截断而不报错（主流开放接口的做法，
 * 如 Shopify / Stripe 的 limit 上限）。买家端部分列表在接口层另限 50，搜索由搜索模块限制 size ≤ 48。
 * 2026-11-02 review 跟进 D：上限由 200 统一为 100（原先部分接口在接口层再截到 100）。
 */
public record PageQuery(int page, int size) {

    /** 每页条数上限。 */
    public static final int MAX_SIZE = 100;

    public PageQuery {
        if (page < 1 || size < 1) {
            throw new BizException(
                    CommonError.COMMON_INVALID_ARGUMENT,
                    MessageText.variant(CommonError.COMMON_INVALID_ARGUMENT, "pageRange"));
        }
        size = Math.min(size, MAX_SIZE);
    }

    public long offset() {
        return (long) (page - 1) * size;
    }
}
