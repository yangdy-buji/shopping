package com.yuanyuan.inventory.application;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.yuanyuan.common.Money;
import com.yuanyuan.common.site.SiteContext;
import com.yuanyuan.inventory.api.StockQueryApi;
import com.yuanyuan.inventory.domain.WarehouseStatus;
import com.yuanyuan.inventory.infrastructure.InventoryMiscMapper;
import com.yuanyuan.inventory.infrastructure.StockMapper;
import com.yuanyuan.inventory.infrastructure.StockRow;
import com.yuanyuan.inventory.infrastructure.WarehouseRow;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 库存只读汇总（按 offer 汇总各仓；没有库存行的 offer——服务类或未绑定产品——不在结果中）。 */
@Service
class StockQueryService implements StockQueryApi {

    private final StockMapper stocks;
    private final Warehouses warehouses;
    private final InventoryMiscMapper misc;

    StockQueryService(StockMapper stocks, Warehouses warehouses, InventoryMiscMapper misc) {
        this.stocks = stocks;
        this.warehouses = warehouses;
        this.misc = misc;
    }

    /** 移动加权成本（金额保留 4 位小数的均价按 Money 规则取 2 位，四舍五入）。 */
    @Override
    @Transactional(readOnly = true)
    public Map<Long, Money> averageCosts(List<Long> offerIds) {
        if (offerIds == null || offerIds.isEmpty()) {
            return Map.of();
        }
        Map<Long, Money> out = new LinkedHashMap<>();
        for (Map<String, Object> r : misc.avgCosts(offerIds.stream().distinct().toList())) {
            Object id = r.get("offerId");
            Object cost = r.get("avgUnitCost");
            Object currency = r.get("currency");
            if (id == null || cost == null) {
                continue;
            }
            out.put(
                    ((Number) id).longValue(),
                    Money.of(
                            new BigDecimal(cost.toString()).setScale(2, java.math.RoundingMode.HALF_UP),
                            java.util.Currency.getInstance(
                                    currency == null ? SiteContext.currencyCode() : currency.toString())));
        }
        return out;
    }

    @Override
    @Transactional(readOnly = true)
    public List<OfferStockView> batchGetStock(List<Long> offerIds) {
        if (offerIds == null || offerIds.isEmpty()) {
            return List.of();
        }
        Map<Long, List<StockRow>> byOffer = new LinkedHashMap<>();
        for (StockRow r : stocks.selectList(new QueryWrapper<StockRow>()
                .in("offer_id", offerIds.stream().distinct().toList())
                .orderByAsc("offer_id", "warehouse_id"))) {
            byOffer.computeIfAbsent(r.offerId, k -> new ArrayList<>()).add(r);
        }
        Map<Long, WarehouseRow> cache = warehouses.newCache();
        List<OfferStockView> result = new ArrayList<>();
        for (Long offerId : offerIds.stream().distinct().toList()) {
            List<StockRow> rows = byOffer.get(offerId);
            if (rows == null) {
                continue;
            }
            BigDecimal available = BigDecimal.ZERO;
            BigDecimal locked = BigDecimal.ZERO;
            boolean inStock = false;
            List<WarehouseStockView> per = new ArrayList<>();
            for (StockRow r : rows) {
                WarehouseRow w = warehouses.cached(cache, r.warehouseId);
                boolean usable = w != null && WarehouseStatus.isActive(w.status);
                available = available.add(r.available);
                locked = locked.add(r.locked);
                inStock |= usable && r.levels().inStock();
                per.add(new WarehouseStockView(
                        r.warehouseId,
                        w == null ? null : w.code,
                        r.available,
                        r.locked,
                        r.committed,
                        r.defective,
                        r.safetyStock));
            }
            result.add(new OfferStockView(offerId, rows.getFirst().productId, available, locked, inStock, per));
        }
        return result;
    }
}
