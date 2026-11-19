package com.yuanyuan.supply.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.supply.api.BindingApi;
import com.yuanyuan.supply.api.SupplyError;
import com.yuanyuan.supply.infrastructure.CatalogRepository;
import com.yuanyuan.supply.infrastructure.CatalogRepository.BindingRow;
import com.yuanyuan.supply.infrastructure.CatalogRepository.VariantRow;
import com.yuanyuan.supply.infrastructure.SupplierRepository;
import com.yuanyuan.supply.infrastructure.SupplierRepository.SupplierRow;
import java.math.BigDecimal;
import java.time.Clock;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** {@link BindingApi} 的实现：supply_sku_binding 的唯一写入方。 */
@Service
class BindingService implements BindingApi {

    private final CatalogRepository catalog;
    private final SupplierRepository suppliers;
    private final IdGenerator ids;
    private final Clock clock;

    BindingService(CatalogRepository catalog, SupplierRepository suppliers, IdGenerator ids, Clock clock) {
        this.catalog = catalog;
        this.suppliers = suppliers;
        this.ids = ids;
        this.clock = clock;
    }

    @Override
    @Transactional
    public BindingView bind(BindCommand cmd) {
        if (cmd.offerId() <= 0
                || cmd.productId() <= 0
                || cmd.packQty() < 1
                || cmd.packQty() > 1000
                || cmd.warehouseId() <= 0
                || (cmd.stockCap() != null && cmd.stockCap().signum() < 0)) {
            throw new BizException(SupplyError.SUP_INVALID_ARGUMENT);
        }
        SupplierRow s = suppliers
                .findSupplier(cmd.supplierId())
                .orElseThrow(() -> new BizException(SupplyError.SUP_SUPPLIER_NOT_FOUND));
        VariantRow v = catalog.findVariant(cmd.sourceVariantId())
                .filter(x -> x.supplierId() == s.id())
                .orElseThrow(() -> new BizException(SupplyError.SUP_SOURCE_VARIANT_NOT_FOUND));
        if (s.warehouseId() != null && s.warehouseId() != cmd.warehouseId()) {
            throw new BizException(SupplyError.SUP_BINDING_WAREHOUSE);
        }
        long id = catalog.upsertBinding(
                new BindingRow(
                        ids.nextId(),
                        s.id(),
                        cmd.offerId(),
                        cmd.productId(),
                        v.id(),
                        cmd.packQty(),
                        cmd.priority(),
                        cmd.warehouseId(),
                        cmd.stockCap(),
                        true,
                        0),
                cmd.operatorId(),
                clock.instant());
        return view(catalog.findBinding(id).orElseThrow(), v.extVariantId());
    }

    @Override
    @Transactional
    public void unbind(long bindingId, long operatorId) {
        catalog.findBinding(bindingId).orElseThrow(() -> new BizException(SupplyError.SUP_BINDING_NOT_FOUND));
        catalog.deactivateBinding(bindingId, operatorId, clock.instant());
    }

    @Override
    public List<BindingView> listByOffer(long offerId) {
        return catalog.bindingsOfOffer(offerId).stream()
                .map(b -> view(
                        b,
                        catalog.findVariant(b.sourceVariantId())
                                .map(VariantRow::extVariantId)
                                .orElse("")))
                .toList();
    }

    @Override
    public List<BindingView> list(Long supplierId, boolean activeOnly, int limit) {
        java.util.Map<Long, String> ext = new java.util.HashMap<>();
        return catalog.listBindings(supplierId, activeOnly, Math.min(Math.max(limit, 1), 500)).stream()
                .map(b -> view(
                        b,
                        ext.computeIfAbsent(
                                b.sourceVariantId(),
                                id -> catalog.findVariant(id)
                                        .map(VariantRow::extVariantId)
                                        .orElse(""))))
                .toList();
    }

    private static BindingView view(BindingRow b, String extVariantId) {
        BigDecimal cap = b.stockCap() == null ? null : b.stockCap().stripTrailingZeros();
        return new BindingView(
                b.id(),
                b.offerId(),
                b.productId(),
                b.supplierId(),
                b.sourceVariantId(),
                extVariantId,
                b.packQty(),
                b.priority(),
                b.warehouseId(),
                cap,
                b.active(),
                b.version());
    }
}
