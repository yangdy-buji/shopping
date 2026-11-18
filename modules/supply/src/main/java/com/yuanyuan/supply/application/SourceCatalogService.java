package com.yuanyuan.supply.application;

import com.yuanyuan.common.BizException;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.id.IdGenerator;
import com.yuanyuan.supply.api.SourceCatalogApi;
import com.yuanyuan.supply.api.SupplyError;
import com.yuanyuan.supply.infrastructure.CatalogRepository;
import com.yuanyuan.supply.infrastructure.CatalogRepository.ProductRow;
import com.yuanyuan.supply.infrastructure.CatalogRepository.VariantRow;
import com.yuanyuan.supply.infrastructure.SupplierRepository;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.util.Currency;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/** {@link SourceCatalogApi} 的实现（登记、查看、选品审核）。 */
@Service
class SourceCatalogService implements SourceCatalogApi {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final CatalogRepository catalog;
    private final SupplierRepository suppliers;
    private final IdGenerator ids;
    private final Clock clock;

    SourceCatalogService(CatalogRepository catalog, SupplierRepository suppliers, IdGenerator ids, Clock clock) {
        this.catalog = catalog;
        this.suppliers = suppliers;
        this.ids = ids;
        this.clock = clock;
    }

    @Override
    @Transactional
    public SourceProductView importProduct(ImportSourceProductCommand cmd) {
        if (blank(cmd.extProductId(), 64)
                || blank(cmd.title(), 255)
                || cmd.variants() == null
                || cmd.variants().isEmpty()
                || cmd.variants().stream()
                        .anyMatch(v -> blank(v.extVariantId(), 64)
                                || v.cost() == null
                                || v.cost().isNegative())) {
            throw new BizException(SupplyError.SUP_INVALID_ARGUMENT);
        }
        suppliers
                .findSupplier(cmd.supplierId())
                .orElseThrow(() -> new BizException(SupplyError.SUP_SUPPLIER_NOT_FOUND));
        Instant now = clock.instant();
        String attrs = json(cmd.attributes());
        Optional<ProductRow> existing = catalog.findProduct(cmd.supplierId(), cmd.extProductId());
        long productId;
        if (existing.isPresent()) {
            productId = existing.get().id();
            catalog.updateProductContent(productId, cmd.title(), cmd.extCategoryId(), attrs, cmd.operatorId(), now);
        } else {
            productId = ids.nextId();
            catalog.insertProduct(
                    new ProductRow(
                            productId,
                            cmd.supplierId(),
                            cmd.extProductId(),
                            cmd.title(),
                            cmd.extCategoryId(),
                            "ACTIVE",
                            attrs,
                            CANDIDATE,
                            null,
                            now,
                            0),
                    cmd.operatorId(),
                    now);
        }
        for (VariantInput v : cmd.variants()) {
            Optional<VariantRow> cur = catalog.findVariant(cmd.supplierId(), v.extVariantId());
            VariantRow row = new VariantRow(
                    cur.map(VariantRow::id).orElseGet(ids::nextId),
                    cmd.supplierId(),
                    productId,
                    v.extVariantId(),
                    v.extSku(),
                    json(v.options()),
                    v.weightG(),
                    v.dimsMm(),
                    v.hsCode(),
                    v.cost().amount(),
                    v.cost().currency().getCurrencyCode(),
                    "ACTIVE",
                    now,
                    0);
            if (cur.isEmpty()) {
                catalog.insertVariant(row, now);
                catalog.insertCostHistory(
                        ids.nextId(),
                        cmd.supplierId(),
                        row.id(),
                        null,
                        row.costAmount(),
                        row.costCurrency(),
                        null,
                        "IMPORT",
                        null,
                        now,
                        now);
            } else {
                catalog.updateVariantAttributes(row, now);
                BigDecimal old = cur.get().costAmount();
                if (old.compareTo(row.costAmount()) != 0
                        && catalog.updateVariantCost(row.id(), row.costAmount(), row.costCurrency(), now, now)) {
                    catalog.insertCostHistory(
                            ids.nextId(),
                            cmd.supplierId(),
                            row.id(),
                            old,
                            row.costAmount(),
                            row.costCurrency(),
                            ratio(old, row.costAmount()),
                            "IMPORT",
                            null,
                            now,
                            now);
                }
            }
        }
        return getProduct(productId);
    }

    @Override
    public SourceProductView getProduct(long sourceProductId) {
        ProductRow p = catalog.findProduct(sourceProductId)
                .orElseThrow(() -> new BizException(SupplyError.SUP_SOURCE_PRODUCT_NOT_FOUND));
        return view(p, catalog.variantsOf(p.id()));
    }

    @Override
    public List<SourceProductView> listProducts(Long supplierId, String curationStatus, int limit) {
        int n = Math.max(1, Math.min(limit, 200));
        return catalog.listProducts(supplierId, curationStatus, n).stream()
                .map(p -> view(p, catalog.variantsOf(p.id())))
                .toList();
    }

    @Override
    @Transactional
    public void approve(long sourceProductId, long operatorId) {
        curate(sourceProductId, APPROVED, null, operatorId);
    }

    @Override
    @Transactional
    public void reject(long sourceProductId, String note, long operatorId) {
        curate(sourceProductId, REJECTED, note, operatorId);
    }

    private void curate(long id, String to, String note, long operatorId) {
        catalog.findProduct(id).orElseThrow(() -> new BizException(SupplyError.SUP_SOURCE_PRODUCT_NOT_FOUND));
        if (catalog.updateCuration(id, CANDIDATE, to, note, operatorId, clock.instant()) == 0) {
            throw new BizException(SupplyError.SUP_CURATION_STATUS);
        }
    }

    /** (新 - 旧) / 旧，四位小数；旧为 0 时为空。 */
    static BigDecimal ratio(BigDecimal oldAmount, BigDecimal newAmount) {
        if (oldAmount == null || oldAmount.signum() == 0) {
            return null;
        }
        return newAmount.subtract(oldAmount).divide(oldAmount, 4, RoundingMode.HALF_UP);
    }

    @SuppressWarnings("unchecked")
    private static SourceProductView view(ProductRow p, List<VariantRow> variants) {
        return new SourceProductView(
                p.id(),
                p.supplierId(),
                p.extProductId(),
                p.title(),
                p.extCategoryId(),
                p.status(),
                p.curationStatus(),
                p.curationNote(),
                p.lastSyncedAt(),
                variants.stream()
                        .map(v -> new SourceVariantView(
                                v.id(),
                                v.extVariantId(),
                                v.extSku(),
                                v.optionsJson() == null
                                        ? Map.of()
                                        : (Map<String, String>) JSON.readValue(v.optionsJson(), Map.class),
                                v.weightG(),
                                v.dimsMm(),
                                v.hsCode(),
                                Money.of(v.costAmount(), Currency.getInstance(v.costCurrency())),
                                v.status()))
                        .toList());
    }

    private static String json(Map<String, String> m) {
        return m == null || m.isEmpty() ? null : JSON.writeValueAsString(m);
    }

    private static boolean blank(String s, int max) {
        return s == null || s.isBlank() || s.length() > max;
    }
}
