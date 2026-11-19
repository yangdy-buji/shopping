package com.yuanyuan.supply.api;

import com.yuanyuan.common.Money;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * 货源商品：登记（导入）、候选列表与选品审核。{@link #importProduct} 是不经目录端口的登记入口（人工供应商、没有目录接口的货源，
 * 以及测试；platform-spi #325），按（供应商, 外部商品 id）与（供应商, 外部变体 id）幂等：已有则更新标题、属性与成本（成本变化写成本历史）。
 * 新登记的商品为候选 CANDIDATE。{@link #search} 经供应商的目录端口搜索（同一供应商同一查询结果在本实例缓存 24 小时，CJ 一次搜索耗 50 分），
 * {@link #importFromCatalog} 按外部商品 id 经目录端口拉详情后登记（同 importProduct）。供应商没有目录端口（没声明 CATALOG_SEARCH）时报
 * {@code SUP_CATALOG_UNSUPPORTED}。
 */
public interface SourceCatalogApi {

    String CANDIDATE = "CANDIDATE";
    String APPROVED = "APPROVED";
    String REJECTED = "REJECTED";
    String LISTED = "LISTED";

    SourceProductView importProduct(ImportSourceProductCommand cmd);

    SearchResult search(SearchCommand cmd);

    SourceProductView importFromCatalog(long supplierId, String extProductId, long operatorId);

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

    /**
     * 自动校验（禁售类目、第三方品牌、重量尺寸、库存阈值、发货时效、feed 必填项；评审页 A11，S8 platform-spi #393）。只读、只是提示，
     * 不改选品状态。阈值取 sys_config {@code supply.curation.min-stock}（默认 10）与 {@code supply.curation.max-sla-days}（默认 5）。
     */
    CurationReport checks(long sourceProductId);

    /** 已通过 → 已发品（发品草稿已提交到发品协议后由后台调用；其他状态 {@code SUP_CURATION_STATUS}）。 */
    void markListed(long sourceProductId, long operatorId);

    /** @param result PASS / WARN / FAIL */
    record CurationCheck(String code, String result, String detail) {}

    /** @param overall 有 FAIL 为 FAIL，否则有 WARN 为 WARN，否则 PASS */
    record CurationReport(long sourceProductId, String overall, List<CurationCheck> checks) {}

    /** @param categoryId 供应商类目 id，可空；page 从 1 开始，pageSize 1–100 */
    record SearchCommand(long supplierId, String keyword, String categoryId, int page, int pageSize) {}

    /** 搜索结果的一项（不入库；入库用 importFromCatalog）。 */
    record SearchItem(
            String extProductId,
            String title,
            String extCategoryId,
            Money minCost,
            int variantCount,
            boolean imported) {}

    /** @param cached 本次结果来自缓存（没有消耗供应商额度） */
    record SearchResult(List<SearchItem> items, int page, boolean hasMore, boolean cached) {}

    /** @param cost 货源单价（USD） */
    record VariantInput(
            String extVariantId,
            String extSku,
            Map<String, String> options,
            Integer weightG,
            String dimsMm,
            String hsCode,
            Money cost) {}

    /**
     * @param imageUrls 供应商商品图地址（可空；有图时登记后发 {@code SourceProductImported}，agent 据此登记素材库，平台 SPI 计划 G1）
     */
    record ImportSourceProductCommand(
            long supplierId,
            String extProductId,
            String title,
            String extCategoryId,
            Map<String, String> attributes,
            List<VariantInput> variants,
            long operatorId,
            List<String> imageUrls) {

        public ImportSourceProductCommand {
            imageUrls = imageUrls == null ? List.of() : List.copyOf(imageUrls);
        }

        /** 不带图片（G1 之前的签名）。 */
        public ImportSourceProductCommand(
                long supplierId,
                String extProductId,
                String title,
                String extCategoryId,
                Map<String, String> attributes,
                List<VariantInput> variants,
                long operatorId) {
            this(supplierId, extProductId, title, extCategoryId, attributes, variants, operatorId, List.of());
        }
    }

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
