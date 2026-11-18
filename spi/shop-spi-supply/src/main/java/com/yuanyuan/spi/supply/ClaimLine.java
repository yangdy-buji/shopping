package com.yuanyuan.spi.supply;

/**
 * 索赔的一行。
 *
 * @param lineNo 平台采购单行号
 * @param sourceVariantId 供应商变体 id
 * @param quantity 数量
 */
public record ClaimLine(String lineNo, String sourceVariantId, int quantity) {

    public ClaimLine {
        Models.text(lineNo, "claimLine.lineNo");
        Models.text(sourceVariantId, "claimLine.sourceVariantId");
        Models.positive(quantity, "claimLine.quantity");
    }
}
