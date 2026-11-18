package com.yuanyuan.spi.supply;

/**
 * 目录搜索条件。
 *
 * @param keyword 关键词（可空）
 * @param categoryId 供应商类目 id（可空）
 * @param page 页码（从 1 开始）
 * @param pageSize 每页条数（1–100）
 */
public record CatalogQuery(String keyword, String categoryId, int page, int pageSize) {

    public CatalogQuery {
        keyword = Models.orEmpty(keyword);
        categoryId = Models.orEmpty(categoryId);
        Models.positive(page, "page");
        if (pageSize <= 0 || pageSize > 100) {
            throw Models.invalid("pageSize must be 1-100");
        }
    }
}
