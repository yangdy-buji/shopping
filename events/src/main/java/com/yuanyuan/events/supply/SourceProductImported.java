package com.yuanyuan.events.supply;

import com.yuanyuan.common.BizCoded;
import com.yuanyuan.common.DomainEvent;
import java.time.Instant;
import java.util.List;

/**
 * 货源商品登记或更新时带图片（{@code SourceCatalogApi.importProduct} / {@code importFromCatalog}，平台 SPI 计划 G1，platform-spi #700–#719）。
 * agent 订阅后把图片登记进公共素材库（来源 {@code SUPPLIER:<supplierId>}，缺省授权只许站内）；supply 不依赖 agent（待定 G1-3）。
 * bizNo = 货源商品外部 id。只在有图片时发布；重复导入会再发，消费方按图片地址幂等。
 *
 * @param sourceProductId 平台货源商品 id（supply_source_product.id）
 * @param imageUrls 供应商原图地址（http/https，顺序同供应商）
 */
public record SourceProductImported(
        String eventId,
        String bizNo,
        Instant occurredAt,
        long supplierId,
        long sourceProductId,
        String extProductId,
        List<String> imageUrls,
        String bizCode)
        implements DomainEvent, BizCoded {

    public SourceProductImported {
        imageUrls = imageUrls == null ? List.of() : List.copyOf(imageUrls);
        bizCode = bizCode == null ? "" : bizCode;
    }
}
