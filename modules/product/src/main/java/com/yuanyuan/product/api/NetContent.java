package com.yuanyuan.product.api;

import java.math.BigDecimal;

/** 净含量（单位价格用）。 */
public record NetContent(BigDecimal value, String unit, Integer unitCount) {}
