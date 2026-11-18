package com.yuanyuan.spi.supply;

/**
 * 运单里的一行。
 *
 * @param lineNo 平台采购单行号（供应商不回传时为空串，平台按变体对回）
 * @param sourceVariantId 供应商变体 id
 * @param quantity 数量
 */
public record ShippedLine(String lineNo, String sourceVariantId, int quantity) {

    public ShippedLine {
        lineNo = Models.orEmpty(lineNo);
        Models.text(sourceVariantId, "shippedLine.sourceVariantId");
        Models.positive(quantity, "shippedLine.quantity");
    }
}
