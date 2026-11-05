package com.yuanyuan.product.api;

import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 买家可选扩展属性（专题“模型扩展与打标”§7）：offer 保存可选值集合，购物车与订单保存买家选中值。
 *
 * @param label 展示名（由 code 生成，如 plat.packing_slip → Packing slip；定义表没有展示名字段）
 * @param valueLabels 值 → 展示名
 */
public record ExtAttrOption(
        String code, String label, List<String> values, boolean required, Map<String, String> valueLabels) {

    public static String defaultLabel(String code) {
        String last = code.substring(code.lastIndexOf('.') + 1).replace('_', ' ');
        return last.isEmpty() ? code : last.substring(0, 1).toUpperCase(Locale.ROOT) + last.substring(1);
    }
}
