package com.yuanyuan.product.api;

import java.math.BigDecimal;
import java.util.List;

/** 规格属性值：选项类填 valueIds，文本类填 text，数值类填 number。 */
public record AttrValue(long attrId, List<Long> valueIds, String text, BigDecimal number) {}
