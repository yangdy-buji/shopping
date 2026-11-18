package com.yuanyuan.spi.supply;

import com.yuanyuan.common.Money;
import java.util.Map;

/**
 * 采购单的一行。
 *
 * @param lineNo 平台采购单行号（平台据此把供应商的发货、成本对回订单行）
 * @param sourceVariantId 供应商变体 id
 * @param quantity 数量（件，已按装箱数换算）
 * @param expectedUnitCost 预期单价（平台按货源成本算出）
 * @param attributes 供应商专属字段
 */
public record PurchaseLine(
        String lineNo, String sourceVariantId, int quantity, Money expectedUnitCost, Map<String, String> attributes) {

    public PurchaseLine {
        Models.text(lineNo, "line.lineNo");
        Models.text(sourceVariantId, "line.sourceVariantId");
        Models.positive(quantity, "line.quantity");
        Models.required(expectedUnitCost, "line.expectedUnitCost");
        attributes = Models.attrs(attributes);
    }
}
