package com.yuanyuan.supply.api;

import com.yuanyuan.common.Money;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * 货源商品：登记（导入）、候选列表与选品审核。{@link #importProduct} 是不经目录端口的登记入口（人工供应商、没有目录接口的货源，
 * 以及测试；platform-spi #325），按（供应商, 外部商品 id）与（供应商, 外部变体 id）幂等：已有则更新标题、属性与成本（成本变化写成本历史）。
 * 新登记的商品为候选 CANDIDATE。经目录端口搜索与按外部 id 拉取见 {@code search} / {@code importFromCatalog}（S3 第二个 PR）。
 */
public interface SourceCatalogApi {

    String CANDIDATE = "CANDIDATE";
    String APPROVED = "APPROVED";
    String REJECTED = "REJECTED";
    String LISTED = "LISTED";

    SourceProductView importProduct(ImportSourceProductCommand cmd);

    SourceProductView getProduct(long sourceProductId);

    /**
     * @param supplierId 可空
     * @param curationStatus 可空
     */
    List<SourceProductView> listProducts(Long supplierId, String curationStatus, int limit);

    /** 候选 → 通过。 */
    void approve(long sourceProductId, long operatorId);

    /** 候选 → 驳回（附说明）。 */
    void reject(long sourceProductId, String note, long operatorId);

    /** @param cost 货源单价（USD） */
    record VariantInput(
            String extVariantId,
            String extSku,
            Map<String, String> options,
            Integer weightG,
            String dimsMm,
            String hsCode,
            Money cost) {}

    record ImportSourceProductCommand(
            long supplierId,
            String extProductId,
            String title,
            String extCategoryId,
            Map<String, String> attributes,
            List<VariantInput> variants,
            long operatorId) {}

    record SourceVariantView(
            long sourceVariantId,
            String extVariantId,
            String extSku,
            Map<String, String> options,
            Integer weightG,
            String dimsMm,
            String hsCode,
            Money cost,
            String status) {}

    record SourceProductView(
            long sourceProductId,
            long supplierId,
            String extProductId,
            String title,
            String extCategoryId,
            String status,
            String curationStatus,
            String curationNote,
            Instant lastSyncedAt,
            List<SourceVariantView> variants) {}
}
