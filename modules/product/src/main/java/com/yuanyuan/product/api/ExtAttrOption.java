package com.yuanyuan.product.api;

import java.util.List;

/** 买家可选扩展属性（模型扩展与打标，一期不启用，恒为空列表）。 */
public record ExtAttrOption(String code, String label, List<String> values, boolean required) {}
