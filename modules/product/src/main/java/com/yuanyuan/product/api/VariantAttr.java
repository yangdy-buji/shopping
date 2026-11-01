package com.yuanyuan.product.api;

/** 变体维度取值，如 颜色 = Black。 */
public record VariantAttr(long attrId, long valueId, String value) {}
