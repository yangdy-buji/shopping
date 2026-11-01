package com.yuanyuan.product.api;

import java.math.BigDecimal;
import java.util.List;

/** 展示用规格属性：values 为选项值或文本，number 为数值属性。 */
public record AttrDisplay(
        long attrId,
        String code,
        String name,
        String unit,
        String type,
        List<String> values,
        BigDecimal number,
        boolean searchable) {}
