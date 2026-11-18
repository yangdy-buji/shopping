package com.yuanyuan.spi.supply;

import com.yuanyuan.common.Money;
import java.util.Map;

/**
 * 供应商变体（平台按它绑定 offer）。
 *
 * @param sourceVariantId 变体 id
 * @param sourceProductId 所属商品 id
 * @param sku 供应商 SKU
 * @param options 规格（如 color → Red）
 * @param cost 供应商单价（阶梯价放 attributes）
 * @param weightGrams 重量（克，未知为 0）
 * @param attributes 供应商专属字段
 */
public record SourceVariant(
        String sourceVariantId,
        String sourceProductId,
        String sku,
        Map<String, String> options,
        Money cost,
        int weightGrams,
        Map<String, String> attributes) {

    public SourceVariant {
        Models.text(sourceVariantId, "variant.sourceVariantId");
        Models.text(sourceProductId, "variant.sourceProductId");
        sku = Models.orEmpty(sku);
        options = Models.attrs(options);
        Models.required(cost, "variant.cost");
        if (weightGrams < 0) {
            throw Models.invalid("variant.weightGrams must not be negative");
        }
        attributes = Models.attrs(attributes);
    }
}
