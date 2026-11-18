package com.yuanyuan.spi.supply;

import com.yuanyuan.common.Money;

/**
 * 一行的实际成本。
 *
 * @param lineNo 平台采购单行号
 * @param sourceVariantId 供应商变体 id
 * @param quantity 数量
 * @param unitCost 实际单价
 */
public record LineCost(String lineNo, String sourceVariantId, int quantity, Money unitCost) {

    public LineCost {
        Models.text(lineNo, "lineCost.lineNo");
        Models.text(sourceVariantId, "lineCost.sourceVariantId");
        Models.positive(quantity, "lineCost.quantity");
        Models.required(unitCost, "lineCost.unitCost");
    }
}
