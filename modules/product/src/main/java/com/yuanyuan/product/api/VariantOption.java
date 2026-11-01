package com.yuanyuan.product.api;

import java.util.List;

/** 同款变体（详情页切换）。 */
public record VariantOption(
        long productId,
        String title,
        List<VariantAttr> variantAttrs,
        String slug,
        ProductStatus status,
        boolean onSale) {}
