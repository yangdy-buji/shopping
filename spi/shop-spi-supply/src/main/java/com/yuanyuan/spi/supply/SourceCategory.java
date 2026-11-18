package com.yuanyuan.spi.supply;

/**
 * 供应商类目。
 *
 * @param categoryId 类目 id
 * @param name 名称
 * @param parentId 上级类目 id（顶级为空串）
 */
public record SourceCategory(String categoryId, String name, String parentId) {

    public SourceCategory {
        Models.text(categoryId, "category.categoryId");
        name = Models.orEmpty(name);
        parentId = Models.orEmpty(parentId);
    }
}
