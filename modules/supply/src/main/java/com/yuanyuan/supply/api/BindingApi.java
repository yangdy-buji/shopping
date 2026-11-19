package com.yuanyuan.supply.api;

import java.math.BigDecimal;
import java.util.List;

/**
 * 平台商品（offer）↔ 货源变体的绑定；{@code supply_sku_binding} 只由本接口写入（评审页 A3）。
 *
 * <p>{@link #bind} 按（offer, 供应商, 货源变体）幂等：已有则更新 pack_qty、priority、虚拟仓、上限并重新启用。虚拟仓须为供应商登记的虚拟仓
 * （供应商未登记虚拟仓时不校验）。productId 是同步虚拟仓可售数时库存建行要用的平台产品 id（platform-spi #323）。
 */
public interface BindingApi {

    BindingView bind(BindCommand cmd);

    /** 停用（不删除，历史采购单仍引用）。 */
    void unbind(long bindingId, long operatorId);

    /** 某 offer 的全部绑定（含停用），按 priority、id。 */
    List<BindingView> listByOffer(long offerId);

    /**
     * 绑定列表（后台绑定页，S8）：按供应商筛选（可空 = 全部），含停用，最近更新的在前，最多 limit 条（1–500）。
     *
     * @param activeOnly 只看启用的
     */
    List<BindingView> list(Long supplierId, boolean activeOnly, int limit);

    /**
     * @param sourceVariantId supply_source_variant.id
     * @param packQty 平台 1 件 = 货源 packQty 件（≥ 1）
     * @param priority 小者优先
     * @param stockCap 同步到虚拟仓的可售上限，空 = 不设
     */
    record BindCommand(
            long offerId,
            long productId,
            long supplierId,
            long sourceVariantId,
            int packQty,
            int priority,
            long warehouseId,
            BigDecimal stockCap,
            long operatorId) {}

    record BindingView(
            long bindingId,
            long offerId,
            long productId,
            long supplierId,
            long sourceVariantId,
            String extVariantId,
            int packQty,
            int priority,
            long warehouseId,
            BigDecimal stockCap,
            boolean active,
            int version) {}
}
