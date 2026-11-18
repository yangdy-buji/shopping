package com.yuanyuan.spi.supply;

import java.util.List;

/**
 * 目录搜索的一页（只含摘要，详情用 {@link CatalogPort#getProduct}）。
 *
 * @param items 商品
 * @param page 页码
 * @param hasMore 是否还有下一页
 */
public record CatalogPage(List<SourceProduct> items, int page, boolean hasMore) {

    public CatalogPage {
        items = Models.list(items);
    }
}
