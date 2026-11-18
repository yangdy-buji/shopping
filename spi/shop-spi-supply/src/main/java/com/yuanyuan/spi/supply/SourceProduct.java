package com.yuanyuan.spi.supply;

import java.net.URI;
import java.util.List;
import java.util.Map;

/**
 * 供应商商品。
 *
 * @param sourceProductId 商品 id
 * @param title 标题（供应商原文）
 * @param description 描述（供应商原文，可能是 HTML，平台清洗后使用）
 * @param categoryId 供应商类目 id
 * @param images 图片地址
 * @param variants 变体（搜索结果里可以为空表）
 * @param attributes 供应商专属字段
 */
public record SourceProduct(
        String sourceProductId,
        String title,
        String description,
        String categoryId,
        List<URI> images,
        List<SourceVariant> variants,
        Map<String, String> attributes) {

    public SourceProduct {
        Models.text(sourceProductId, "product.sourceProductId");
        title = Models.orEmpty(title);
        description = Models.orEmpty(description);
        categoryId = Models.orEmpty(categoryId);
        images = Models.list(images);
        variants = Models.list(variants);
        attributes = Models.attrs(attributes);
    }
}
